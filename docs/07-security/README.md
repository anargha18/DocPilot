# Security

_As of Phase 8 (2026-12-06). Decision records: [ADR-0009](../adr/0009-security-tokens-ownership-limits.md) (application), [ADR-0012](../adr/0012-delivery-ci-kustomize-gateway-keda.md) (platform, CI). Finding: F-11 in the [architecture review](../review/2026-11-22-architecture-review.md). Code: `apps/api/src/main/java/com/docpilot/api/{security,ratelimit,upload}`._

## Authentication

```mermaid
sequenceDiagram
    participant C as Client
    participant A as docpilot-api
    participant DB as PostgreSQL
    C->>A: POST /api/v1/auth/login {email, password}
    A->>DB: users (BCrypt check), refresh_tokens INSERT (hash only)
    A-->>C: 200 {accessToken, expiresIn: 900, user} + Set-Cookie docpilot_refresh (HttpOnly, SameSite=Strict, Path=/api/v1/auth)
    C->>A: GET /api/v1/documents (Authorization: Bearer accessToken)
    Note over A: signature, exp, iss, aud checked, no DB lookup
    C->>A: POST /api/v1/auth/refresh (cookie)
    A->>DB: lock token row, mark ROTATED, insert successor (same family)
    A-->>C: 200 {new accessToken} + new cookie
    C->>A: POST /api/v1/auth/refresh (an OLD cookie)
    A->>DB: token already rotated -> revoke whole family (REUSE_DETECTED)
    A-->>C: 401 + cookie cleared
```

| Item | Value |
|---|---|
| Access token | HS256 JWT, 15 min (`DOCPILOT_JWT_ACCESS_TOKEN_TTL`); claims `sub` (user id), `email`, `roles`, `iss=docpilot-api`, `aud=docpilot`, `jti` |
| Signing secret | `DOCPILOT_JWT_SECRET`, ≥ 32 bytes, required (no default; startup fails without it) |
| Refresh token | 32 random bytes, SHA-256 stored; TTL 7 days, session max 30 days; rotated on every use; reuse revokes the family |
| Cookie | `docpilot_refresh`, `HttpOnly`, `SameSite=Strict`, `Path=/api/v1/auth`, `Secure` unless `DOCPILOT_REFRESH_COOKIE_SECURE=false` (local HTTP only) |
| Passwords | BCrypt (`{bcrypt}` prefix, `DelegatingPasswordEncoder`); 12 characters to 72 bytes |
| Login errors | Same 401 "Invalid email or password" for wrong password, unknown email and disabled account |
| Registration | Public, role USER (`DOCPILOT_REGISTRATION_ENABLED=false` turns it off → 403) |
| First admin | `DOCPILOT_BOOTSTRAP_ADMIN_EMAIL` / `_PASSWORD` at startup, only if that email does not exist |

Clients keep the access token in memory and call `/auth/refresh` when they get a 401 or shortly before `expiresIn`. They must not refresh in parallel: the second concurrent refresh with the same cookie counts as reuse and ends the session. Browsers subscribe to the SSE stream with a fetch-based client that sends the `Authorization` header; tokens never go into URLs.

Logout revokes the session's refresh tokens and clears the cookie. An access token already issued stays valid until it expires (≤ 15 min); the same applies when an account is disabled.

## Authorization

| Who | Can |
|---|---|
| Anyone | `POST /api/v1/auth/{register,login,refresh,logout}`, Swagger UI |
| USER | Own documents and their communications, activities, revisions, event stream |
| ADMIN | Everything a USER can on their **own** data, plus `/api/v1/admin/**` (DLQ) |
| Management port 8090 | Actuator (health, Prometheus), no authentication. Not exposed publicly: Compose binds it to 127.0.0.1, k8s uses a ClusterIP Service. The main port serves no actuator endpoints. If `MANAGEMENT_SERVER_PORT` is set to the main port (tests do this), `health`/`info` are public there and every other actuator endpoint needs ADMIN |

- **Object level:** services get the caller's id from the controller (`AuthenticatedUser`) and only use owner-scoped queries (`findByIdAndOwnerId`, `CommunicationRepository.findByIdAndOwner`). Another user's resource is **404**, so ids cannot be probed. Admins have no implicit access to users' data.
- **Enforced by tests:** `OwnershipIntegrationTest` (every endpoint as a second user), ArchUnit (no `SecurityContextHolder` in controllers/services; no unscoped `findById` in services).
- **Default deny:** routes not listed in `SecurityConfig` are rejected.
- **Who did what:** `audit_events.actor` (email) + `actor_id`; `communications.approved_by`.

## Rate limits

Redis fixed window (atomic Lua `INCR` + `PEXPIRE`), checked after authentication. Over the limit: **429** with `Retry-After`; metric `docpilot.ratelimit.rejected{rule}`.

| Rule | Key | Default |
|---|---|---|
| `auth` | client IP, all `POST /api/v1/auth/**` | 20 / minute |
| `login` | email | 10 / 15 minutes |
| `upload` | user | 30 / hour |
| `generation` | user (new drafts + retries) | 60 / hour |
| `api` | user, every `/api/**` call | 300 / minute |

Configured under `docpilot.rate-limit.*`; `DOCPILOT_RATE_LIMIT_ENABLED=false` turns it off. If Redis fails, requests are allowed for 10 s before the next attempt (`docpilot.ratelimit.errors`). The client IP is the TCP peer, except in the `docker` profile (Compose, Kubernetes): there Tomcat takes it from `X-Forwarded-For`, but only from trusted proxies (private address ranges, `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES`). The list is read from the right, so entries a client adds itself are ignored (ADR-0012, `ForwardedHeadersIntegrationTest`).

## Uploads

- ≤ 10 MB (Spring multipart limit and validator) → otherwise **413**.
- Type from the bytes (Apache Tika), not from `Content-Type` or the extension: `application/pdf`, `text/plain`, DOCX (an OOXML/ZIP container with a `.docx` name). Anything else → **415**. The detected type is stored.
- Filename: last path segment, control/reserved characters replaced, leading dots removed, length limited.

## HTTP hardening
- CORS: only `DOCPILOT_CORS_ALLOWED_ORIGINS` (default `http://localhost:5173`), credentials allowed, wildcards rejected at startup.
- Errors: JSON body, generic message for 500, no stack traces or exception messages (`server.error.include-*: never`); 401 responses carry `WWW-Authenticate: Bearer`.
- Stateless: no HTTP session; CSRF protection is off because API calls authenticate with a header, and the only cookie is `SameSite=Strict` and scoped to `/api/v1/auth`.

## Secrets

| Where | Source |
|---|---|
| Local / Compose | `.env` (git-ignored), created by `scripts/init-env.sh` (`make env`) with random values; Compose refuses to start when a variable is missing; Spring's `local` profile imports the same file |
| Kubernetes (kind) | kustomize `secretGenerator` from git-ignored `k8s/overlays/dev/secrets.env` (template `secrets.env.example`; `scripts/kind-up.sh` fills it with random values) |
| Kubernetes (production) | External Secrets Operator: `ExternalSecret` syncs `docpilot-secrets` from a `ClusterSecretStore` (`k8s/overlays/production/external-secret.yaml`) |
| Tests | Fixed test-only values in `application-test.yml` |

Variables: `POSTGRES_PASSWORD`, `DOCPILOT_STORAGE_ACCESS_KEY`, `DOCPILOT_STORAGE_SECRET_KEY`, `DOCPILOT_JWT_SECRET`, `DOCPILOT_BOOTSTRAP_ADMIN_EMAIL`, `DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD`, `GRAFANA_ADMIN_PASSWORD`, `OPENAI_API_KEY`, and for real X posting `X_API_KEY`, `X_API_SECRET`, `X_ACCESS_TOKEN`, `X_ACCESS_TOKEN_SECRET` (OAuth 1.0a user context; the access token can post as that account, so treat it like a password). Untrusted document text reaches the model only inside escaped delimiters ([05-ai](../05-ai/README.md#prompt-injection-defence)).

Secrets committed before Phase 5 (`docpilot_secret`, the old JWT secret, `password`) remain in git history; treat them as public and rotate them anywhere they were used.

## Platform and supply chain (Phase 8)
- **TLS** ends at the Gateway (production overlay: cert-manager certificate, HTTP only redirects). Behind it, the API trusts `X-Forwarded-*` only from private-range peers (`SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` narrows them).
- **Pods:** numeric non-root users (10001 for the JVM images, 101 for nginx), read-only root filesystem, all capabilities dropped, no privilege escalation, `RuntimeDefault` seccomp, no service-account token mounted. Only Prometheus (dev overlay) has RBAC: read pods in its namespace.
- **Images:** jlink runtime with only the needed JDK modules on Alpine; immutable `sha-<commit>` tags; SBOM and provenance attestations from the publish job. `scripts/k8s-validate.sh` rejects `:latest` and untagged images.
- **CI:** actions pinned to commit SHAs, workflow token read-only except where a job needs more (`packages: write` only in the publish job on main, `security-events: write` for CodeQL). CodeQL (`security-extended`) on Java and TypeScript, Dependabot weekly for Gradle, npm, Docker, Compose and Actions. The live-evals workflow is the only one that reads a secret (`OPENAI_API_KEY`), and only when run by hand.

## Threat model (summary)

| Threat | Mitigation | Remaining risk |
|---|---|---|
| IDOR: reading or approving another user's document | Owner-scoped queries, 404, tests per endpoint | New endpoints must keep using scoped queries (ArchUnit catches `findById`) |
| Credential stuffing / password guessing | Login limit per email + auth limit per IP; BCrypt; uniform 401 | Distributed attack under the limits; no lockout or MFA |
| Stolen access token | 15-min lifetime; audience/issuer checks | Valid until expiry; no deny-list |
| Stolen refresh token | HttpOnly (no JS access), path-scoped, rotation + reuse detection, absolute 30-day limit | If the thief uses it first and the user never refreshes again, the thief keeps the session until it expires |
| XSS reading tokens | Refresh token not readable by JS; access token only in memory | XSS can still call the API while the page is open |
| CSRF | Header-based auth; refresh cookie `SameSite=Strict` | — |
| Malicious upload (executable, zip bomb disguised) | Content sniffing, 10 MB limit, extraction in the worker | Parser vulnerabilities in Tika/PDFBox (keep dependencies current) |
| Cost abuse (LLM calls) | Upload and generation limits per user | Many accounts (registration is open) |
| Leaked secrets in git | No defaults; `.env`/`secrets.env` ignored; startup fails without a JWT secret | History still contains old secrets |
| Metrics / env exposure | Actuator only on a private management port, never routed by the Gateway; ADMIN required if it ever shares the main port | Anyone inside the cluster network can read the management port (no NetworkPolicies yet) |
| Spoofed client IP to dodge rate limits | `X-Forwarded-For` honoured only from trusted proxies and read from the right (`ForwardedHeadersIntegrationTest`) | A trusted proxy that does not append the real client address |
| Vulnerable dependency or base image | Dependabot, CodeQL, small runtime images, pinned versions | Nothing blocks a release on a known CVE (no image scan gate) |
| Compromised CI action | Actions pinned to commit SHAs, minimal token permissions | A pinned action that was already malicious when pinned |
| Container escape / lateral movement | Non-root, read-only, no capabilities, seccomp, no SA token | No NetworkPolicies; managed-service credentials are shared by all app pods |
| Redis outage | Fail open, counted | Limits not enforced during the outage |

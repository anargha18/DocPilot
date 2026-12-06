# ADR-0009: Access and refresh tokens, owner-only access, rate limits, secrets out of git

- **Status:** Accepted (2026-12-06, Phase 5)
- **Deciders:** project owner (phase approval), implemented in Phase 5
- **Refines:** [ADR-0003](0003-auth-own-users-table-jwt.md)

## Context
F-11: users lived in memory with the password "password"; the JWT secret had a default in `application.yml` and was committed in `k8s/02-secret.yaml`; any authenticated user could read, edit or approve any document; CORS allowed `*` with credentials; 500 responses returned exception messages; uploads had no size or type check and the client filename went into the storage key unsanitized; a Redis rate limiter existed but was never called. Actuator (including `/actuator/prometheus` and `/actuator/env`-style endpoints) was reachable on the public port.

ADR-0003 decided the direction (own `users` table, short-lived JWT + rotating refresh tokens, `owner_id` everywhere, secrets from the environment). This ADR records how.

## Decision

### Access tokens: Spring Security resource server, HS256
- The hand-written jjwt filter (`JwtAuthenticationFilter`, `JwtService`) is replaced by Spring Security's OAuth2 resource server: `NimbusJwtEncoder` issues, `NimbusJwtDecoder` validates signature, expiry (60 s skew), `iss=docpilot-api` and `aud=docpilot`. Less security code of our own; the framework handles `WWW-Authenticate`, malformed tokens and algorithm confusion.
- HS256 with one secret (`DOCPILOT_JWT_SECRET`, at least 32 bytes, no default: the API refuses to start without it). The API is the only issuer and the only consumer, so asymmetric keys add nothing yet; moving to RS256 + JWKS only changes `JwtConfiguration`.
- Claims: `sub` = user id, `email`, `roles` (USER, ADMIN), `jti`. Lifetime 15 minutes. Validation needs no database lookup.
- Consequence accepted: after logout or account disable the access token stays valid until it expires (at most 15 minutes). Refresh tokens are revoked immediately.

### Refresh tokens: opaque, rotated, HttpOnly cookie
- 32 random bytes (base64url), stored only as a SHA-256 hash in `refresh_tokens` (V10). Not a JWT: it is only ever checked against the database, so it needs no signature and can be revoked.
- Every refresh rotates the token. The tokens of one login form a **family**; presenting a token that was already rotated revokes the whole family (`REUSE_DETECTED`): either an attacker or the user holds a stolen copy, and both must log in again. The lookup takes a row lock, so two concurrent refreshes with the same token cannot both succeed; the loser revokes the session (a client must not refresh in parallel).
- Token TTL 7 days, absolute session limit 30 days (rotation never extends past it). Expired sessions are purged daily (03:17).
- Delivered in a cookie `docpilot_refresh`: `HttpOnly` (no JavaScript access), `SameSite=Strict`, `Path=/api/v1/auth` (sent only to refresh/logout), `Secure` configurable (off only for plain-HTTP local use). The access token is returned in the JSON body and kept in memory by clients. A SameSite=Strict cookie that only reaches `/auth/refresh` and `/auth/logout` gives no CSRF surface on the other endpoints, which authenticate with the `Authorization` header only; CSRF protection stays disabled.
- Registration and login are public; new accounts always get role USER. The first administrator is created at startup from `DOCPILOT_BOOTSTRAP_ADMIN_EMAIL/_PASSWORD` if no account with that email exists (existing accounts are never changed).
- Passwords: BCrypt via `DelegatingPasswordEncoder` (stored `{bcrypt}…`, upgradeable), 12 characters minimum, 72 bytes maximum (BCrypt's limit). Wrong password, unknown email and disabled account give the same 401.

### Object-level authorization: owner only, 404 for everyone else
- `documents.owner_id` (NOT NULL, FK). Services take the caller's id and use owner-scoped queries (`findByIdAndOwnerId`, `findByIdAndOwner`); a document or communication of another user is **404**, not 403, so ids cannot be probed. Lists are per owner.
- Admins get no implicit access to users' documents; ADMIN only unlocks `/api/v1/admin/**` (DLQ tools) and, if actuator shares the main port, its non-public endpoints. Support access, if ever needed, will be an explicit, audited feature.
- Controllers receive an `AuthenticatedUser` parameter; ArchUnit forbids `SecurityContextHolder` in controllers and services and unscoped `findById` in services.
- Existing documents from before V10 are assigned to a disabled placeholder account (`legacy-owner@docpilot.invalid`) that cannot log in; it is only created when documents exist.
- `communications.approved_by` and `audit_events.actor_id` record who acted; `audit_events.actor` holds the email at that time (no FK: the audit trail outlives accounts).
- Login, refresh and logout are not written to `audit_events` (its `document_id` is NOT NULL): they are covered by the `docpilot.auth.*` metrics and logs. An account-level audit log can come later.

### Rate limits: Redis fixed window, fail open
- One atomic Lua script (`INCR` + `PEXPIRE` on first hit). Rules: auth endpoints per IP 20/min, login per email 10/15 min (blocks password guessing across IPs), uploads 30/h and generation requests 60/h per user (LLM cost), all API calls 300/min per user. Over the limit: 429 with `Retry-After`.
- The filter runs after bearer authentication so it can key on the user id.
- Redis down → requests are allowed (fail open) with a 10 s back-off and a `docpilot.ratelimit.errors` counter. Rate limiting protects capacity and cost; it is not the authentication boundary, so an outage must not take the API down.
- The client IP is `request.getRemoteAddr()`. Behind a proxy that is the proxy's address; trusting `X-Forwarded-For` belongs with the Ingress work (Phase 8).

### Uploads
- Size limit 10 MB (413). The type is detected from the content with `tika-core` (not from the client's header or filename): PDF, plain text, and DOCX (a ZIP/OOXML container accepted only with a `.docx` name). Anything else is 415. The detected type is what is stored.
- The filename is sanitized (path parts, control and reserved characters, length) before it is stored or used; the storage key is `documents/<random uuid>/<sanitized name>` (sanitized again by the storage library). API responses no longer expose the storage key.

### HTTP surface
- CORS only for the configured origins (`DOCPILOT_CORS_ALLOWED_ORIGINS`, default the Vite dev server); wildcards are rejected at startup because credentials are allowed.
- Actuator moves to a management port (8090) that is not published to the internet (Compose binds it to 127.0.0.1; k8s has a separate ClusterIP Service for probes and Prometheus). The main port then serves no actuator endpoints at all. If the management port is configured to equal the main port (the tests do), only `health` and `info` are public there and everything else needs ADMIN; health details only for ADMIN.
- Default deny: any route not listed in `SecurityConfig` is rejected.
- 500 responses carry a generic message; malformed bodies are 400; `server.error.include-*` is off.

### Secrets out of git
- No secret has a default in any committed file. Local development and Compose read `.env` (git-ignored), generated by `scripts/init-env.sh` with random values; Compose fails with a clear message when a variable is missing. The `local` Spring profile imports the same `.env`.
- Kubernetes: `k8s/02-secret.yaml` is deleted; kustomize's `secretGenerator` builds the Secret from the git-ignored `k8s/secrets.env` (template: `secrets.env.example`). Real clusters should use an external secret store (Phase 8).
- The secrets committed before Phase 5 stay in git history: any environment that used them must rotate them.

### Server-Sent Events
The event stream (ADR-0008) is protected like every other endpoint (`Authorization: Bearer`, owner check). Browsers will use a fetch-based SSE client so the token never goes into a URL (URLs end up in logs and history). No separate stream token.

## Alternatives considered
- **Keep jjwt and the custom filter:** works, but is our own code on the authentication path for no gain.
- **Server-side sessions (Spring Session + Redis):** simpler revocation, but adds a Redis dependency to every request and CSRF handling; the stateless access token plus a revocable refresh token gives both.
- **Refresh token in local storage / response body:** readable by any injected script. The HttpOnly cookie is not.
- **403 for foreign resources:** reveals that the id exists.
- **Fail closed on Redis errors:** turns a cache outage into a full API outage.

## Consequences
- Clients log in with an email; they keep the access token in memory and call `/auth/refresh` (cookie) when it expires. Phase 6's frontend follows this flow.
- Existing deployments must set `DOCPILOT_JWT_SECRET` and the other secrets before upgrading; the API fails fast otherwise. Existing Postgres volumes keep their old password, so `POSTGRES_PASSWORD` in `.env` must match it (or the volume is recreated).
- Prometheus scrapes the API on port 8090.
- Interview talking points: authN vs authZ, IDOR prevention with owner-scoped queries and 404, refresh-token rotation with reuse detection, fail-open vs fail-closed, content sniffing vs trusting `Content-Type`.

# ADR-0012: Delivery: CI on GitHub Actions, Kustomize overlays, Gateway API, KEDA on consumer lag

- **Status:** Accepted (2026-12-06, Phase 8)
- **Deciders:** project owner (phase approval), implemented in Phase 8
- **Builds on:** [ADR-0001](0001-modular-monolith-plus-worker.md) (API + worker, worker roles scaled separately), [ADR-0009](0009-security-tokens-ownership-limits.md) (rate limits, secrets), [ADR-0010](0010-web-app-stack-session-contract.md) (one origin through nginx)

## Context
Before Phase 8 there was no CI (F-22), and `k8s/` was one flat demo: a single replica of everything, app images tagged `:latest`, no autoscaling, no route into the cluster and no web app (F-21). The rate limiter counted the proxy instead of the client once a proxy was in front of the API. The images were 550 MB (API) and 798 MB (worker).

## Decision

### CI: GitHub Actions (`.github/workflows/`)
| Workflow | Runs | What |
|---|---|---|
| `ci.yml` | push to `main`/`redesign`, pull requests | **backend:** `./gradlew build` (all tests on Testcontainers, ArchUnit, OpenAPI contract, mock AI evals). **web:** lint, typecheck, Vitest, build. **lint:** `scripts/k8s-validate.sh`, actionlint, shellcheck. **e2e:** builds the three images, starts Compose, runs `scripts/smoke-test.sh` and the Playwright flow. **publish** (main only, after all four): pushes the images to GHCR with `sha-<commit>` tags, SBOM and provenance. |
| `codeql.yml` | push to main, pull requests, weekly | CodeQL `security-extended` for Java and TypeScript (static analysis, F-22) |
| `evals-live.yml` | manual | The AI eval dataset against OpenAI with the repository secret `OPENAI_API_KEY` |
| `dependabot.yml` | weekly | Gradle, npm, Dockerfiles, Compose images, Actions (grouped) |

- Actions are pinned to commit SHAs, with the tag in a comment; Dependabot updates both.
- The e2e job builds the images once with the GitHub Actions layer cache; the publish job reuses that cache.
- Images are published only from `main` and only with immutable tags. Nothing deploys automatically: no cluster exists yet, and a deploy step would need cluster credentials in GitHub. A release pins a tag in `k8s/overlays/production`.

### Kubernetes layout: Kustomize base, components, overlays (no Helm)
```
k8s/base/                       app: api, worker roles, web, HTTPRoute, shared ConfigMap
k8s/components/in-cluster-infra Postgres, Kafka, RustFS (StatefulSets with volumes), Redis, Mailpit, Jaeger, Prometheus
k8s/components/autoscaling      KEDA ScaledObjects (workers), HPAs (api, web)
k8s/overlays/dev                kind: base + both components, secretGenerator, plain HTTP Gateway, images :dev
k8s/overlays/production         template: base + autoscaling, managed services, ExternalSecret, TLS Gateway, PDBs
```
- **Kustomize, not Helm.** There is one application with two environments. Overlays are plain YAML patches that `kubectl` builds without another tool, the existing manifests already used Kustomize, and what gets applied is easy to read (`kubectl kustomize`). Helm pays off for software installed by many people with many options; that is not this. A chart can be added later from the same base if that changes.
- Components hold optional parts both overlays can use or leave out. Production uses managed PostgreSQL/Kafka/Redis/S3/SMTP, so the in-cluster infrastructure is dev-only.
- No mutable image tags: dev uses locally built `:dev` images loaded into kind (`imagePullPolicy: Never`), production uses `ghcr.io/<owner>/docpilot-*:sha-<commit>`. `scripts/k8s-validate.sh` fails on `:latest` or untagged images.
- Pods are hardened: non-root numeric users (the Dockerfiles now use `USER 10001` / `USER 101`), read-only root filesystem with an `emptyDir` for `/tmp`, all capabilities dropped, `RuntimeDefault` seccomp, no service account token. Startup probes replace fixed initial delays. The API and the web app sleep 5 s in `preStop`, so the Gateway and nginx stop routing to them before they shut down.
- Deployments under an autoscaler have no `replicas` field, so `kubectl apply` does not reset the scaled count.
- Workers wait for the API's readiness in an init container. The API owns the schema, so this matches `depends_on` in Compose.

### Traffic: Gateway API, not Ingress
- ingress-nginx was retired in March 2026 (no further releases or security fixes), and the Ingress API is frozen. The route is a Gateway API `HTTPRoute`. The `Gateway` belongs to the overlay: plain HTTP on Envoy Gateway for kind, an HTTPS listener with a cert-manager certificate plus an HTTP→HTTPS redirect in production. Any conformant implementation can serve it.
- All paths go to the web app's nginx, which already proxies `/api` with the right SSE settings, so the browser keeps one origin (ADR-0010). The SSE path has its own route rule with the request timeout off (`0s`); everything else has 120 s.

### Client IP, scheme and host behind proxies
- In the `docker` profile (Compose and Kubernetes) the API sets `server.forward-headers-strategy=native`. Tomcat's RemoteIpValve then takes the client address, scheme and host from `X-Forwarded-*`, but only when the request comes from a trusted proxy (private address ranges by default; `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` narrows them). The per-IP auth limit counts real clients. A client cannot dodge it by adding its own `X-Forwarded-For` entries, because the valve reads the list from the right and stops at the first untrusted address.
- nginx keeps an `X-Forwarded-Proto` set by an outer proxy instead of overwriting it with its own `http`. Without this, a same-origin POST behind TLS termination looks cross-origin and gets 403 from the CORS check.
- Once a scheme is forwarded, the valve resets the port to that scheme's default (80/443). nginx therefore also sends `X-Forwarded-Port`: an outer proxy's value, or else the port in the browser's `Host` header, or nothing when there is none. Without it, Compose (:4173) and kind behind a port-forward (:8088) rejected every browser POST with 403. The Playwright flow caught this during the phase; the smoke test, which sends no `Origin`, did not.
- `ForwardedHeadersIntegrationTest` covers the client address, spoofed entries, the forwarded scheme and host, and the forwarded port, each with a negative control.

### Autoscaling: KEDA on Kafka consumer lag for workers, HPA on CPU for API and web
- One worker Deployment per role: **analysis** (`document.uploaded`), **generation** (`communication.requested`) and **delivery** (`communication.approved`, email and social consumers). Each role scales on the lag of its own consumer group(s). Lag is work waiting. CPU is a poor signal here: an analysis pod spends most of its time waiting on the model.
- Lag thresholds per pod: analysis 3, generation 5, delivery 20, matching how long one record takes. Scaling up allows +2 pods per 30 s. Scaling down allows −1 pod per 60 s after a 180 s window, because a JVM needs about 20 s to start and a stopped pod's uncommitted records are redelivered (idempotency makes the second run safe).
- `maxReplicaCount` equals the topic partition count (`DOCPILOT_KAFKA_TOPIC_PARTITIONS`: 3 in dev, 6 in production). Consumers beyond the partition count would sit idle.
- KEDA reads the broker address from the worker container's environment (`bootstrapServersFromEnv`), so it is configured once, in the ConfigMap.
- The minimum is 1 per role, not 0: scaling from zero would add a JVM start to the first document's latency.
- The API and web app use plain HPAs on CPU (they handle requests). Production keeps at least 2 replicas, spread over nodes, with PodDisruptionBudgets.

### Secrets
- Dev: `secretGenerator` from the git-ignored `k8s/overlays/dev/secrets.env` (`scripts/kind-up.sh` fills it with random values).
- Production: External Secrets Operator syncs the `docpilot-secrets` Secret from a `ClusterSecretStore` (AWS Secrets Manager, Vault, …). Nothing secret is in git, and rotation happens in the store.

### Images
- jlink runtime: `jdeps` lists the modules the application uses, plus a few that are loaded by name (charsets, zipfs, DNS) and `jdk.jcmd` for diagnostics. The runtime is 62 MB instead of 187 MB, on plain Alpine.
- The Spring Boot jar is extracted into layers: dependencies, loader, snapshot dependencies, application. A code change ships an ~86 kB layer instead of a 120–250 MB jar.
- The API image went from 550 to 359 MB and the worker from 798 to 608 MB. Most of what remains is dependencies; the OpenAI Java SDK alone is 75 MB.
- Containers log to stdout only (no log file in the `docker` profile), which the read-only root filesystem also requires.

## Consequences
- `kubectl apply -k k8s/overlays/dev` on kind (`make kind-up`) runs the complete system the way production would, including the Gateway and autoscaling. The production overlay is a template with `example` values that must be replaced.
- The worker splits into three Deployments in Kubernetes. Compose still runs one worker with every role on.
- Deployment selectors changed (`app.kubernetes.io/name` instead of `app`). Selectors are immutable, so a cluster that ran the old manifests needs its Deployments deleted once.
- CI is only as complete as the GitHub runner allows: the live-OpenAI evals and the real X API stay manual.

## Alternatives considered
- **Helm chart:** templating and values files for one app and two environments; harder to read than patches (see above).
- **Ingress (ingress-nginx or another controller):** the most common controller is retired and the Ingress API is frozen; Gateway API is its successor and is standard in current controllers.
- **HPA on CPU for workers:** reacts to the wrong signal (waiting on model calls shows up as low CPU while the backlog grows).
- **HPA with a Prometheus adapter on the app's `docpilot_kafka_consumer_lag` metric:** works, but needs Prometheus and an adapter in the scaling path. KEDA reads lag from Kafka directly.
- **Scale to zero:** saves a pod per role but adds a cold start to the first request after a quiet period.
- **Routing `/api` from the Gateway straight to the API:** saves one hop but duplicates nginx's SSE and upload settings in Gateway policy, and splits the origin logic over two places.
- **Distroless or CDS/AOT cache images:** distroless has no shell for the init-container check and probes; an AOT cache (Java 25) needs a training run against live infrastructure during the image build. Both remain options.

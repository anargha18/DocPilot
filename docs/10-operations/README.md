# Operations

How to run, deploy, configure and operate DocPilot. Decisions: [ADR-0012](../adr/0012-delivery-ci-kustomize-gateway-keda.md).

## Ways to run it

| Where | Command | App URL | Notes |
|---|---|---|---|
| IDE / Gradle + Compose infra | `make up-infra`, `make run-api`, `make run-worker`, `make web-dev` | http://localhost:5173 | `local` profile, secrets from `.env` (`make env`) |
| Docker Compose | `make up-build` | http://localhost:4173 | One worker with every role; Mailpit http://localhost:8025, Jaeger :16686, Grafana :3000 |
| Kubernetes on kind | `make kind-up`, then `make k8s-dev-forward` | http://localhost:8088 | `k8s/overlays/dev`: Gateway, worker roles, KEDA, HPAs |
| Kubernetes (production) | `kubectl apply -k k8s/overlays/production` | your host name | Template: replace the `example` values first (checklist below) |

End-to-end check on Compose: `docker compose up -d --build --wait && scripts/smoke-test.sh`; browser flow: `make web-e2e`.

## Kubernetes

### Layout
```
k8s/base/                          web, api, worker-{analysis,generation,delivery}, HTTPRoute, ConfigMap docpilot-config
k8s/components/in-cluster-infra/   Postgres, Kafka, RustFS, Redis, Mailpit, Jaeger, Prometheus (dev only)
k8s/components/autoscaling/        KEDA ScaledObjects for the worker roles, HPAs for api and web
k8s/overlays/dev/                  kind (secrets.env, Envoy Gateway listener on HTTP, images :dev)
k8s/overlays/production/           managed services, ExternalSecret, HTTPS Gateway, PDBs, GHCR images
k8s/kind/                          kind cluster config, Envoy Gateway GatewayClass
```
Render without applying: `kubectl kustomize k8s/overlays/dev`. Validate everything (what CI runs): `make k8s-validate`.

Request path: client → Gateway (Envoy) → `docpilot-web` (nginx: SPA, `/api` proxy with SSE settings) → `docpilot-api`. Workers have no inbound traffic. Actuator (management port 8090) is never routed by the Gateway.

### Local cluster (kind)
Needs Docker with about 4 GB of memory (stop the Compose stack first: `make down`), [kind](https://kind.sigs.k8s.io/docs/user/quick-start/#installation) and kubectl.

```bash
make kind-up            # cluster, Envoy Gateway, KEDA, metrics-server, images, secrets, overlay (first run ~10 min)
make k8s-dev-forward    # keep running; app on http://localhost:8088
scripts/smoke-test.sh http://localhost:8088   # API checks through the Gateway (see "Smoke test on kind")
make k8s-dev-apply      # after changing manifests
scripts/kind-up.sh --skip-build   # reload already built images
make kind-down          # delete the cluster
```
The admin account is in `k8s/overlays/dev/secrets.env` (`DOCPILOT_BOOTSTRAP_ADMIN_*`). Other UIs: `kubectl -n docpilot port-forward svc/mailpit 8025`, `svc/jaeger 16686`, `svc/prometheus 9090`.

**Smoke test on kind:** the script also reads Mailpit and the management port. Forward them first:
`kubectl -n docpilot port-forward svc/mailpit 8025 &` and `kubectl -n docpilot port-forward svc/docpilot-api-management 8090 &`, then run `DOCPILOT_BOOTSTRAP_ADMIN_EMAIL=... DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD=... scripts/smoke-test.sh http://localhost:8088` with the values from `secrets.env`.

### Autoscaling
| Deployment | Scaler | Signal | Min / max (dev · production) |
|---|---|---|---|
| `docpilot-worker-analysis` | KEDA | lag of `docpilot-worker-group` on `document.uploaded`, 3 per pod | 1 / 3 · 1 / 6 |
| `docpilot-worker-generation` | KEDA | lag of `docpilot-generation-group` on `communication.requested`, 5 per pod | 1 / 3 · 1 / 6 |
| `docpilot-worker-delivery` | KEDA | lag of the email and social groups on `communication.approved`, 20 per pod | 1 / 3 · 1 / 6 |
| `docpilot-api` | HPA | CPU 70 % | 1 / 4 · 2 / 6 |
| `docpilot-web` | HPA | CPU 75 % | 1 / 3 · 2 / 3 |

- Max worker replicas = topic partitions (`DOCPILOT_KAFKA_TOPIC_PARTITIONS`). Kafka can only add partitions. The applications add them at start (`KafkaAdmin`) when the setting grows; raise the setting and `maxReplicaCount` together.
- Inspect: `kubectl -n docpilot get scaledobjects,hpa`; lag in Prometheus as `docpilot_kafka_consumer_lag{group,topic}` (the same groups KEDA reads).
- KEDA owns an HPA named `keda-hpa-<scaledobject>`. Do not add another HPA for the worker Deployments.

### Production overlay checklist
1. Cluster add-ons: a Gateway API implementation (the overlay uses the class `eg`; change `gatewayClassName` otherwise), cert-manager with Gateway API support and a `ClusterIssuer` named `letsencrypt`, External Secrets Operator with a `ClusterSecretStore` named `docpilot`, KEDA, metrics-server.
2. Secret store entry `docpilot/production`: a JSON object with the keys of `k8s/overlays/dev/secrets.env.example` (database, storage, JWT, bootstrap admin, OpenAI, X), plus `SPRING_MAIL_USERNAME` / `SPRING_MAIL_PASSWORD`.
3. Replace every `example` value in `k8s/overlays/production/kustomization.yaml` and `gateway.yaml`: database URL (the database needs the `vector`, `uuid-ossp` and `pg_trgm` extensions), Kafka brokers, Redis, S3 bucket and region (empty endpoint = AWS S3 with the pod's IAM role), SMTP, OTLP collector, host name, CORS origin.
4. Managed Kafka with TLS/SASL: add the client settings as `SPRING_KAFKA_PROPERTIES_*` / `SPRING_KAFKA_SECURITY_PROTOCOL` entries in the ConfigMap or Secret, and a KEDA `TriggerAuthentication` on the ScaledObjects.
5. Pin the images CI published: `cd k8s/overlays/production && kustomize edit set image docpilot-api=ghcr.io/<owner>/docpilot-api:sha-<commit>` (same for `docpilot-worker`, `docpilot-web`), commit, apply.
6. Monitoring: the pods carry `prometheus.io/*` annotations (port 8090, `/actuator/prometheus`); point the cluster's Prometheus at them.

## CI (GitHub Actions)
| Workflow | Trigger | Jobs |
|---|---|---|
| `.github/workflows/ci.yml` | push to `main`/`redesign`, pull request | backend (`./gradlew build`), web (lint, typecheck, test, build), lint (k8s manifests, actionlint, shellcheck), e2e (Compose + smoke test + Playwright), publish to GHCR (main only) |
| `.github/workflows/codeql.yml` | push to main, pull request, weekly | CodeQL for Java and TypeScript |
| `.github/workflows/evals-live.yml` | manual (Actions tab) | AI evals against OpenAI; needs the repository secret `OPENAI_API_KEY`; optional model input |
| `.github/dependabot.yml` | weekly | dependency update pull requests |

- On failure, download the artifacts: `backend-test-reports` (JUnit and eval reports) or `e2e-logs` (one log per Compose service, Playwright traces).
- Published images: `ghcr.io/<owner>/docpilot-{api,worker,web}:sha-<short commit>`, with SBOM and provenance attestations. GHCR packages start private; make them public or give the cluster a pull secret.
- Branch protection (repository settings, done by the owner): require the `CI` jobs on `main`.

## Configuration reference
The API and the workers read the same variables (ConfigMap `docpilot-config` + Secret `docpilot-secrets` in Kubernetes, `docker-compose.yml` / `.env` in Compose).

| Variable | Used by | Default | Purpose |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | both | `local` (`docker` in images) | `docker`: containers (env-based endpoints, stdout logs, forwarded headers) |
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | both | Compose service | PostgreSQL 18 with pgvector |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | both, KEDA | Compose service | Kafka brokers |
| `SPRING_DATA_REDIS_HOST` / `_PORT` | API | `redis:6379` | Rate-limit counters (fail open) |
| `DOCPILOT_STORAGE_ENDPOINT` / `_BUCKET` / `_REGION` / `_ACCESS_KEY` / `_SECRET_KEY` | both | RustFS | S3 storage; empty endpoint = AWS S3 (ADR-0006) |
| `DOCPILOT_JWT_SECRET` | API | none (required) | HS256 signing key, ≥ 32 bytes |
| `DOCPILOT_BOOTSTRAP_ADMIN_EMAIL` / `_PASSWORD` | API | empty | First admin account |
| `DOCPILOT_REFRESH_COOKIE_SECURE` | API | `true` | `false` only for plain HTTP (Compose, kind) |
| `DOCPILOT_CORS_ALLOWED_ORIGINS` | API | `http://localhost:5173` | Other browser origins (the web app is same-origin) |
| `DOCPILOT_RATE_LIMIT_ENABLED`, `DOCPILOT_RATELIMIT_AUTH_LIMIT`, … | API | on, 20/min | Limits (docs/07-security) |
| `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` | API | private ranges | Which peers may set `X-Forwarded-*` (docker profile) |
| `DOCPILOT_KAFKA_TOPIC_PARTITIONS` / `_REPLICATION_FACTOR` | both | 3 / 1 | Topics created at start; partitions bound the worker replicas |
| `DOCPILOT_ANALYSIS_CONSUMER_ENABLED`, `_GENERATION_`, `_EMAIL_`, `_SOCIAL_` | worker | all `true` | Worker role (set per Deployment in Kubernetes) |
| `DOCPILOT_AI_MOCK`, `OPENAI_API_KEY`, `DOCPILOT_WORKER_CONFIG_JSON` / `SPRING_APPLICATION_JSON` | worker | mock | AI provider, model and prices (docs/05-ai) |
| `SPRING_MAIL_HOST` / `_PORT` / `_USERNAME` / `_PASSWORD`, `DOCPILOT_EMAIL_FROM` | worker | Mailpit | SMTP |
| `DOCPILOT_X_MODE`, `X_API_KEY`, `X_API_SECRET`, `X_ACCESS_TOKEN`, `X_ACCESS_TOKEN_SECRET` | worker | simulator | X delivery (docs/05-ai) |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | both | `http://localhost:4318` | Traces (OTLP over HTTP) |
| `MANAGEMENT_SERVER_PORT` | both | API 8090; worker = server port | Actuator port (8090 for both in Kubernetes) |
| `JAVA_OPTS` | both | `-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError` | JVM flags in the images |

## Runbooks

**A backlog builds up (documents stay `UPLOADED` / drafts stay `REQUESTED`).** Check `kubectl -n docpilot get scaledobjects` (READY/ACTIVE) and the lag (`docpilot_kafka_consumer_lag`). If the role is at `maxReplicaCount`, raise partitions and the max together. If the pods are up but not consuming, look at their logs for model or storage errors; failing records go to the role's DLQ after the Kafka retries (admin page **Dead letters**, replay after fixing the cause).

**Rotate a secret.** Production: change it in the secret store; ESO updates the Secret within `refreshInterval` (1 h, or `kubectl annotate externalsecret docpilot-secrets force-sync=$(date +%s) --overwrite`), then `kubectl -n docpilot rollout restart deployment`. Dev: edit `secrets.env` and `make k8s-dev-apply` (the new Secret name rolls the pods). Rotating `DOCPILOT_JWT_SECRET` ends every session.

**Release a version.** Merge to `main` → CI publishes `sha-<commit>` images → pin them in the production overlay (checklist step 5) → `kubectl apply -k k8s/overlays/production` → `kubectl -n docpilot rollout status deployment/docpilot-api`. The API migrates the schema on start (only add migrations that the running version tolerates). Roll back by applying the previous tags.

**Workers stuck in `Init`.** The init container waits for the API's readiness (schema migrated): check `kubectl -n docpilot logs deploy/docpilot-api`.

**`403` on every POST behind a new proxy or load balancer.** The API decides same-origin from scheme, host and port. The outer proxy must send `X-Forwarded-Proto` (and `X-Forwarded-Host` if it rewrites `Host`, `X-Forwarded-Port` if the public port is not 80/443 and not in `Host`), and its address must be trusted (`SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES`). The web app's nginx fills in the port from `Host` when no outer proxy sent one.

**Everyone gets `429` on login/register.** The per-IP limit is counting a proxy: the proxy's address is not trusted, or it does not send `X-Forwarded-For`.

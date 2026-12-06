# DocPilot — working notes for Claude

- **Resume point:** read [docs/PROGRESS.md](docs/PROGRESS.md) first. It lists completed phases, the next phase, and the session log.
- **Approval rule:** the owner approves each redesign phase explicitly. Do not start a phase, or change code outside the approved phase, without that approval. Read-only investigation is fine.
- **Before finishing a phase:** run the tests, then update `docs/PROGRESS.md` (session log + test results) and `docs/status.md`.
- **Findings:** reference IDs from [docs/review/2026-11-22-architecture-review.md](docs/review/2026-11-22-architecture-review.md) (`F-xx`) and mark them fixed there.
- **Decisions:** see [docs/adr/](docs/adr/). New significant decisions get a new ADR.

## Commands
- Compile: `./gradlew compileJava compileTestJava`
- Tests (only Docker needed, Testcontainers): `./gradlew test --continue`
- Infra only: `make up-infra`; full stack: `make up-build`
- End-to-end check: `docker compose up -d --build --wait && scripts/smoke-test.sh`
- Long unattended test runs on macOS: prefix with `caffeinate -i` (idle sleep stalls Testcontainers runs)
- Web app (`web/`, Node 26 via `nvm use`): `npm ci`, `npm test`, `npm run lint`, `npm run typecheck`, `npm run build`; `npm run e2e` against the running Compose stack (web on :4173)
- Kubernetes: `make k8s-validate` (render all overlays + strict schema check, as CI does); `make kind-up` / `make kind-down` (local cluster, `k8s/overlays/dev`; needs kind and ~4 GB for Docker, Compose stopped)
- CI: `.github/workflows/ci.yml` (lint workflows locally with `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.12`)
- API change visible to the web app: `make openapi-update` (snapshot `web/openapi.json` + `src/api/schema.d.ts`); `OpenApiContractTest` fails until then

## Layout
- `k8s/` Kustomize: `base/`, `components/` (in-cluster-infra, autoscaling), `overlays/` (dev = kind, production = template); ADR-0012
- `web/` (React SPA, nginx image proxies `/api`), `apps/api` (REST + SSE, the only Flyway owner), `apps/worker` (Kafka consumers); libraries in `libs/` (domain, observability, persistence = repositories + migrations, messaging = events/outbox/idempotency, ai, storage). Rules are enforced by `apps/*/src/test/**/ArchitectureTest.java`.
- Run one module's tests: `./gradlew :apps:worker:test`, `./gradlew :libs:messaging:test`.

## Conventions
- Never edit applied Flyway migrations; add `V<n>__*.sql` in `libs/persistence/src/main/resources/db/migration`.
- No test hooks or failure injection in production code; inject failures from tests (spies/stubs).
- Events only through `OutboxWriter` inside a transaction. Never call a `@Transactional` method on `this`; use `TransactionTemplate` or another bean.
- No in-process retries inside Kafka consumers (the Kafka error handler retries); see docs/06-reliability.

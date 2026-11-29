# DocPilot Redesign — Progress Log

> **Start here in every new session.** This file records which phases are done, what changed, and what comes next.
> Rule: each phase starts only after the owner explicitly approves it. Read-only investigation needs no approval.

## Current position

| | |
|---|---|
| **Last completed phase** | Phase 0 — Cleanup + "as-is" documentation (2026-11-29) |
| **Next phase** | Phase 1 — Platform upgrade (Java 25 / Spring Boot 4). **Waiting for owner approval.** |
| **Branch** | `main` (Phase 0 changes are uncommitted until the owner asks for a commit) |
| **Findings list** | [review/2026-11-22-architecture-review.md](review/2026-11-22-architecture-review.md) (IDs `F-xx`, referenced below) |

## Decisions made by the owner (2026-11-29)

| Topic | Decision | ADR |
|---|---|---|
| Overall shape | Modular monolith API + async worker (no microservices split) | [ADR-0001](adr/0001-modular-monolith-plus-worker.md) |
| Frontend | React + Vite (TypeScript) | [ADR-0002](adr/0002-frontend-react-vite.md) |
| Authentication | Own `users` table + JWT | [ADR-0003](adr/0003-auth-own-users-table-jwt.md) |
| LLM provider | Stay on OpenAI (through Spring AI) | [ADR-0004](adr/0004-llm-provider-openai.md) |
| Spring Boot 4 | Upgrade **early** (Phase 1, before the redesign) | [ADR-0005](adr/0005-upgrade-spring-boot-4-early.md) |

## Phase plan

| # | Phase | Status |
|---|---|---|
| 0 | Cleanup, remove test hooks from production code, `docs/` skeleton with as-is docs | ✅ Done 2026-11-29 |
| 1 | Platform upgrade: Java 25 LTS, Spring Boot 4.x, matching Spring AI, Gradle 9, Kafka 4.x and Postgres 17 images, pinned image tags; `@SpyBean` → `@MockitoSpyBean`; all tests green | ⏳ Next (needs approval) |
| 2 | Critical correctness fixes F-01 … F-12 (transactions, outbox, idempotency, status bugs, storage fallback, retries), each with a regression test | Pending |
| 3 | Domain + database redesign (separate document/communication state machines, rich domain model, new tables, migrations V7+) | Pending |
| 4 | Async content generation + Server-Sent Events, module restructure (`apps/`, `libs/`), replace hand-written tracing with Micrometer Observation | Pending |
| 5 | Security: `users` table, JWT access + refresh, ownership checks, rate limiting wired in, upload validation, CORS, secrets out of git | Pending |
| 6 | Frontend: React + Vite app in `web/` | Pending |
| 7 | AI: structured outputs, prompt versioning, large-document handling, citations, evaluation harness; Mailpit in Compose; X client real or labelled simulator | Pending |
| 8 | CI (GitHub Actions), Helm/Kustomize overlays, KEDA autoscaling on Kafka lag | Pending |
| 9 | Final documentation sync + interview guide | Pending |

## Session log

### 2026-11-22 — Architecture review (read-only)
- Reviewed all modules, migrations, infra, tests. Build compiled; 117 tests passing (41 common, 40 api, 36 worker).
- Findings recorded in [review/2026-11-22-architecture-review.md](review/2026-11-22-architecture-review.md).

### 2026-11-29 — Phase 0: cleanup + as-is docs
**Production code: test hooks removed** (findings F-03, F-25)
- Removed the filename-based failure trigger (`"fail"` / `"dlq"` in a filename forced a DLQ) from `DocumentService` and `DocumentAnalysisConsumer`.
- Removed the `forceFailure` field from `DocumentUploadedEvent` (old payloads still deserialize: unknown fields are ignored).
- Removed `X-Force-Failure` header handling from `DocumentAnalysisConsumer`, `EmailDeliveryConsumer`, `SocialMediaDeliveryConsumer`, and its special-casing in `DlqManagementService` replay.
- Removed the static `MockChatModel.FORCE_FAILURE` flag and the magic prompt strings (`FORCE_AI_FAILURE`, `SIMULATE_FAILURE`, `SIMULATE_AI_FAILURE`).
- Moved `DummyDocumentConsumer` and `DummyDlqConsumer` from `docpilot-worker/src/main` to `src/test` (they were running in production).

**Tests rewired to inject failures from test code instead**
- `DlqInspectionAndReplayIntegrationTest`: `@SpyBean StorageService` simulates a transient storage outage, then recovers before replay.
- `DocumentAnalysisConsumerIntegrationTest`: failure now comes from a genuinely missing storage object.
- `ContentGenerationIntegrationTest`: `@SpyBean(name = "chatModel")` stubs the model to throw.
- `EventDrivenBackboneIntegrationTest`: uses the test-only `DummyDocumentConsumer`, which still honours `X-Force-Failure`.

**Dead code / duplicates removed**
- `docpilot-worker/.../worker/ai/MockChatModel.java`, `MockEmbeddingModel.java` (empty subclasses).
- `Document.getFileName()/setFileName()` duplicate accessors (Lombok already generates `getFilename()`).
- `Dockerfile.api`, `Dockerfile.worker` (the generic `Dockerfile` with `APP_MODULE` is used; Makefile updated).
- `observability/` folder (byte-identical copy of `docker/grafana/dashboards/`).

**Config / repo hygiene**
- Worker `application.yml`: the docker profile had `docpilot.storage` nested under `spring:` (dead config); moved to top level. Base config now reads `DOCPILOT_STORAGE_*` env vars, same as the API, Compose and k8s (was `MINIO_*`).
- `.gitignore`: ignore `bin/` and `logs/`; stopped ignoring the requirements spec.
- `PROJECT.md` → [01-overview/requirements.md](01-overview/requirements.md).

**Docs created**: this file, [README.md](README.md), [status.md](status.md), architecture review, as-is architecture / event catalog / schema, ADR-0001 … 0005, root `CLAUDE.md`.

**Verification**: see "Test results" below.

#### Test results (Phase 0)
- Compile (main + test, all modules): ✅
- Full suite `./gradlew test --continue`: **114 / 117 passed** with no local infrastructure running. The 3 failures were all environmental:
  - `SecurityAuthenticationIntegrationTest` (health endpoint returned 503 because Redis on `localhost:6379` was down)
  - `DocumentAnalysisLivePipelineIntegrationTest`, `PgVectorAnalysisIntegrationTest` (connect to Postgres on `localhost:5432`)
- Re-ran those 3 with `docker compose up -d postgres redis kafka minio minio-init`: **all passed** (9 + 1 + 1 tests). Containers stopped again afterwards.
- **Total: 117 / 117 passing** (common 41, api 40, worker 36). The rewired failure-injection tests (DLQ replay, analysis failure, AI failure, backbone DLQ) all pass.
- New finding **F-27**: these 3 tests silently require the local Compose stack. Planned fix: move them to Testcontainers (Phase 1 or 2).

## Notes for the next session
- Local default JDK is 17; Gradle auto-provisions JDK 21 through the foojay toolchain resolver. Phase 1 will move to JDK 25.
- API and worker tests use **H2** while production uses Postgres (finding F-26). Planned move to Testcontainers Postgres in Phase 2/3.
- Until F-27 is fixed, run `make up-infra` (or at least `docker compose up -d postgres redis kafka minio minio-init`) before `./gradlew test`, otherwise 3 tests fail.
- Phase 1 must replace `org.springframework.boot.test.mock.mockito.SpyBean` (used in `DlqInspectionAndReplayIntegrationTest` and `ContentGenerationIntegrationTest`) with `@MockitoSpyBean`; the old annotation is removed in Spring Boot 4.
- The root `build.gradle` change removing `id 'java'` from the root `plugins {}` block was already in the working tree before Phase 0 (owner's change) and was kept.
- `gradle.properties` is untracked (owner's file); left untouched.

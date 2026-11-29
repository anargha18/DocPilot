# DocPilot Redesign — Progress Log

> **Start here in every new session.** This file records which phases are done, what changed, and what comes next.
> Rule: each phase starts only after the owner explicitly approves it. Read-only investigation needs no approval.

## Current position

| | |
|---|---|
| **Last completed phase** | Phase 1 — Platform upgrade to Java 25 / Spring Boot 4.2 (2026-11-29) |
| **Next phase** | Phase 2 — Critical correctness fixes. **Waiting for owner approval.** |
| **Open owner decision** | Replacement for MinIO (public MinIO images discontinued, finding F-28) — see Phase 1 log |
| **Branch** | `redesign` (one commit per phase; `main` untouched) |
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
| 1 | Platform upgrade: Java 25 LTS, Spring Boot 4.2, Spring AI 2.1, Jackson 3, Gradle 9.9, Kafka 4.4 / Postgres 18 images, pinned image tags; hermetic tests (F-27) | ✅ Done 2026-11-29 |
| 2 | Critical correctness fixes F-01 … F-12 (transactions, outbox, idempotency, status bugs, storage fallback, retries), each with a regression test; move `RetryHelper` to Spring Framework 7 core retry | ⏳ Next (needs approval) |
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

### 2026-11-29 — Phase 1: platform upgrade
Commit on branch `redesign` (Phase 0 is commit `d84ab11`).

**Versions** (latest stable on Maven Central / Docker Hub, checked 2026-11-29)

| Component | Before | After |
|---|---|---|
| Java toolchain / Docker base | 21 / `eclipse-temurin:21-*-alpine` | **25 LTS** / `eclipse-temurin:25.0.5.1_2-{jdk,jre}-alpine-3.24` |
| Gradle wrapper | 8.14.4 | **9.9.3** (foojay resolver 1.0.0) |
| Spring Boot / dependency-management plugin | 3.3.4 / 1.1.6 | **4.2.0** / 1.1.7 (Spring Framework 7.1, Spring Kafka 4.2, Hibernate 7.4, Flyway 12) |
| Spring AI | 1.0.0 | **2.1.0** (built against Boot 4.2.0) |
| Jackson | 2.x (`com.fasterxml.jackson.databind`) | **3.1** (`tools.jackson.databind`; annotations unchanged) |
| Testcontainers | 1.20.6 (overridden) | 2.0.5 (Boot-managed) |
| springdoc / jjwt / MinIO client / Tika / logstash encoder / Resilience4j / GreenMail | 2.6.0 / 0.12.6 / 8.5.12 / 2.9.2 / 7.4 / boot3 2.2.0 / 2.0.1 | 3.2.1 / 0.13.0 / 9.0.4 / 4.2.0 / 9.0 / **boot4** 2.4.0 / 2.1.15 |
| spring-retry | Boot-managed | 2.0.13 pinned (Boot 4 no longer manages it; replace in Phase 2) |
| Postgres image | `pgvector/pgvector:pg16` | `pgvector/pgvector:0.8.7-pg18` |
| Kafka image | `apache/kafka:3.8.0` | `apache/kafka:4.4.0` |
| Kafka UI | `provectuslabs/kafka-ui:latest` (unmaintained) | `kafbat/kafka-ui:v1.5.1` (maintained fork) |
| Redis | `redis:7-alpine` | `redis:8.12.0-alpine` |
| Jaeger | `jaegertracing/all-in-one:1.60.0` (v1, end of life) | `jaegertracing/jaeger:2.23.0` |
| Prometheus / Grafana | v2.54.1 / 11.2.0 | v3.16.0 / 13.3.2 |
| MinIO / mc | `latest` | **unchanged — see F-28** |

**Code / build changes**
- Boot 4 modular starters: `starter-web` → `starter-webmvc`, `starter-aop` → `starter-aspectj`; added `starter-flyway`, `starter-kafka`, `starter-jackson`, `starter-opentelemetry` (replaces hand-picked OTel bridge + exporter); per-feature test starters (`*-test`).
- Package moves: `EntityScan` → `org.springframework.boot.persistence.autoconfigure`; `ConcurrentKafkaListenerContainerFactoryConfigurer` → `org.springframework.boot.kafka.autoconfigure`; `AutoConfigureMockMvc` → `org.springframework.boot.webmvc.test.autoconfigure`.
- Jackson 3: all `ObjectMapper` imports moved to `tools.jackson.databind`; `JsonProcessingException` → unchecked `JacksonException`. Deleted custom `JacksonConfig`: Boot's auto-configured `JsonMapper` already has ISO dates, built-in java.time support and lenient unknown properties.
- Tests: `@MockBean`/`@SpyBean` → `@MockitoBean`/`@MockitoSpyBean`; Kafka `ConsumerRecords` uses the non-deprecated constructor.
- MinIO client 9: `PutObjectArgs.stream(InputStream, Long, Long)` (part size `null` = automatic).
- Spring AI 2: removed deprecated `ChatModel.getDefaultOptions()` override in `MockChatModel`; `TokenTextSplitter.builder().build()`.
- Config: `management.otlp.tracing.endpoint` → `management.opentelemetry.tracing.export.otlp.endpoint` (old key is silently ignored in Boot 4). Verified every YAML key against Boot 4.2 / Spring AI 2.1 configuration metadata; no other renamed keys.
- Removed the Docker API-version and Ryuk workarounds from the test task (Testcontainers 2 supports Docker 29).
- `ObservabilityPipelineTest`: OpenTelemetry SDK 1.68 returns a no-op tracer when no span processor is registered; the test now registers one.
- Compose: new volume names `postgres18_data` (Postgres 18 stores data under `/var/lib/postgresql/<major>`) and `kafka4_data`, so the old pg16 / Kafka 3.8 volumes are never reused. Old volumes `docpilot_postgres_data` / `docpilot_kafka_data` can be deleted manually.

**F-27 fixed: tests are hermetic**
- New `docpilot-worker/src/test/.../support/WorkerTestcontainers.java` (pgvector Postgres 18 + Kafka 4.4 with `@ServiceConnection`), imported by `DocumentAnalysisLivePipelineIntegrationTest` and `PgVectorAnalysisIntegrationTest`.
- API test profile disables the Redis health indicator (Redis-backed limiter keeps its own Testcontainers test).

**New finding F-28: MinIO images are no longer published.** `minio/minio` and `minio/mc` have no tags on Docker Hub or Quay; the stack only starts on this machine because of a cached `latest`. A fresh clone cannot run `docker compose up`. Options for the owner:
1. **Recommended:** switch the app to the AWS SDK v2 S3 client (works with any S3-compatible store and real AWS S3), and use a maintained S3-compatible image locally (e.g. `rustfs/rustfs` or SeaweedFS) plus LocalStack/S3 Testcontainers in tests.
2. Keep the MinIO Java client and only swap the server image for another S3-compatible store.
3. Build MinIO from source into our own image (maintenance burden).
Until decided, `DocumentAnalysisLivePipelineIntegrationTest` uses the in-memory storage fallback, and `MinioStorageServiceTestcontainersIntegrationTest` still relies on the cached `minio/minio:latest` image.

#### Test results (Phase 1)
- Full suite with **no local infrastructure running** (ports 5432/6379/9092 closed): **117 / 117 passing** (common 41, api 40, worker 36), `BUILD SUCCESSFUL in 6m 48s`.
- First Boot 4 run (before the last fixes) took 18m 49s: first-time pulls of the new container images plus parallel module test tasks. `DeliveryChannelIntegrationTest` alone takes 24 s.
- Docker image build (`docker build --build-arg APP_MODULE=docpilot-api .`): ✅ builds; container runs Temurin 25.0.5.1. Image is 749 MB uncompressed (slimming is a Phase 8 item).
- Disabled Boot 4's default OTLP **metrics** push (`management.otlp.metrics.export.enabled: false`); Prometheus scraping stays the metrics path. Verified: no more "Failed to export metrics" errors.
- Not yet verified: running the full Compose stack end to end on the new images (blocked on F-28 for fresh machines; do it at the start of Phase 2).

## Notes for the next session
- Local default JDK is 17; Gradle auto-provisions JDK 25 through the foojay toolchain resolver. The Gradle daemon itself still runs on JDK 17 (fine for Gradle 9.9).
- API and worker tests use **H2** while production uses Postgres (finding F-26). Planned move to Testcontainers Postgres in Phase 2/3.
- Tests are hermetic since Phase 1 (only Docker is needed). The MinIO Testcontainers test still needs the locally cached `minio/minio:latest` image until F-28 is decided.
- Phase 2 should replace `RetryHelper`'s spring-retry usage with Spring Framework 7 `org.springframework.core.retry` (spring-retry is no longer managed by Boot 4).
- The root `build.gradle` change removing `id 'java'` from the root `plugins {}` block was already in the working tree before Phase 0 (owner's change) and was kept.
- `gradle.properties` is untracked (owner's file); left untouched.

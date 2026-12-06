# DocPilot Redesign — Progress Log

> **Start here in every new session.** This file records which phases are done, what changed, and what comes next.
> Rule: each phase starts only after the owner explicitly approves it. Read-only investigation needs no approval.

## Current position

| | |
|---|---|
| **Last completed phase** | Phase 9 — documentation sync, 08-observability, interview guide, README audit (F-24), CI fix (wrapper jar) (2026-12-06, **not committed yet**). Phase 8 is `5157e66`. |
| **Next phase** | None planned: the redesign plan (Phases 0–9) is complete. Open follow-ups are listed in the notes below. |
| **Open owner decision** | Commit Phase 9 and push (CI should then go green on GitHub)? Run `make kind-up` (needs kind) to verify the cluster deployment and KEDA scaling live? |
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
| Object storage (F-28) | AWS SDK v2 S3 client; RustFS locally (option 1) | [ADR-0006](adr/0006-object-storage-s3-api.md) |
| Phase 7 design (2026-12-06) | Native structured output through one `AiGateway`, versioned prompt files with fingerprints, map-reduce for large documents with a hard size limit, delimited/escaped untrusted text, per-fact retrieval + verified citations, deterministic eval harness (mock in `check`, live on demand), `ai_invocations` + provenance, OpenAI client retries off; Mailpit; X: **owner chose both** (labelled simulator by default + real X API v2 client with OAuth 1.0a) | [ADR-0011](adr/0011-ai-pipeline-structured-grounded-measured.md) |
| Phase 6 design (2026-12-06) | React 19 + TS 6 + Vite 8 + TanStack Query + React Router 8 + Tailwind 4 (no component library), in-memory access token with refresh single-flight (Web Locks), fetch-based SSE, same-origin via Vite proxy / nginx, OpenAPI snapshot + generated client + contract test (owner approved the phase; details chosen in the phase) | [ADR-0010](adr/0010-web-app-stack-session-contract.md) |
| Phase 5 design (2026-12-06) | Spring Security resource server (HS256), opaque rotating refresh token in an HttpOnly cookie with reuse detection, owner-only access with 404 (admins included), Redis rate limits failing open, Tika upload sniffing, management port, `.env` + kustomize `secretGenerator` (owner approved the phase; details chosen in the phase) | [ADR-0009](adr/0009-security-tokens-ownership-limits.md) |
| Phase 4 design (2026-12-05) | Async generation (202) + SSE, ADR-0001 topic names, library modules + ArchUnit, API-only Flyway, Micrometer Observation (owner approved the phase; details chosen in the phase) | [ADR-0008](adr/0008-async-generation-sse-modules-observation.md) |
| Phase 3 design (2026-12-05) | Separate document/communication lifecycles, rich domain model, schema V8 (owner approved the phase; details chosen in the phase) | [ADR-0007](adr/0007-separate-lifecycles-rich-domain-model.md) |

## Phase plan

| # | Phase | Status |
|---|---|---|
| 0 | Cleanup, remove test hooks from production code, `docs/` skeleton with as-is docs | ✅ Done 2026-11-29 |
| 1 | Platform upgrade: Java 25 LTS, Spring Boot 4.2, Spring AI 2.1, Jackson 3, Gradle 9.9, Kafka 4.4 / Postgres 18 images, pinned image tags; hermetic tests (F-27) | ✅ Done 2026-11-29 |
| 2 | Critical correctness fixes F-01, F-02, F-04, F-06–F-10, F-12; S3 storage (F-28); Spring Framework 7 retry; end-to-end smoke test | ✅ Done 2026-11-29 |
| 3 | Domain + database redesign (separate document/communication state machines, rich domain model, new tables, migrations V8+); move remaining H2 tests to Postgres (F-26) | ✅ Done 2026-12-05 |
| 4 | Async content generation + Server-Sent Events, module restructure (`apps/`, `libs/`), replace hand-written tracing with Micrometer Observation | ✅ Done 2026-12-05 (`71df9b0`) |
| 5 | Security: `users` table, JWT access + refresh, ownership checks, rate limiting wired in, upload validation, CORS, secrets out of git | ✅ Done 2026-12-06 (`630b4d2`) |
| 6 | Frontend: React + Vite app in `web/` | ✅ Done 2026-12-06 (`292285a`) |
| 7 | AI: structured outputs, prompt versioning, large-document handling, citations, evaluation harness; Mailpit in Compose; X client real or labelled simulator | ✅ Done 2026-12-06 (`c45a8dd`) |
| 8 | CI (GitHub Actions), Helm/Kustomize overlays, KEDA autoscaling on Kafka lag | ✅ Done 2026-12-06 (`5157e66`; kind run pending) |
| 9 | Final documentation sync + interview guide | ✅ Done 2026-12-06 (uncommitted) |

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
Commit on branch `redesign` (Phase 0 is commit `4f87815`).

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

### 2026-11-29 — Phase 2: critical correctness fixes
Commit on branch `redesign` (after Phase 1 `b67ead1`). Design write-up: [06-reliability/README.md](06-reliability/README.md).

**Storage: F-04, F-28 (owner chose option 1, [ADR-0006](adr/0006-object-storage-s3-api.md))**
- `MinioStorageService` replaced by `S3StorageService` (AWS SDK v2 2.59.11, sync client, Netty excluded). No in-memory fallback: upload failure → HTTP 503, download failure → Kafka retry/DLQ.
- `StorageProperties` (`docpilot.storage.*`), `StorageConfiguration` (path-style, checksums `WHEN_REQUIRED`), `StorageHealthIndicator` (`storage` component).
- Storage keys sanitise client file names (no path segments).
- Compose / k8s: `rustfs/rustfs:1.0.7` service `object-storage` (ports 9000/9001), no init job (app creates the bucket). Local credentials `docpilot` / `docpilot_storage_secret`.
- Shipped config defaults to the local endpoint; AWS is only used when the endpoint is explicitly set to empty. Test profiles point at an unreachable endpoint.

**Transactions: F-01, F-06, F-10**
- `ContentGenerationService`: validate → RAG + LLM outside any transaction → persist in one `TransactionTemplate`. Invalid state → 409 with no status change. AI failure → `AiGenerationException` (HTTP 502), FAILED audit entry, document unchanged. Only `ANALYZED/FAILED` documents move to `PENDING_APPROVAL`; approved/sent documents are never pulled back.
- `CommunicationReviewService.reject`: document returns to `ANALYZED` only from `PENDING_APPROVAL`.
- `DocumentService.uploadDocument`: S3 upload before the transaction; document + audit + outbox in one transaction.
- `DocumentAnalysisService.analyze`: short tx (ANALYZING) → download/extract/embed/LLM with no tx → one tx (claim + analysis + ANALYZED + audit + outbox).
- `DocumentEmbeddingService.replaceChunks`: delete the document's chunks, then add (idempotent per document).

**Outbox: F-02, F-08, F-12**
- `OutboxWriter` (`Propagation.MANDATORY`) is the only way to append events; event id = outbox row id = payload `eventId` = `X-Event-Id`.
- `OutboxRelay`: `FOR NO KEY UPDATE SKIP LOCKED` claim, async batch send awaited once, per-aggregate ordering, attempts/last_error, retention purge (`docpilot.outbox.retention`, default 7 days), `X-Schema-Version: 1` header. Runs in API and worker (`SchedulingConfig` in common).
- Migration **V7**: `published_at`, `attempts`, `last_error`; partial indexes; `SENDING` communication status.

**Idempotency + delivery: F-07, F-09**
- `IdempotentConsumerService.claim` (MANDATORY tx) throws `DuplicateEventException`; `executeIfNew` runs claim + action in one transaction.
- New `DeliveryStateService`: `APPROVED|FAILED → SENDING → SENT|FAILED` with optimistic locking; SENDING after a crash is never auto-resent. `markSent` also sets the document `SENT` (F-10).
- New `ProtectedCallExecutor`: circuit breaker + time limiter around a `Future` (timeouts really cancel). `EmailService` / `SocialMediaService` are thin; direct Kafka sends removed.
- Retries: one layer per call. `RetryHelper` now uses Spring Framework 7 `org.springframework.core.retry` (spring-retry dependency removed) and is used only for the synchronous AI call in the API. SMTP/X/embedding/analysis calls no longer retry internally; time limiter default 5 s (> SMTP 3 s timeouts).

**Bug found by the end-to-end test (fixed):** `OutboxRelay.scheduledRelay()` called `this.publishPendingEvents()`, bypassing `@Transactional` (the same self-invocation trap as F-01), so the SKIP LOCKED query failed with "No active transaction" and nothing was published. The relay now opens its transactions with `TransactionTemplate`; regression test `scheduledRelayRunsWithoutCallerTransaction`.

**Hardening found by the final test run (fixed):** with Kafka unreachable, each `send()` blocked for `max.block.ms` (default 60 s) per row while the relay held the row locks. Producer `max.block.ms` is now 5 s, and the relay stops sending the rest of a batch after the first synchronous send failure (those rows stay pending without counting an attempt). The common test profile now disables the background relay (it competed with the relays the tests drive). Regression test `stopsBatchWhenKafkaUnavailable`.

**Tests added / rewritten**
- New: `OutboxRelaySkipLockedIntegrationTest` (two concurrent relays on real Postgres publish each event exactly once; SQL verified to contain `skip locked`; scheduled-path regression), `S3StorageServiceIntegrationTest` (RustFS), `S3StorageServiceUnavailableTest`, `DeliveryStateServiceTest`, F-10 cases in `ContentGenerationServiceTest` / `CommunicationReviewServiceTest`, F-04 case in `DocumentServiceTest`.
- Rewritten for the new design: `OutboxRelayTest`, `RetryHelperTest`, `EmailServiceTest`, `SocialMediaServiceTest`, `ExternalCallRetryPolicyIntegrationTest` (now asserts single-attempt clients).
- Updated to the corrected behaviour: `ContentGenerationIntegrationTest` (409 / 502, document unchanged).
- Shared test fixtures in `docpilot-common/src/testFixtures`: `S3TestContainer` (RustFS + `DynamicPropertyRegistrar`), `NoOpTransactionManager`.

**New script:** `scripts/smoke-test.sh`: end-to-end walkthrough against a running stack (needs only curl + python3).

#### Test results (Phase 2)
- Full suite: see "Final run" below (run with `caffeinate -i`).
- An earlier 19-minute run was caused by macOS idle sleep during the run (confirmed in `pmset -g log`), not by the code. Use `caffeinate -i ./gradlew test` for long unattended runs.
- **Final run:** **139 / 139 passing** (common 53, api 41, worker 45), `BUILD SUCCESSFUL in 4m 30s`.
- **End-to-end on the real Compose stack** (re-run after the final relay change; same result) (`docker compose up -d --build`, all containers healthy): `scripts/smoke-test.sh` → **10 passed, 0 failed**. Social post SENT; email FAILED after 3 Kafka attempts and landed in `content.approved.dlq` (expected until Compose gets an SMTP sink, F-20). Every outbox event published exactly once with relays running in both API and worker.

### 2026-12-05 — Phase 3: domain + database redesign
Commit on branch `redesign` (after Phase 2 `67f2e80`). Owner approved the phase ("start the phase 3"). Design: [ADR-0007](adr/0007-separate-lifecycles-rich-domain-model.md). Schema: [04-data/current-schema.md](04-data/current-schema.md).

**Migration V8** (`V8__domain_redesign.sql`, converts existing rows)
- `documents`: lifecycle `UPLOADED → PROCESSING → READY | FAILED` (old `ANALYZING` → `PROCESSING`; `ANALYZED/PENDING_APPROVAL/APPROVED/SENT` → `READY`; `FAILED` with an analysis → `READY`); `checksum_sha256`, `failure_reason`; `upload_timestamp` dropped.
- `communications`: `subject` / `body` (email subjects split out of the old `Subject:` line), `approved_at`, `sent_at`, `destination`, `external_id`, `failure_reason`, `delivery_attempts`; `EDITED` status and `edited`/`generated_content`/`edited_content` dropped; `edit_count` CHECK 0..1. New `communication_revisions` (1 = generated, 2 = user edit).
- `audit_events` replaces `activity_logs` (actor, entity, CHECK-constrained action, JSONB payload, identity id, append-only trigger). Old rows migrated; redundant `EMAIL/SOCIAL_SELECTED` rows dropped.
- `document_chunks` replaces `vector_store`: JSONB metadata, generated `document_id`/`chunk_index`, FK `ON DELETE CASCADE`, `UNIQUE (document_id, chunk_index)`. Spring AI `PgVectorStore` writes it unchanged (`table-name: document_chunks`, schema validation on). Orphaned chunks dropped.
- `document_analyses.key_facts JSONB`; `processed_events` composite PK `(consumer_name, event_id)`; `outbox_events.published` dropped (`published_at IS NULL` = pending); redundant indexes dropped.

**Domain model (F-15, F-10)**
- `Document`, `Communication`, `DocumentAnalysis`: no public setters; factories (`Document.uploaded`, `Communication.draft`) and transition methods. Enums define allowed transitions (`canTransitionTo`). `InvalidStateTransitionException` (409), `NotFoundException` (404).
- Generation, review and delivery never touch the document. A `document.uploaded` event for a READY document is skipped (closes a race where a late duplicate could leave the document stuck in ANALYZING); `markFailed` never downgrades READY.
- `AuditTrail` (MANDATORY transaction, like `OutboxWriter`); actor from `SecurityContextAuditActorProvider` in the API, `system` in the worker.
- `IdempotentConsumerService`: `INSERT ... ON CONFLICT DO NOTHING` (`claim` / `tryClaim`), scheduled purge after `docpilot.idempotency.retention` (P30D).
- Email subject parsing moved from send time (`EmailService.parseSubject`) to generation/edit time (`EmailContent.parse`). `CommunicationExecutionService` (test-only) deleted.
- Events: `ContentGeneratedEvent` / `ContentApprovedEvent` gained `subject` (additive, schema version stays 1).

**API**
- Not-found → 404 (F-18 partly); `CommunicationController` uses the new `CommunicationQueryService` instead of the repository.
- Response changes (no released client yet): documents `READY`, `checksumSha256`, `failureReason` (no `uploadTimestamp`); communications `subject`, `body`, delivery facts (no `generatedContent`/`editedContent`/`edited`); `/activities` returns audit events (`action`, `actor`, `details`). `PATCH` accepts `subject` + `body` (old `editedContent`/`content` names still accepted; a leading `Subject:` line is split out).
- New `GET /api/communications/{id}/revisions`.

**Tests (F-26)**
- H2 removed from API and worker. New test fixture `PostgresTestDatabase`: one pgvector container per JVM, a fresh database per Spring context, Flyway + `ddl-auto=validate`. `DomainFixtures` builds entities through real transitions.
- New: `DocumentTest`, `CommunicationTest`, `EmailContentTest`, `AuditEventRepositoryTest` (append-only trigger), `ProcessedEventRepositoryTest` (ON CONFLICT, purge), `PgVectorAnalysisIntegrationTest` (schema validation on, idempotent replace, FK + cascade), READY-skip regression in `DocumentAnalysisConsumerIntegrationTest`, 404 checks.
- `scripts/smoke-test.sh`: READY, 404, separate subject, single edit + 409, revisions, document stays READY, audit trail with actors.

#### Test results (Phase 3)
- V8 checked first on a scratch pgvector container with seeded legacy rows (every status, subject/no subject, edited, orphan chunk): all conversions as expected; append-only trigger, chunk FK, uniqueness and cascades verified.
- Full suite `caffeinate -i ./gradlew test --continue`: **168 / 168 passing** (common 78, api 42, worker 48), `BUILD SUCCESSFUL in 4m 40s`.
- End-to-end: `docker compose up --build` could not build the app images on this machine: the Gradle wrapper download inside the Docker build timed out three times (`services.gradle.org` answers in ~10 s, the wrapper timeout is 10 s); a network issue, not the code. Instead the Compose infrastructure (postgres, kafka, redis, object-storage, jaeger) was started and the API and worker boot jars were run locally on JDK 25 with the `local` profile.
  - Flyway applied V8 to the **existing Phase 2 database** (V7, 3 documents, 4 communications, 26 activity rows, 3 chunks): documents → READY, email subjects split, 22 audit events, 3 chunks kept.
  - `scripts/smoke-test.sh` → **16 passed, 0 failed**. Social post SENT; email FAILED after 3 attempts (no SMTP server in Compose, F-20, expected).
  - Re-run `docker compose up -d --build --wait && scripts/smoke-test.sh` when the network allows, to cover the image build too.

### 2026-12-05 — Phase 4: async generation + SSE, modules, Micrometer Observation
Owner approved the phase ("start phase 4"). Design: [ADR-0008](adr/0008-async-generation-sse-modules-observation.md). Architecture: [02-architecture/current-architecture.md](02-architecture/current-architecture.md). Events: [03-design/event-catalog.md](03-design/event-catalog.md).

**Asynchronous generation (F-05)**
- `POST /api/v1/documents/{id}/communications` → 202 + `REQUESTED` + `communication.requested` (outbox). New worker `CommunicationGenerationConsumer` + `ContentGenerationService` (moved from common): `REQUESTED → GENERATING` (short TX) → RAG + LLM (no TX) → `DRAFT` + revision 1 + `communication.generated` (TX with idempotency claim).
- Failure → `GENERATION_FAILED` + `communication.generation-failed` per attempt, rethrown for Kafka retry/DLQ; `POST /api/v1/communications/{id}/retry` afterwards. `RetryHelper` and `AiGenerationException` deleted (last in-process retry, F-09).
- Domain: `Communication.request/startGeneration/completeGeneration/markGenerationFailed/retryGeneration`; statuses `REQUESTED`, `GENERATING`, `GENERATION_FAILED`.
- Migration **V9**: nullable `body` guarded by CHECK, `tone`, `target_platform`, `generation_attempts`, `COMMUNICATION_REQUESTED` audit action, `documents.trace_parent` dropped, unpublished outbox rows moved to renamed topics.

**Server-Sent Events**
- `GET /api/v1/documents/{id}/events`: `snapshot` then one event per status change, heartbeat 15 s (`DocumentEventStream`). `PipelineEventListener` consumes the status topics with a per-instance group (random suffix, latest offset) and forwards ids/type/status/reason only. `docpilot.sse.kafka.enabled=false` keeps it from connecting in tests.
- Error responses always set `Content-Type: application/json` (otherwise a 404 for an SSE client failed to render).

**Events (ADR-0001 names)**: `document.analysis-failed` (new), `communication.requested` (new), `communication.generated` (was `content.generated`), `communication.generation-failed` (new), `communication.approved` (was `content.approved`), `communication.delivered` (was `communication.sent`), `communication.failed`. Classes renamed accordingly; all implement `DomainEvent`; consumers use `InboundEvent` (F-16).

**Delivery (F-16)**: `DeliveryService` + `DeliveryChannel` (`EmailDeliveryChannel`, `SocialDeliveryChannel`) replace `EmailService` / `SocialMediaService`.

**API (F-18)**: routes only under `/api/v1` (auth, admin and aliases included); `GET /api/v1/documents` paginated (`page`, `size` ≤ 100); remaining inline FQCNs removed.

**Observability (F-17)**
- `DocPilotTracer` deleted. `PipelineObservations` (stages, provider calls; same metric names), Spring Kafka template/listener observation, Spring AI's built-in observations.
- `TraceContext`: `OutboxWriter` stores the current `traceparent`; `OutboxRelay` publishes inside a span continuing it. Delivery executor wrapped with context propagation. `@Scheduled` runs not observed (`ObservationPredicate`). Dashboard queries updated (error tag, `gen_ai` metrics).
- **Bug found (pre-existing since Phase 1):** `OTEL_EXPORTER_OTLP_ENDPOINT` is the collector base URL; Compose and k8s set `.../v1/traces`, so the exporter posted to `/v1/traces/v1/traces` (404) and no span ever reached Jaeger. Fixed in Compose, k8s and both `application.yml`.

**Modules (F-13) and schema owner (F-14)**
- `docpilot-common` split into `libs/domain`, `libs/observability`, `libs/persistence` (repositories, audit trail, migrations), `libs/messaging` (events, outbox, idempotency, Kafka config, DLQ tools, lag monitor), `libs/ai`, `libs/storage`; apps moved to `apps/api`, `apps/worker`. API has no Spring AI dependency. Test fixtures moved with their modules (`DomainFixtures`, `PostgresTestDatabase` + `PostgresIntegrationTest`, `S3TestContainer`).
- ArchUnit `ArchitectureTest` in both apps (framework-free domain, no public entity setters, libraries never depend on apps, only messaging touches `KafkaTemplate`, no repositories in controllers/consumers, no AI in the API).
- Worker `spring.flyway.enabled: false` (test profiles enable it). Dockerfile/Compose/Makefile: `APP=api|worker`, jars `docpilot-api.jar` / `docpilot-worker.jar`.

**Tests**: new `CommunicationRequestIntegrationTest` (202, 404/409/400, retry, SSE), `CommunicationGenerationIntegrationTest` (worker, embedded Kafka: grounded email/social, AI failure → `GENERATION_FAILED` after retries), `ContentGenerationServiceTest` (rewritten), `DeliveryServiceTest`, `TracePropagationIntegrationTest`, `ObservabilityPipelineTest` (rewritten), domain async-lifecycle tests, `ArchitectureTest` ×2. Tests that redeliver the same record now send a copy (`KafkaTestRecords.copyOf`): Kafka seals headers after a send and the producer observation adds trace headers.

#### Test results (Phase 4)
- Full suite after `./gradlew clean`: **186 / 186 passing** (domain 32, observability 6, persistence 10, messaging 18, storage 5, api 54, worker 61), `BUILD SUCCESSFUL in 2m 32s`.
- End-to-end on the Compose stack (`docker compose up -d --build --wait`, images built this time, so the Phase 3 build path is covered too): Flyway (API only) applied V9 to the existing Phase 3 database; the worker logged no Flyway activity. `scripts/smoke-test.sh` → **22 passed, 0 failed** (async generation, single edit + 409, pagination, SSE stream with requested/generated/approved/delivered/failed events, audit trail with actors). Email FAILED as expected (no SMTP in Compose, F-20).
- Jaeger: one trace runs from `http post /api/v1/communications/{id}/approve` (API) through `outbox publish communication.approved` (worker relay), the Kafka send, `stage delivery`, `x_api post_tweet`, `outbox publish communication.delivered`, to the API's SSE consumer. After filtering scheduled runs: 53 worker traces in 3 minutes (≈360 before), no export errors.

### 2026-12-06 — Phase 5: security
Owner approved the phase ("start phase 5"). Design: [ADR-0009](adr/0009-security-tokens-ownership-limits.md). Overview + threat model: [07-security/README.md](07-security/README.md). Fixes **F-11**.

**Accounts and tokens**
- Migration **V10**: `users` (normalised unique email, BCrypt hash, role USER/ADMIN, enabled), `refresh_tokens` (SHA-256 hash, family, expiry, absolute session end, revocation reason), `documents.owner_id` NOT NULL FK (existing rows → disabled placeholder `legacy-owner@docpilot.invalid`, created only if documents exist), `communications.approved_by`, `audit_events.actor_id`.
- Domain: `User`, `UserRole`, `RefreshToken` (start/rotate/revoke), `Document.ownerId`, `Communication.approve(when, approver)`, `AuditEvent.actorId`.
- jjwt + hand-written `JwtAuthenticationFilter`/`JwtService` replaced by Spring Security's OAuth2 resource server (`JwtConfiguration`: Nimbus HS256 encoder/decoder, issuer + audience validators, `roles` claim → authorities). In-memory users and `DOCPILOT_DEFAULT_USER_*`/`DOCPILOT_ADMIN_*` removed.
- `AuthService` + `AuthController`: `register` (201), `login` (email), `refresh` (cookie; rotation, reuse revokes the family, 401 clears the cookie), `logout` (204), `me`. `RefreshTokenService` locks the token row, never throws inside the transaction (so a family revocation commits), purges ended sessions daily. `BootstrapAdminInitializer` creates the first admin from env. `PasswordPolicy` 12 chars..72 bytes. Metrics `docpilot.auth.{registrations,logins,refreshes}`.

**Authorization**
- `AuthenticatedUser` controller parameter (argument resolver); services take `ownerId` and use owner-scoped repository methods (`findByIdAndOwnerId`, `findByOwnerId`, `CommunicationRepository.findByIdAndOwner`); foreign → 404. Admins: only `/api/v1/admin/**` and actuator.
- `SecurityConfig`: stateless, JSON 401/403, public auth endpoints, default deny, management-port-aware actuator rules. `AuditTrail` records email + user id.
- ArchUnit: no `SecurityContextHolder` in controllers/services; services must not call unscoped `findById`/`findByIdWithDocument`.

**Rate limits, uploads, HTTP**
- `ratelimit/`: `RedisRateLimiter` (Lua fixed window, fail open with back-off), `RateLimitFilter` after bearer auth (auth per IP, upload/generation/api per user), login per email in `AuthService`; 429 + `Retry-After`. Old unused `DistributedRateLimiter` deleted.
- `upload/UploadValidator`: Tika content detection (PDF, text, DOCX), 10 MB (413), other types 415, filename sanitising; `DocumentResponse` no longer exposes `storageKey`.
- CORS from `DOCPILOT_CORS_ALLOWED_ORIGINS` (no wildcards); `GlobalExceptionHandler`: generic 500, 400 for malformed bodies/ids, 401/413/415/429; `server.error.include-*: never`.
- Actuator on management port 8090 (Compose 127.0.0.1 only, k8s ClusterIP `docpilot-api-management`, Prometheus target updated).

**Secrets out of git**
- No secret defaults in any yml. `.env.example` + `scripts/init-env.sh` (random values, mode 600, never overwrites); Compose uses `${VAR:?...}`; `local` profile imports `.env`; Makefile targets depend on `.env`; Grafana admin password from env.
- k8s: `02-secret.yaml` deleted; kustomize `secretGenerator` from ignored `k8s/secrets.env` (`secrets.env.example`); default-user config removed.

**Tests**: new `UserTest`, `RefreshTokenTest`, `UserAndRefreshTokenRepositoryTest`, `V10MigrationTest` (migrates a V9 database with a document → legacy owner), `AuthenticationIntegrationTest`, `OwnershipIntegrationTest` (every endpoint as another user and as admin → 404), `BootstrapAdminInitializerTest`, `RateLimitIntegrationTest` + `RedisRateLimiterTest` (Redis container), `UploadValidatorTest`, upload 413/415 in `DocumentControllerTest`. `@WithDocPilotUser` creates a real user + `JwtAuthenticationToken`. Test databases get a fixture owner via the Flyway `afterMigrate` callback in `classpath:db/testdata` (persistence test fixtures). Old JWT/rate-limiter tests deleted with their classes.
- `scripts/smoke-test.sh`: register two users, email login, HttpOnly cookie, `/auth/me`, refresh rotation + reuse → session revoked, 401 without token, disguised upload 415, user B 404 on A's document/communications/approve and empty list, audit actors are emails, USER 403 / bootstrap ADMIN 200 on the admin API, logout, metrics not public on 8080.

#### Test results (Phase 5)
- Full suite: **215 / 215 passing** (domain 40, observability 6, persistence 15, messaging 18, storage 5, api 70, worker 61).
- End-to-end on the Compose stack (`scripts/init-env.sh`, then `docker compose up -d --build --wait`; `.env` set to the existing volumes' old Postgres/RustFS passwords): Flyway applied **V10 to the existing Phase 4 database**: its 7 documents now belong to the disabled `legacy-owner@docpilot.invalid`; bootstrap admin created. `scripts/smoke-test.sh` → **41 passed, 0 failed**. Email FAILED as expected (no SMTP, F-20). Prometheus scrapes the API on `docpilot-api:8090` (target up); 8090 is published on 127.0.0.1 only; the application port serves no actuator endpoints.

### 2026-12-06 — Phase 6: web app
Owner approved the phase ("start phase 6"). Design: [ADR-0010](adr/0010-web-app-stack-session-contract.md). Overview: [09-frontend/README.md](09-frontend/README.md).

**Web app (`web/`)**
- React 19, TypeScript 6.0, Vite 8 (Node 26, `.nvmrc`), React Router 8 (pages other than the list lazy-loaded), TanStack Query 5, Tailwind 4 with a few own components, react-hook-form + zod, lucide icons. TypeScript 7 skipped: typescript-eslint/openapi-typescript do not support it yet (npm `overrides` widens openapi-typescript's TS peer).
- Screens: sign in, register (password policy mirrored), document list + drag-and-drop upload (type/size checked first; 413/415/503 explained; polls while analysing), document page (live status over SSE, analysis, new draft with type/tone/platform, drafts with edit-once, two-step approve, reject, retry, generated-vs-edited history, activity timeline), dead letters (ADMIN: inspect + replay), not found.
- Session: access token in memory only; restore via `/auth/refresh` on load; refresh single-flight per tab + Web Lock across tabs; refresh 30 s before expiry; one retry on 401 with the body buffered once; logout broadcast to other tabs; query cache cleared when the session ends.
- SSE: fetch + `eventsource-parser` with `Authorization` header; snapshot seeds the cache, events invalidate queries; back-off 1/2/5/10 s; 403/404 stop.
- Typed client: `openapi-fetch` + types generated from the committed `web/openapi.json` (`npm run api:types`).

**API (for the web app)**
- `GET /api/v1/documents/{id}/analysis` (summary, category, key facts; owner-scoped; 404 until analysed) — `DocumentAnalysisQueryService`.
- OpenAPI contract: `OpenApiContractCustomizer` (response records: all fields required, JSpecify `@Nullable` → `type: [x, "null"]`; request records: non-`@Nullable` required; `ErrorResponse` schema on all 4xx/5xx), `springdoc.default-produces-media-type: application/json`, sorted keys; `OpenApiContractTest` compares the live document with `web/openapi.json` (`make openapi-update` accepts a change). `@Nullable` added to nullable DTO components. `DlqReplayResponse` replaces an untyped map.

**Delivery**
- `web/Dockerfile` (Node build → `nginx:1.31-alpine` as non-root user): serves the app, proxies `/api` with SSE settings, CSP and security headers, SPA fallback, `/healthz`. Compose service `docpilot-web` on **:4173**. Vite dev server on :5173 proxies `/api` too, so the browser always sees one origin.
- Makefile: `web-install`, `web-dev`, `web-test`, `web-build`, `web-e2e`, `openapi-update`; `build-images` builds the web image. Root `.dockerignore` excludes `web/` from the JVM build context.
- Bug found on the way: nginx's `$host` drops the port, so the API saw `Host: localhost` with `Origin: http://localhost:4173` and Spring's CORS filter rejected same-origin POSTs (403). The proxy now forwards `$http_host`.

**Tests**: web — Vitest + Testing Library + MSW 3: session single-flight/401/5xx, token retry with body, refresh before expiry, error mapping, SSE parsing/404 stop/back-off, sign-in/registration/restore/sign-out/admin guard, list/upload/client-side and server rejections, document page, draft request, edit-once, 280-char limit, two-step approve, retry, delivery results. Playwright `e2e/flow.spec.ts` against Compose: register → sign in → upload → live analysis → social post → edit → approve → sent → email draft → reject → reload (session restored) → sign out. API — `OpenApiContractTest`, analysis endpoint in `OwnershipIntegrationTest` and `DocumentControllerTest`.

#### Test results (Phase 6)
- Backend `caffeinate -i ./gradlew test --continue`: **220 / 220 passing** (domain 40, observability 6, persistence 15, messaging 18, storage 5, api 75, worker 61).
- Web `npm run lint && npm run typecheck && npm test`: clean, **38 / 38 passing**; `npm run build`: main bundle 394 kB (125 kB gzip), pages lazy.
- End-to-end on the rebuilt Compose stack: `scripts/smoke-test.sh` **41 passed, 0 failed**; Playwright flow **1 / 1 passing** in Chromium (screenshots reviewed: list, document, drafts, confirmation, sent).

### 2026-12-06 — Phase 7: AI quality, cost visibility, delivery providers
Owner approved the phase ("start phase 7"). Before starting, the owner chose to commit Phase 6 first (`292285a`, `gradle.properties` left untracked) and picked **both** X options (simulator by default + real client). Design: [ADR-0011](adr/0011-ai-pipeline-structured-grounded-measured.md). Overview: [05-ai/README.md](05-ai/README.md).

**AI library (`libs/ai`, still a leaf: no domain/persistence)**
- `AiGateway`: every model call; native structured output (`ENABLE_NATIVE_STRUCTURED_OUTPUT`; for OpenAI a JSON schema `response_format`), prompts rendered first and `NoOpTemplateRenderer` for the call (braces in documents are safe), model + token usage from the response metadata, cost from `docpilot.ai.pricing` (exact name or longest prefix; unknown model → no cost), `AiInvocationRecorder` port, Micrometer `docpilot.ai.calls|tokens|cost`. No retry.
- `PromptCatalog`: `prompts/<id>/<version>/{system,user}.st` for `analysis`, `analysis-section`, `analysis-merge`, `email`, `social` (v1); label `<id>.<version>@<sha256-12>`; unknown configured version fails at startup.
- `UntrustedText` (delimiters + escaping, control characters dropped), `SocialText` (grapheme-safe truncation, F-19 emoji), `TokenCounter` (JTokkit).
- `DocumentAnalyzer`: size check before any cost; ≤ 12k tokens single pass; above: map-reduce over 6k-token sections (4 concurrent, context-propagating virtual threads), hierarchical reduce; > 150k tokens `DocumentTooLargeException`.
- `GroundingRetriever`: whole document as sources if it fits 6k tokens, otherwise summary + up to 5 key-fact queries, 3 each, max 8 sources, document order; labels `S<chunk+1>`.
- `CommunicationWriter`: `EmailDraft` / `SocialPost` with citations; citations to unknown ids dropped, quotes verified against the source; subject cleaned; post fitted to 280.
- `MockChatModel` rewritten: answers in the requested schema (from native options or the format instructions), grounded in the tagged prompt content, real citations, estimated usage, model `docpilot-mock`. `AiAnalysisService`, old `DocumentAnalysisResult` and `DefaultXApiClient` removed.

**Worker**
- `DocumentAnalysisService`: extract → size check → embed → analyse; stores provenance; audit details carry strategy, sections, model, prompt, tokens. `DocumentTooLargeException` registered as not retryable (`KafkaRetryClassification`; the classifier looks through the consumer's wrapping exception).
- `ContentGenerationService`: retriever + writer; stores model, prompt version and citations JSON with revision 1; audit details with citation counts and truncation.
- `JpaAiInvocationRecorder` (own short transaction per row, never throws).
- Config: `spring.ai.openai.max-retries: 0` + `timeout: 60s` (Spring AI's default of 3 client retries broke F-09), `max.poll.interval.ms` 10 min, AI limits/prompts/pricing keys, local profile mail → `localhost:1025`.
- Delivery: `DeliveryChannel.send` returns `DeliveryReceipt(externalId, simulated)`; `SimulatedXApiClient` (default) and `XApiV2Client` (`POST /2/tweets`, `OAuth1Signer` HMAC-SHA1, 2 s/3 s timeouts, credentials checked at startup) selected by `docpilot.delivery.x.mode`.

**Schema V11**: `ai_invocations`; provenance columns on `document_analyses`; `model`, `prompt_version`, `citations` (JSONB array, CHECK), `delivery_simulated` on `communications`. Applied on top of the existing Phase 6 Compose database without problems.

**API**: `DocumentAnalysisResponse.provenance` (`AnalysisProvenance`), `CommunicationResponse.citations|model|promptVersion|deliverySimulated`, `GET /api/v1/admin/ai-usage?days=` (`AiUsageQueryService`; totals, per operation/model, recent failures). OpenAPI snapshot regenerated.

**Web**: analysis provenance footer; Sources panel on drafts (verified / not found word for word, generating model + prompt); "Simulated delivery: not published to X"; admin page **AI usage** (`/admin/ai-usage`, lazy).

**Evals** (`libs/ai/src/evals`, `./gradlew :libs:ai:evals`, `make evals` / `make evals-live`): 9 cases, 115 deterministic checks; mock run is part of `check` and must pass 100 %; live run (`-Pevals.live`, `OPENAI_API_KEY`) needs 90 %, never cached; report in `libs/ai/build/reports/evals/`. A planted wrong expectation was caught (checks can fail). The large case is map-reduced (6 sections) and keeps facts from the first and last section.

**Compose / scripts**: Mailpit `axllent/mailpit:v1.34.0` (UI/API :8025, SMTP :1025, `readyz` healthcheck; tag verified by pulling); worker env for mail, AI mock/key, `DOCPILOT_WORKER_CONFIG_JSON` (→ `SPRING_APPLICATION_JSON`, for model + price), X mode and credentials; `make up-infra` includes Mailpit; `.env.example` / `init-env.sh` new keys. Smoke test: provenance, verified citation, prompt version, simulated social post, email SENT and found in Mailpit, AI usage for admin.

**Build**: test JVMs get `maxHeapSize 1g` and `spring.test.context.cache.maxSize=8`: the worker's test JVM hit `OutOfMemoryError` in ArchUnit's class import once the new test contexts were added (this had also shown up as a "skipped" `ArchitectureTest`).

**Tests added**: libs/ai — `AiGatewayTest` (structured call, native schema in options, failure recorded), `AiPricingTest`, `TextSafetyTest`, `PromptCatalogTest`, `DocumentAnalyzerTest` (single pass, map-reduce + hierarchical merge, size limit), `CommunicationWriterTest`, `GroundingRetrieverTest`. Worker — `LargeDocumentAnalysisIntegrationTest` (map-reduce provenance + one invocation row per call; too-large → one attempt, no embedding, no model call, DLQ), `OAuth1SignerTest` (X's published signature example), `XApiClientsTest` (mock server: signed JSON, 429, missing credentials, no id), F-09 check for the model call in `ExternalCallRetryPolicyIntegrationTest`, provenance/citations/invocations in `CommunicationGenerationIntegrationTest`, simulator label in `DeliveryChannelIntegrationTest`; `ContentGenerationServiceTest` rewritten. Persistence — `AiInvocationRepositoryTest`. Domain — `AiProvenanceTest`. API — `AiTransparencyIntegrationTest`. Web — sources, simulated delivery, provenance, admin AI usage (8 tests). Playwright flow asserts provenance, sources and the simulator label.

#### Test results (Phase 7)
- Backend `caffeinate -i ./gradlew test :libs:ai:evals --continue`: **270 / 270 passing**, 0 skipped (domain 45, observability 6, persistence 20, messaging 18, storage 5, ai 25, api 78, worker 73); evals (mock) **115 / 115 checks**.
- Web `npm run lint && npm run typecheck && npm test`: clean, **46 / 46 passing**; `npm run build`: main bundle 395 kB (125 kB gzip), AI usage page 4.4 kB lazy.
- End-to-end on the rebuilt Compose stack: `scripts/smoke-test.sh` **48 passed, 0 failed**; Playwright flow **1 / 1 passing** (screenshots reviewed: analysis provenance, draft sources, simulated delivery).
- Not run: `make evals-live` (no OpenAI key here) and posting to the real X API (no credentials); the real X client is covered by mock-server tests and the published OAuth signature example only.

### 2026-12-06 — Phase 8: CI, Kubernetes overlays, Gateway API, KEDA
Owner approved the phase ("start phase 8") and the commit (`5157e66`). Design: [ADR-0012](adr/0012-delivery-ci-kustomize-gateway-keda.md). Operations guide: [10-operations/README.md](10-operations/README.md). Findings F-21 and F-22 closed.

**CI (`.github/`)**: `ci.yml` — backend (`./gradlew build`: all tests, ArchUnit, OpenAPI contract, mock evals), web (lint, typecheck, Vitest, build), lint (`scripts/k8s-validate.sh`, actionlint, shellcheck ≥ warning), e2e (builds the three images with the GHA cache, Compose `--wait`, smoke test, Playwright; logs/traces as artifacts on failure), publish (main only: GHCR `sha-<commit>` tags, SBOM + provenance). `codeql.yml` (Java + TypeScript, `security-extended`, build-mode none), `evals-live.yml` (manual, secret `OPENAI_API_KEY`, optional model), `dependabot.yml` (Gradle, npm, Dockerfiles, Compose, Actions). All actions pinned to commit SHAs (versions looked up 2026-12-06).

**Kubernetes (`k8s/`, Kustomize; Helm rejected in ADR-0012)**: `base/` (web, api, worker split into `docpilot-worker-{analysis,generation,delivery}` by the consumer-role flags, HTTPRoute, generated ConfigMap), `components/in-cluster-infra` (Postgres, Kafka, RustFS as StatefulSets with volumes; Redis, Mailpit, Jaeger, Prometheus with pod discovery + RBAC), `components/autoscaling` (KEDA ScaledObjects on each role's consumer-group lag, thresholds 3/5/20, `bootstrapServersFromEnv`; HPAs on CPU for api/web), `overlays/dev` (kind: secretGenerator from `secrets.env`, Envoy Gateway HTTP listener, `:dev` images with `imagePullPolicy: Never`, small requests for a 4 GB Docker VM), `overlays/production` (managed-service endpoints as `example` placeholders, ExternalSecret, HTTPS Gateway with cert-manager + redirect, PDBs, topology spread, min 2 replicas, 6 partitions/max consumers, GHCR images). Gateway API instead of Ingress (ingress-nginx retired March 2026). Hardened pods (numeric non-root users, read-only root FS, no capabilities, RuntimeDefault seccomp, no SA token), startup probes, `preStop` sleep, no `replicas` field under autoscalers, worker init container waits for the API's readiness (schema). `scripts/kind-up.sh` (cluster with pinned node image, Envoy Gateway v1.10.0, KEDA 2.21.1, metrics-server v0.9.1, image build + load, random secrets, apply, wait), `scripts/k8s-validate.sh` (render all overlays, reject `:latest`/untagged images, kubeconform strict with CRD schemas). Makefile: `kind-up`, `kind-down`, `k8s-dev-apply`, `k8s-dev-forward`, `k8s-validate` (replace `k8s-apply`/`k8s-delete`).

**Application changes**
- API `docker` profile: `server.forward-headers-strategy=native` (Tomcat RemoteIpValve; trusted proxies = private ranges). The per-IP auth limit counts real clients behind nginx/the Gateway, and appended `X-Forwarded-For` entries cannot dodge it.
- Web nginx: keeps an outer proxy's `X-Forwarded-Proto` and sends `X-Forwarded-Port` (outer value, else the port from `Host`). Found by the Playwright run: with forwarded headers on, the valve reset the port to 80 and every browser POST on :4173 got 403 (the smoke test sends no `Origin` and passed). `worker_processes 2` (the autotune entrypoint script cannot edit a read-only config).
- Worker: `DOCPILOT_EMAIL_CONSUMER_ENABLED` / `DOCPILOT_SOCIAL_CONSUMER_ENABLED` placeholders (role per Deployment). `KafkaLagMonitor` tracks `docpilot-generation-group` (was missing) instead of the unused `docpilot-api-group`.
- Logback: in the `docker` profile stdout only (no `logs/` file; required by the read-only root FS).
- Compose: `DOCPILOT_RATELIMIT_AUTH_LIMIT` passthrough (default 20; CI uses 200 because the smoke test and Playwright share the Docker gateway address).

**Images**: jlink runtime from `jdeps` (+ charsets, zipfs, naming.dns, jcmd) on `alpine:3.24` (62 MB, was 187 MB); Boot jar extracted into layers (dependencies / loader / snapshot / application with the project's own libs); `USER 10001:10001` (JVM) and `USER 101:101` (web); `-XX:+ExitOnOutOfMemoryError`. API 550 → 359 MB, worker 798 → 608 MB; the application layer is ~86 kB. A first version copied only `app.jar` from the application layer and missed the project libraries (`persistence`, `messaging`, …); the API failed at startup on Compose, then fixed (jdeps now also analyses them). Gradle wrapper: `networkTimeout` 120 s, 3 retries (the 10 s timeout failed image builds on a slow link, see notes).

**Other**: Apache-2.0 `LICENSE` (README badge already said so). Docs: ADR-0012, `10-operations/README.md` (ways to run, kind, autoscaling, production checklist, CI, configuration reference, runbooks), README (Kubernetes + CI sections, Makefile table), `07-security` (forwarded client IP, k8s secrets), `status.md`, review F-21/F-22, `docs/README.md`, `CLAUDE.md` commands/layout.

**Tests added**: `ForwardedHeadersIntegrationTest` (real Tomcat on a random port + Redis container): forwarded client address counted, spoofed left-hand entries ignored, forwarded scheme/host same-origin, forwarded port on a non-default port; each with a negative control (403 without the header).

#### Test results (Phase 8)
- Backend `caffeinate -i ./gradlew cleanTest test :libs:ai:evals --no-build-cache --continue`: **273 / 273 passing**, 0 skipped (domain 45, observability 6, persistence 20, messaging 18, storage 5, ai 25, api 81, worker 73); evals (mock) **115 / 115 checks**. Then one more test added to `ForwardedHeadersIntegrationTest`, class rerun **4 / 4** (total 274).
- Web `npm run lint && npm run typecheck && npm test`: clean, **46 / 46 passing**.
- Kubernetes: `scripts/k8s-validate.sh` renders dev (37 objects) and production (21), **58 / 58 valid** (kubeconform strict, Kubernetes + KEDA/Gateway API/External Secrets schemas). nginx config checked with `nginx -t`.
- Workflows: actionlint clean; shellcheck (warning level) clean on `scripts/*.sh`.
- End-to-end on Compose with the new images: `scripts/smoke-test.sh` **48 passed, 0 failed** (twice, before and after the nginx port fix); Playwright flow **1 / 1 passing** after the fix (failed before it, see above). Through nginx: same-origin POST → 400 (reaches validation), with forwarded `https` → 400, foreign `Origin` → 403.
- Image build caveat: during the session Docker containers on this machine could not reach `release-assets.githubusercontent.com` (where services.gradle.org redirects the Gradle distribution), while the host could. The final API/worker images were therefore built from host-built boot jars with the same Dockerfile minus the two Gradle steps (extraction, jdeps, jlink and runtime stages identical); the web image was built with the real Dockerfile. A full `docker compose build` of the JVM images with the final Dockerfile has not completed here; CI's e2e job does it.
- **Not run:** `make kind-up` (kind is not installed, and downloading the binary was not allowed in this session), so the Gateway, the worker roles on Kubernetes, KEDA scaling, HPAs and the init container are validated against schemas only, not on a live cluster. GitHub has not run the workflows (nothing pushed). `make evals-live` and the real X API as before.

### 2026-12-06 — Phase 9: documentation sync, interview guide, CI fix
Owner approved the phase ("start phase 9"), and during it the CI fix below ("Fix it in Phase 9").

**CI fix (found by reading the first GitHub runs).** Both runs on `redesign` failed in the backend job ("Build and test", no test reports) and the e2e job (image build at `./gradlew bootJar`). Root cause: `gradle/wrapper/gradle-wrapper.jar` was never committed. `.gitignore` re-included it before `*.jar`, and the later rule wins, so `./gradlew` broke on every fresh clone; local builds hid it. Fix: re-include after `*.jar` (with a comment) and add the jar. Its SHA-256 equals Gradle's published checksum for 9.9.3 (`621008af…`). CI's "Collect logs" step also failed when the stack never started (Compose needs `.env`); it now creates one. Nothing else in the code changed.

**Documentation**
- New: [08-observability/README.md](08-observability/README.md) (where to look, one trace across the outbox, logs and correlation ids, metric catalogue with the real Prometheus names taken from a running stack, PromQL for common questions, health, gaps: no alerts, no percentiles). New: [interview-guide.md](interview-guide.md) (pitch, what to draw, decisions with alternatives, deep-dive answers, stories, limits, numbers, demo script).
- Synced with the code: `02-architecture` (Phase 8 header, Kubernetes deployment diagram, V1–V11, role variables, forwarded headers, init container), `03-design/event-catalog` (partitions, KEDA, not-retryable `DocumentTooLargeException`), `04-data` (no schema change in Phase 8), `06-reliability` (stale "LLM down → HTTP 502" row removed, outbox query uses `published_at IS NULL`, new failure modes: pod stopped mid-record, Redis, API, database down), `07-security` (platform and supply-chain section, new threat rows), `09-frontend` (sources, provenance, AI usage page), `01-overview/requirements` (wrong retry design, DLQ paths and stack entries corrected; requirement-status table), `docs/README.md` index.
- README audited against the code (**F-24 closed**, all findings now closed): status banner names what is simulated or unverified; "enterprise-grade" and "semantic chunking" removed (chunking is token-based); ASCII diagram replaced by Mermaid with the web app, Mailpit and the X simulator; endpoint table adds `/documents/{id}/analysis` and `/admin/ai-usage`, `/ping` is authenticated, actuator is on the management port; 12 Compose services; clone URL; Redis is rate limiting, not a cache; walkthrough reads the analysis from `/analysis`; test list fixed (`AbstractPostgresRepositoryTest` no longer exists) and extended.
- Diagram fixes: three Mermaid sequence diagrams (02-architecture upload flow, 06-reliability outbox, 07-security tokens) did not render on GitHub: `;` inside a message ends the statement in Mermaid. The lock clause in 06 was checked against the SQL Hibernate actually issues (`for no key update of oe1_0 skip locked`, captured from `OutboxRelaySkipLockedIntegrationTest` with `SPRING_JPA_SHOW_SQL=true`).

#### Test results (Phase 9)
- Clean copy of the repository (tracked files + wrapper jar, without the owner's untracked `gradle.properties`, no build cache), as CI sees it: `./gradlew build --continue` **BUILD SUCCESSFUL**, 55/55 tasks executed, **274 / 274 tests**, evals **115 / 115**.
- Real Dockerfile from the clean copy: API and worker images built (359 MB / 608 MB). In Compose with those images: smoke test **48 passed, 0 failed**, Playwright **1 / 1**.
- Docs: all relative links and anchors in 29 Markdown files resolve (script; it was checked to catch a planted broken link and anchor). All 15 Mermaid diagrams render with `minlag/mermaid-cli:11.12.0`.
- `scripts/k8s-validate.sh` and actionlint unchanged and clean.
- Not run: CI on GitHub after the fix (needs a push); `make kind-up`; `make evals-live`; real X API (as before).

## Notes for the next session
- Phase 9 is **not committed**; `gradle.properties` stays untracked (owner's file). After the push, check the CI run on GitHub (the first green run confirms the wrapper fix).
- `OutboxRelay` / `OutboxEventRepository` Javadoc says `FOR UPDATE SKIP LOCKED`; Hibernate actually issues `FOR NO KEY UPDATE … SKIP LOCKED` (docs are right). Left alone: code comments were outside the Phase 9 scope.
- To finish verifying Phase 8 on a cluster: install kind, stop Compose (`make down`), `make kind-up`, `make k8s-dev-forward`, smoke test through :8088 (docs/10-operations "Smoke test on kind"), then watch KEDA scale `docpilot-worker-analysis` while uploading several documents (`kubectl -n docpilot get scaledobjects,hpa,pods -w`). Untested assumptions to check there: KEDA resolves `bootstrapServersFromEnv` through `envFrom` (ConfigMap); Envoy Gateway honours the HTTPRoute `RegularExpression` match and `timeouts.request: 0s` for SSE; the Envoy proxy Service labels used by `make k8s-dev-forward`; everything fits ~4 GB.
- Behind nginx in Compose every local client (smoke test, browser) reaches the API from the Docker gateway address, so they share the per-IP auth limit (20/min; `DOCPILOT_RATELIMIT_AUTH_LIMIT` raises it).
- Image builds download the Gradle distribution (services.gradle.org redirects to `release-assets.githubusercontent.com`). The wrapper now waits 120 s with 3 retries; if Docker cannot reach that host at all (seen on 2026-12-06 while the host could), build the boot jars on the host or retry later.
- zsh: `$a:latest` in a shell loop is the `:l` modifier (→ `apiatest`); write `${a}:latest`.
- Not in Phase 8 (possible follow-ups): NetworkPolicies, Grafana in the k8s overlays, multi-arch images (CI builds amd64 only), AOT cache / CDS for faster worker start, trimming non-Linux native jars (netty QUIC for macOS/Windows) from the worker image.
- Local default JDK is 17; Gradle auto-provisions JDK 25 through the foojay toolchain resolver. The Gradle daemon itself still runs on JDK 17 (fine for Gradle 9.9).
- All tests run on PostgreSQL. Spring tests in api/worker must `@Import(PostgresTestDatabase.class)` (or `WorkerTestcontainers`); there is no datasource in the test profiles, so a missing import fails fast.
- Tests are hermetic (only Docker is needed). Long unattended runs: `caffeinate -i ./gradlew test --continue`.
- End-to-end check: `docker compose up -d --build --wait && scripts/smoke-test.sh`.
- Gradle build cache + deleted classes: after deleting main classes, a test that still imported them compiled "successfully" from cached output. Run `./gradlew :<module>:clean ... --no-build-cache` when classes are deleted or moved.
- Prompt work: copy `prompts/<id>/v1` to `v2`, compare live eval reports, then switch `docpilot.ai.prompts.<id>`.
- Web app: `cd web && nvm use` (Node 26). Unit tests run in jsdom with Node's fetch: MSW handlers cannot use `request.formData()` for files (read `request.text()`), and Vitest's jsdom bridge renames uploaded files to "blob". MSW 3 uses `onUnhandledFrame` (not `onUnhandledRequest`); the first matching handler wins.
- API change that the web app sees → `make openapi-update`, then fix TypeScript errors; `OpenApiContractTest` fails until the snapshot is updated. Mark nullable DTO record components with JSpecify `@Nullable`.
- Secrets: `.env` (from `scripts/init-env.sh`) is required for Compose, `make run-*` and the `local` profile. Existing Postgres/RustFS volumes keep the passwords they were created with (`docpilot_secret` / `docpilot_storage_secret`): set those in `.env` or `docker compose down -v`. Secrets committed before Phase 5 stay in git history.
- Test profiles add `classpath:db/testdata` to `spring.flyway.locations` (fixture owner `…0f1` via `afterMigrate.sql`); a new test context that overrides Flyway locations needs it too.
- API test contexts still try to reach Kafka at startup (consider `spring.kafka.admin.auto-create=false` in test profiles).
- Before deploying Phase 4 over an existing Kafka: drain/replay the old DLQ topics (`content.approved.dlq`, ...); replays target topic names nothing consumes any more.
- Flyway's on/off condition is evaluated before `DynamicPropertyRegistrar` beans run: enable it in the test profile or `@SpringBootTest(properties=...)`, not in a registrar.
- Spring Data derived queries on `Communication` must use `Document_Id` (e.g. `findByDocument_IdAndType`) because `Communication.getDocumentId()` exists.
- The root `build.gradle` change removing `id 'java'` from the root `plugins {}` block was already in the working tree before Phase 0 (owner's change) and was kept.
- `gradle.properties` is untracked (owner's file); left untouched.

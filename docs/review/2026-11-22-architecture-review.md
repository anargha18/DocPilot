# Architecture Review — 2026-11-22

Snapshot of the codebase at commit `12cee4a` ("Phase 12"). Each finding has a stable ID used by [../PROGRESS.md](../PROGRESS.md).
Status column: ✅ fixed · ⏳ open (planned phase in brackets).

## What is good
- Right reliability concepts: transactional outbox, idempotent consumers, DLQ + replay API, optimistic locking (`@Version`), circuit breaker + time limiter, aggregate-keyed Kafka records.
- Flyway migrations with `ddl-auto: validate`, `open-in-view: false`, CHECK constraints, FK cascades, JSONB, HNSW vector index.
- Testcontainers integration tests including a crash-recovery chaos test; 117 tests passing.
- Structured JSON logging, Prometheus, Grafana provisioning, Jaeger; multi-stage non-root Docker images; Compose health checks.
- Spring AI structured output for analysis (`.entity(DocumentAnalysisResult.class)`), virtual-thread executor for delivery, OpenAPI docs.

## Critical correctness

| ID | Finding | Where | Status |
|---|---|---|---|
| F-01 | `@Transactional` bypassed by self-invocation: `generateContent → this.doGenerateContent`, `REQUIRES_NEW markGenerationFailed`, `protected @Transactional handleSuccess/handleFailure`. Each `save()` commits separately → partial state on crash. | `ContentGenerationService`, `EmailService`, `SocialMediaService` | ✅ Phase 2 (explicit `TransactionTemplate`; `DeliveryStateService`) |
| F-02 | Delivery services write an outbox row **and** send directly to Kafka → every `communication.sent/failed` event is published twice. | `EmailService/SocialMediaService.emitOutboxAndKafka` | ✅ Phase 2 (outbox only; `OutboxWriter` requires a transaction) |
| F-03 | Filename containing "fail"/"dlq" forced a DLQ in production; other test hooks in prod code (static `FORCE_FAILURE`, magic prompt strings, `X-Force-Failure`, always-on `DummyDlqConsumer`). | API + worker | ✅ Phase 0 |
| F-04 | MinIO unavailable at startup → silent in-memory storage fallback in the API heap; worker cannot read it; lost on restart. Availability never re-checked. | `MinioStorageService` | ✅ Phase 2 (`S3StorageService`, no fallback, health indicator; ADR-0006) |
| F-05 | LLM generation runs synchronously inside the HTTP request (with retries), contradicting the async architecture. | `POST /documents/{id}/communications` | ✅ Phase 4 (202 + `communication.requested`; worker generates; SSE progress; ADR-0008) |
| F-06 | One DB transaction wraps MinIO download, Tika, embedding API and LLM call (connection-pool exhaustion). Re-processing appends duplicate vector chunks; old chunks never removed. | `DocumentAnalysisService.analyzeAndPersist` | ✅ Phase 2 (external calls outside transactions; chunks replaced per document) |
| F-07 | Idempotency is check-then-act across separate transactions → duplicate side effects (e.g. duplicate email) on crash or concurrency. | `IdempotentConsumerService` + consumers | ✅ Phase 2 (claim inside the business transaction; delivery state machine) |
| F-08 | Outbox relay: no `FOR UPDATE SKIP LOCKED` (multi-replica duplicates), synchronous `send().get()` per row inside a DB transaction, published rows never purged. Worker relay config is dead (no `@EnableScheduling` in worker). | `OutboxRelay` | ✅ Phase 2 (SKIP LOCKED, async batch, retention cleanup, runs in API and worker) |
| F-09 | Retry amplification: `RetryHelper` (3) inside circuit breaker inside Kafka `DefaultErrorHandler` (3) → up to 9 SMTP attempts; 3 s time limiter fires mid-backoff. | worker delivery | ✅ Phase 2 (single retry layer; `Future`-based time limiter; Spring Framework 7 retry) |
| F-10 | Status bugs: generating on a non-`ANALYZED` document marks it `FAILED` permanently; one AI failure kills the document; after approval the other channel cannot be generated; `DocumentStatus.SENT` never set. | `ContentGenerationService`, `CommunicationReviewService` | ✅ Phase 2 (no status damage on invalid/failed generation; other channel allowed) + Phase 3 (separate document/communication lifecycles, ADR-0007) |
| F-11 | Security: no ownership checks (any user reads/approves any document); in-memory users with "password"; JWT secret committed (yml + `k8s/02-secret.yaml`); CORS `*` with credentials; 500 responses leak exception messages; no upload size/MIME validation; client filename used unsanitized in storage key; rate limiter never wired. | API | ✅ Phase 5 (`users` + JWT access / rotating refresh tokens, owner-scoped queries with 404, Redis rate limits, Tika upload sniffing + 10 MB limit, explicit CORS, generic 500s, actuator on a management port, no secret defaults, `.env` + kustomize `secretGenerator`; ADR-0009) |
| F-12 | Two IDs per event (`X-Event-Id` header = outbox id, payload `eventId` = another UUID); `DocumentUploadedEvent.eventId` never set; no schema versioning. | events | ✅ Phase 2 (event id = outbox id; `X-Schema-Version` header) |

## Architecture & code design

| ID | Finding | Status |
|---|---|---|
| F-13 | `docpilot-common` is a catch-all (domain, business services, AI, Kafka, outbox, storage): API ships OpenAI/pgvector, worker ships Spring MVC. | ✅ Phase 4 (`libs/domain|observability|persistence|messaging|ai|storage`, `apps/api|worker`; API has no AI dependency; ArchUnit rules) |
| F-14 | Shared database with Flyway run by both apps; no single schema owner. | ✅ Phase 4 (only the API runs Flyway; worker validates and starts after the API) |
| F-15 | Anemic domain model; state transitions are scattered `if` chains. | ✅ Phase 3 (entities own their state machines; no public setters; ADR-0007) |
| F-16 | Copy-paste: Email/Social services ~90% identical; three consumers repeat header parsing/idempotency. | ✅ Phase 4 (`InboundEvent` for all consumers; `DeliveryService` + `DeliveryChannel`) |
| F-17 | Hand-written tracing (`DocPilotTracer`, 276 lines) with duplicated `if (tracer != null)` code paths in every service; Micrometer Observation already provides this. | ✅ Phase 4 (Micrometer Observation; trace continued across the outbox; `DocPilotTracer` and `documents.trace_parent` removed) |
| F-18 | Inline fully qualified class names; controller uses repository directly; not-found → 400 (`IllegalArgumentException`); duplicate routes `/api` + `/api/v1` + aliases; no pagination. | ✅ Phase 3 (404, no repositories in controllers) + Phase 4 (`/api/v1` only, pagination, no inline FQCNs) |
| F-19 | AI: whole document sent to LLM (context overflow); no prompt-injection delimiters; email subject parsed from free text; RAG only over the same, already-summarized document; prompts unversioned; no evals or token/cost tracking; social truncation can split emoji. | ✅ Phase 7 ([ADR-0011](../adr/0011-ai-pipeline-structured-grounded-measured.md)): map-reduce analysis with a size limit; delimited, escaped untrusted text; native structured output (no subject parsing); per-fact retrieval or whole document, citations with verified quotes; versioned prompt files with fingerprints; eval harness (`:libs:ai:evals`); `ai_invocations` with tokens/latency/cost; grapheme-safe truncation. Also: OpenAI client retries switched off (`max-retries: 0`, F-09). |
| F-20 | No SMTP server in Compose → email delivery always fails in Docker. X client is a stub that fabricates IDs. | ✅ Phase 7: Mailpit in Compose (emails verified by the smoke test); X: labelled simulator by default (`simulated-` ids, `delivery_simulated`, API flag, UI label) and a real X API v2 client with OAuth 1.0a (`DOCPILOT_X_MODE=api`). |
| F-21 | Config: unpinned images (`latest`); k8s single replica, no HPA/Ingress, plain-text secrets in git. | ✅ Phase 1 (infra images pinned) + Phase 5 (no secrets in git) + Phase 8 (Kustomize base/components/overlays; immutable app image tags, validated in CI; HPAs for api/web and KEDA on Kafka lag for the worker roles; Gateway API route; PDBs and External Secrets in the production overlay; ADR-0012) |
| F-22 | No CI, no LICENSE file (README shows a badge), no static analysis or architecture tests. | ✅ Phase 4 (ArchUnit) + Phase 8 (GitHub Actions CI: build + all tests, web checks, manifest/workflow/script linting, Compose e2e, GHCR publish; CodeQL; Dependabot; Apache-2.0 `LICENSE`; ADR-0012) |
| F-23 | Spring Boot 3.3 is out of OSS support; Java 21 → 25 LTS available. | ✅ Phase 1 (Java 25, Boot 4.2.0, Spring AI 2.1.0) |
| F-24 | README/PROJECT.md describe features that do not exist (HPA, real X API, horizontal scaling). | ✅ Phase 9: README audited against the code (endpoints, ports, services, tests, AI and storage claims, project-status banner naming what is simulated or unverified); requirements spec corrected (retry design, DLQ paths, stack) with a requirement-status table; HPA/KEDA and the real X client now exist (Phases 7–8), their verification limits are stated in [../status.md](../status.md) |
| F-25 | Duplicates / dead code: worker `ai/Mock*` subclasses, `Document.getFileName/setFileName`, three Dockerfiles, duplicate Grafana dashboard folder, misnested worker docker-profile config. | ✅ Phase 0 |
| F-26 | API and worker tests run on H2 while production is Postgres (dialect/feature drift, e.g. JSONB, pgvector, `SKIP LOCKED`). | ✅ Phase 3 (H2 removed; `PostgresTestDatabase`: fresh Postgres database per Spring context, Flyway + validate) |
| F-27 | (Found 2026-11-29) `SecurityAuthenticationIntegrationTest`, `DocumentAnalysisLivePipelineIntegrationTest`, `PgVectorAnalysisIntegrationTest` silently need the local Compose stack (Postgres :5432, Redis :6379, Kafka, MinIO); they fail when it is not running. | ✅ Phase 1 (Testcontainers) |
| F-28 | (Found 2026-11-29) MinIO no longer publishes `minio/minio` / `minio/mc` images; Compose, k8s and one Testcontainers test only work with a locally cached image. | ✅ Phase 2 (AWS SDK v2 S3 client + RustFS; ADR-0006) |

## Database findings (Phase 3)

| Table | Problem | Proposed change | Status |
|---|---|---|---|
| *(missing)* `users` | Users only in memory; documents have no owner | `users(id, email, password_hash, role, …)` + `owner_id` FKs | ✅ V10 (`users`, `refresh_tokens`, `documents.owner_id` FK, legacy owner for old rows) |
| `documents` | Status mixes document and communication lifecycles; `upload_timestamp` duplicates `created_at`; `trace_parent` stored on an entity | Document-only lifecycle (`UPLOADED→PROCESSING→READY/FAILED`), `checksum_sha256`, `deleted_at` | ✅ V8 (lifecycle, `checksum_sha256`, `failure_reason`, `upload_timestamp` dropped); `deleted_at` deferred (no delete feature); `trace_parent` → Phase 4 |
| `document_analyses` | Key facts only inside raw JSON; no model provenance | `key_facts JSONB`, `model`, `prompt_version`, `tokens_in/out`, `latency_ms` | ✅ V8 `key_facts`; V11 provenance (`model`, `prompt_version`, `strategy`, `section_count`, tokens, `latency_ms`, `cost_usd`) |
| `vector_store` | `metadata JSON` (not JSONB), no FK → orphans on delete, duplicates on reprocess | Own `document_chunks(document_id FK CASCADE, chunk_index, content, embedding, …)` with `UNIQUE(document_id, chunk_index)` | ✅ V8 `document_chunks` (generated `document_id`/`chunk_index`, FK cascade, unique) |
| `communications` | Subject parsed from text; no recipients/sent_at/external_id/failure reason; `edited` + `edit_count` + status `EDITED` redundant | Structured `subject`/`body`, `recipients`, `approved_by/at`, `sent_at`, `external_id`, `failure_reason`; lifecycle `REQUESTED→GENERATING→DRAFT→APPROVED→SENDING→SENT/FAILED`; `communication_revisions` | ✅ V8 (subject/body, delivery facts, revisions) + V9 (REQUESTED/GENERATING) + V10 (`approved_by` FK) |
| `activity_logs` | No actor; free-text details; unconstrained action type | `audit_events(actor_id, entity_type, entity_id, action, payload JSONB, occurred_at)`, append-only | ✅ V8 `audit_events` + V10 `actor_id` (user id; `actor` = email at the time; no FK so the trail outlives accounts) |
| `outbox_events` | Boolean flag only; no retry info; never cleaned | `published_at`, `attempts`, `last_error`, partial index `WHERE published_at IS NULL`, cleanup job | ✅ V7 + V8 (`published` flag dropped) |
| `processed_events` | Surrogate id + redundant index | Composite PK `(consumer_name, event_id)`, TTL cleanup | ✅ V8 (composite PK, 30-day purge) |
| *(new)* `ai_invocations` | No AI cost/latency visibility | Per-call model, tokens, latency, cost | ✅ V11 (`ai_invocations`, admin endpoint `/api/v1/admin/ai-usage`) |

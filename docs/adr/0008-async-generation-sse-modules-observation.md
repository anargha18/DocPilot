# ADR-0008: Asynchronous generation with SSE, library modules, Micrometer Observation

- **Status:** Accepted (2026-12-05, Phase 4)
- **Deciders:** project owner (phase approval), implemented in Phase 4
- **Builds on:** [ADR-0001](0001-modular-monolith-plus-worker.md), [ADR-0007](0007-separate-lifecycles-rich-domain-model.md)

## Context
- Communication drafts were generated inside the HTTP request, with in-process retries around the LLM call (F-05). A slow provider tied up request threads and the client could only wait.
- `docpilot-common` held everything: the API shipped OpenAI and pgvector code, the worker shipped the API's services (F-13). Both apps ran Flyway (F-14).
- Tracing was a 276-line hand-written OpenTelemetry wrapper with `if (tracer != null)` branches in every service, and the trace context was stored on the `documents` row to bridge Kafka (F-17).
- Consumers and the two delivery services repeated the same code (F-16); routes existed under both `/api` and `/api/v1` with aliases, lists were unpaginated (F-18).

## Decision

### Asynchronous generation (F-05)
- `POST /api/v1/documents/{id}/communications` creates a `REQUESTED` communication and a `communication.requested` outbox event in one transaction and returns **202**. The worker's `CommunicationGenerationConsumer` generates the text: `REQUESTED → GENERATING` (short TX), RAG + LLM (no TX), then `DRAFT` + revision 1 + `communication.generated` (one TX with the idempotency claim).
- Failures record `GENERATION_FAILED` and `communication.generation-failed` per attempt and are rethrown: the Kafka error handler retries and dead-letters. No in-process retry (`RetryHelper` deleted, F-09). After the DLQ, `POST /api/v1/communications/{id}/retry` requests generation again.
- Schema V9: `body` nullable only while awaiting text (CHECK), `tone`, `target_platform`, `generation_attempts`.

### Server-Sent Events
- `GET /api/v1/documents/{id}/events` returns an `SseEmitter`: a `snapshot` event (document + communications), then one event per status change (named after the topic), heartbeat comments every 15 s.
- Each API instance consumes the status topics with its **own consumer group** (random suffix, latest offset) and forwards events to the subscribers it holds in memory. Any instance can serve any client; no sticky sessions, no shared registry. Missed events cost the client a refresh; the snapshot makes reconnecting safe.
- Only ids, type, status and reason are streamed; generated text stays behind the REST API.
- Chosen over WebSockets (one-way updates only, plain HTTP, works with the existing JWT filter) and over polling (latency and load).

### Event names
The ADR-0001 target names: `communication.requested/generated/generation-failed/approved/delivered/failed`, `document.analysis-failed`. Renames are a one-time migration (V9 rewrites unpublished outbox rows); old DLQ topics must be drained first.

### Modules (F-13) and schema owner (F-14)
- `libs/domain`, `libs/observability`, `libs/persistence` (repositories, audit trail, migrations), `libs/messaging` (events, outbox, idempotency, Kafka config, DLQ tools), `libs/ai`, `libs/storage`; `apps/api`, `apps/worker`. Dependencies point one way: `domain ← persistence ← messaging`; `observability`, `ai`, `storage` are leaves. The API does not depend on `libs/ai`.
- `libs/observability` was not in the ADR-0001 list: correlation, metrics and trace context are used by every other library and fit none of them.
- DLQ inspect/replay lives in `libs/messaging` (Kafka infrastructure used by the API's admin endpoint and by worker tests), not in the API.
- ArchUnit tests enforce what Gradle cannot (framework-free domain, no public entity setters, outbox-only Kafka writes, no repositories in controllers/consumers, no AI in the API).
- Only the API runs Flyway; the worker has `spring.flyway.enabled=false`, validates with Hibernate, and starts after the API is healthy.

### Observability (F-17)
- `DocPilotTracer` deleted. HTTP, Kafka (`spring.kafka.template/listener.observation-enabled`) and Spring AI are instrumented by their frameworks; DocPilot adds `PipelineObservations` for stages and provider calls, keeping the dashboard's metric names (`docpilot.stage.duration`, `docpilot.external.call.duration`; failures tagged `error`).
- Trace across the outbox: `OutboxWriter` stores the current span's `traceparent` with the row; `OutboxRelay` publishes inside a span whose parent is that context, so Spring Kafka's producer observation injects it and the consumer span joins the same trace. `documents.trace_parent` dropped (V9).
- The delivery executor is wrapped with Micrometer context propagation so provider-call spans stay children of the consumer span.
- `@Scheduled` runs are not observed (an `ObservationPredicate`): the per-second relay poll would otherwise create two empty root traces per second.
- Fix found on the way: `OTEL_EXPORTER_OTLP_ENDPOINT` is the collector **base URL** (the exporter appends `/v1/traces`); Compose and k8s had the full path, so no span reached Jaeger since the Boot 4 upgrade.

### Smaller items
- `InboundEvent` resolves event id, correlation id and payload once for every consumer; `DeliveryService` + `DeliveryChannel` (email, social) replace two near-identical services (F-16).
- Routes only under `/api/v1`; `GET /api/v1/documents` is paginated (F-18). Error responses always set `Content-Type: application/json` (they must render for SSE clients too).

## Consequences
- The API no longer ships an LLM client or vector store; HTTP latency no longer depends on the AI provider.
- Clients must handle 202 + asynchronous completion (SSE or polling). Phase 6's frontend will use the event stream; browsers' `EventSource` cannot send an `Authorization` header, so the frontend uses a fetch-based SSE client (or Phase 5 adds a short-lived stream token).
- Upgrading requires draining the renamed topics' DLQs; there are no released clients, so the API path changes need no compatibility layer.
- Interview talking points: 202 + outbox + SSE fan-out per instance; one trace from HTTP through an outbox and Kafka to an external provider; module boundaries enforced by the build and by tests.

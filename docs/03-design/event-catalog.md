# Event Catalog

_Describes the code as of Phase 8 (2026-12-06): the target flow of [ADR-0001](../adr/0001-modular-monolith-plus-worker.md), see [ADR-0008](../adr/0008-async-generation-sse-modules-observation.md). Delivery guarantees are explained in [06-reliability](../06-reliability/README.md), scaling in [ADR-0012](../adr/0012-delivery-ci-kustomize-gateway-keda.md)._

All events are JSON written with `OutboxWriter` inside the business transaction and published by `OutboxRelay` (runs in the API and the worker; rows are claimed with `SKIP LOCKED`). The topic equals `outbox_events.event_type`; the record key is the aggregate id (document or communication), so events of one aggregate stay ordered on one partition. Every main topic has a `<topic>.dlq` twin. The applications create all topics at startup (`KafkaTopicConfig`) with `DOCPILOT_KAFKA_TOPIC_PARTITIONS` partitions (default 3) and `DOCPILOT_KAFKA_TOPIC_REPLICATION_FACTOR` replicas (default 1). Contracts live in `libs/messaging` (`com.docpilot.messaging.event`).

## Topics

| Topic | Producer | Key | Consumers |
|---|---|---|---|
| `document.uploaded` | API `DocumentService` | document id | worker `DocumentAnalysisConsumer` (group `docpilot-worker-group`) |
| `document.analyzed` | worker `DocumentAnalysisService` | document id | API SSE listener |
| `document.analysis-failed` | worker `DocumentAnalysisService.markFailed` (one per failed attempt) | document id | API SSE listener |
| `communication.requested` | API `CommunicationRequestService` (request and user retry) | communication id | worker `CommunicationGenerationConsumer` (group `docpilot-generation-group`), API SSE listener |
| `communication.generated` | worker `ContentGenerationService` | communication id | API SSE listener |
| `communication.generation-failed` | worker `ContentGenerationService` (one per failed attempt) | communication id | API SSE listener |
| `communication.approved` | API `CommunicationReviewService` | communication id | worker `EmailDeliveryConsumer` (group `docpilot-email-delivery-group`), `SocialMediaDeliveryConsumer` (group `docpilot-social-delivery-group`), API SSE listener |
| `communication.delivered` | worker `DeliveryStateService.markSent` | communication id | API SSE listener |
| `communication.failed` | worker `DeliveryStateService.markFailed` (one per failed attempt) | communication id | API SSE listener |

Both delivery groups receive every `communication.approved`; each ignores the other channel's type, so a failing provider never blocks the other channel. The partition count is the most consumers a group can use: in Kubernetes KEDA scales each worker role on its group's lag, up to that many pods. The API SSE listener uses a random group id per instance (`docpilot-api-sse-<uuid>`, latest offset), so every API instance sees every status event; it forwards only ids, type, status and reason (no generated text).

Renamed in Phase 4: `content.generated` → `communication.generated`, `content.approved` → `communication.approved`, `communication.sent` → `communication.delivered`. Migration V9 moves unpublished outbox rows to the new names. Drain or replay the old DLQ topics (`content.approved.dlq`, …) before upgrading: a replay targets the original topic name, which nothing consumes any more.

## Headers

| Header | Value |
|---|---|
| `X-Event-Id` | `outbox_events.id` = payload `eventId`: the idempotency key |
| `X-Aggregate-Id`, `X-Aggregate-Type`, `X-Event-Type` | from the outbox row |
| `X-Correlation-Id` | business correlation id (when present) |
| `X-Schema-Version` | payload schema version, currently `1` (Phase 4 changes are additive or new topics) |
| `traceparent` | W3C trace context, injected by Spring Kafka's producer observation inside the relay's span that continues the trace stored with the row |

Consumers resolve the envelope with `InboundEvent.parse` (header, then payload, then record coordinates).

## Payloads

Every payload implements `DomainEvent` (`eventId`, `documentId`, `correlationId`).

| Event class | Fields |
|---|---|
| `DocumentUploadedEvent` | `eventId`, `documentId`, `filename`, `storageKey`, `contentType`, `fileSize`, `uploadTimestamp`, `correlationId` |
| `DocumentAnalyzedEvent` | `eventId`, `documentId`, `correlationId`, `summary`, `category`, `extractedContext`, `keyFacts[]`, `analyzedAt` |
| `DocumentAnalysisFailedEvent` | `eventId`, `documentId`, `correlationId`, `reason`, `failedAt` |
| `CommunicationRequestedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `tone`, `targetPlatform`, `status`, `requestedAt` |
| `CommunicationGeneratedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `subject`, `generatedContent` (= body), `status`, `generatedAt` |
| `CommunicationGenerationFailedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `status`, `reason`, `attempt`, `failedAt` |
| `CommunicationApprovedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `subject`, `approvedContent` (= body), `status`, `approvedAt` |
| `CommunicationDeliveredEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `status`, `destination`, `externalId`, `sentAt` |
| `CommunicationFailedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `status`, `reason`, `failedAt` |

Consumers read the current state from the database (claims, status checks); payload text is informational.

## Retry and DLQ behaviour
- Consumer errors are retried by Spring Kafka `DefaultErrorHandler` with exponential backoff (`docpilot.kafka.retry.*`, default 3 attempts), then published to `<topic>.dlq` by `DeadLetterPublishingRecoverer`. There is no in-process retry anywhere (F-09); the OpenAI client's own retries are off too.
- Failures that a retry cannot fix skip the retries and go to the DLQ at once: `DocumentTooLargeException` (document above the analysis size limit; worker `KafkaRetryClassification`).
- Admin replay (`POST /api/v1/admin/dlq/replay`) re-publishes DLQ records to the original topic and deletes their `processed_events` rows so consumers process them again.

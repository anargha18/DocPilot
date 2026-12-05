# Event Catalog (as-is)

_Describes the code as of Phase 3 (2026-12-05). The target event flow is planned for Phase 4 (see [ADR-0001](../adr/0001-modular-monolith-plus-worker.md)). Delivery guarantees are explained in [06-reliability](../06-reliability/README.md)._

All events are JSON strings written with `OutboxWriter` inside the business transaction and published by `OutboxRelay` (runs in the API and the worker; rows are claimed with `SKIP LOCKED`). The topic name equals `outbox_events.event_type`; the record key is `outbox_events.aggregate_id`, so all events for one document/communication land on the same partition (ordering per aggregate).
Each main topic has a `<topic>.dlq` twin created at startup (3 partitions, replication factor 1 by default).

## Topics

| Topic | Producer | Key | Consumers | Notes |
|---|---|---|---|---|
| `document.uploaded` | API `DocumentService.uploadDocument` | document id | worker `DocumentAnalysisConsumer` (group `docpilot-worker-group`) | Starts analysis |
| `document.analyzed` | worker `DocumentAnalysisService` | document id | — none — | Published but unused |
| `content.generated` | API `ContentGenerationService` | communication id | — none — | Published but unused |
| `content.approved` | API `CommunicationReviewService.approveCommunication` | communication id | worker `EmailDeliveryConsumer` (group `docpilot-email-delivery-group`), `SocialMediaDeliveryConsumer` (group `docpilot-social-delivery-group`) | Both groups receive every message; each ignores the other channel's type |
| `communication.sent` | worker `DeliveryStateService.markSent` | communication id | — none — | |
| `communication.failed` | worker `DeliveryStateService.markFailed` | communication id | — none — | One per failed attempt |

## Headers (set by `OutboxRelay`)

| Header | Value |
|---|---|
| `X-Event-Id` | `outbox_events.id` = payload `eventId` — used as the idempotency key by consumers |
| `X-Aggregate-Id`, `X-Aggregate-Type`, `X-Event-Type` | from the outbox row |
| `X-Correlation-Id` | request correlation id (when present) |
| `traceparent` | W3C trace context (when present) |
| `X-Schema-Version` | Payload schema version, currently `1` |


## Payloads

| Event class | Fields |
|---|---|
| `DocumentUploadedEvent` | `eventId`, `documentId`, `filename`, `storageKey`, `contentType`, `fileSize`, `uploadTimestamp` (= document `created_at`), `correlationId` |
| `DocumentAnalyzedEvent` | `eventId`, `documentId`, `correlationId`, `summary`, `category`, `extractedContext`, `keyFacts[]`, `analyzedAt` |
| `ContentGeneratedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `subject` (email only, Phase 3), `generatedContent` (= body), `status`, `generatedAt` |
| `ContentApprovedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `subject` (email only, Phase 3), `approvedContent` (= body), `status`, `approvedAt` |
| `CommunicationSentEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `status`, `destination`, `externalId`, `sentAt` |
| `CommunicationFailedEvent` | `eventId`, `documentId`, `communicationId`, `correlationId`, `type`, `status`, `reason`, `failedAt` |

Phase 3 changes are additive (new `subject` field), so `X-Schema-Version` stays `1`. Consumers read the communication from the database when delivering; the payload text is informational.

## Retry and DLQ behaviour
- Consumer errors are retried by Spring Kafka `DefaultErrorHandler` with exponential backoff (`docpilot.kafka.retry.*`, default 3 attempts), then published to `<topic>.dlq` by `DeadLetterPublishingRecoverer`.
- Admin replay (`POST /api/admin/dlq/replay`) re-publishes DLQ records to the original topic and deletes their `processed_events` rows so consumers process them again.

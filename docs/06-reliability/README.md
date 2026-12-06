# Reliability Design

_Describes the code as of Phase 8 (2026-12-06). Finding IDs refer to the [architecture review](../review/2026-11-22-architecture-review.md)._

DocPilot gives **at-least-once delivery of events** and **effectively-once business effects** by combining four mechanisms: the transactional outbox, idempotent consumers, a delivery state machine for external side effects, and a single retry layer with dead-letter queues.

## 1. Transactional outbox

```mermaid
sequenceDiagram
    participant S as Service (API or worker)
    participant DB as PostgreSQL
    participant R as OutboxRelay (every process)
    participant K as Kafka
    S->>DB: one transaction: business rows + outbox_events row (OutboxWriter, MANDATORY tx)
    loop every 1 s
        R->>DB: begin, SELECT ... WHERE published_at IS NULL ORDER BY created_at LIMIT 50 FOR NO KEY UPDATE SKIP LOCKED
        R->>K: send all rows asynchronously (key = aggregate id)
        K-->>R: acks (wait once, 10 s budget)
        R->>DB: set published_at (or attempts++, last_error), commit
    end
```

| Rule | Why |
|---|---|
| Events are written only through `OutboxWriter`, which requires an existing transaction (`Propagation.MANDATORY`). | An event can never be committed without its business change, or the reverse (no dual write, F-02). |
| The outbox row id **is** the event id: payload `eventId` = row id = `X-Event-Id` header. | One identity per event for idempotency and tracing (F-12). |
| Rows are claimed with `FOR NO KEY UPDATE SKIP LOCKED`. | Any number of relays (API and worker replicas) can run concurrently without publishing a row twice (F-08). Verified by `OutboxRelaySkipLockedIntegrationTest`. |
| A batch is sent asynchronously and awaited once. | No per-row blocking send inside the transaction. |
| If an event of an aggregate fails, later events of the same aggregate in the batch stay unpublished. | Preserves per-aggregate ordering; the re-send of an already-sent event is harmless because consumers are idempotent. |
| Published rows are deleted after `docpilot.outbox.retention` (default 7 days). | The table does not grow forever. A partial index covers only unpublished rows. |
| Every record carries `X-Schema-Version: 1`. | Consumers can evolve payloads safely. |
| Producer `max.block.ms` = 5 s; after the first synchronous send failure the rest of the batch is deferred. | During a Kafka outage the relay releases its row locks quickly instead of blocking up to 60 s per row. |

## 2. Idempotent consumers

`IdempotentConsumerService.claim(eventId, consumer)` inserts into `processed_events` **inside the consumer's business transaction** with `INSERT ... ON CONFLICT DO NOTHING` (primary key `(consumer_name, event_id)`, Phase 3). If nothing was inserted the event is a duplicate: `claim` throws `DuplicateEventException` and the whole transaction rolls back (`tryClaim` returns `false` instead). A concurrent duplicate waits for the first transaction and then inserts nothing, so it never hits a constraint violation. If the business work fails, the claim rolls back with it, so a retry starts clean (F-07).

`isAlreadyProcessed` is only an early exit to avoid repeating expensive work (LLM calls); correctness never depends on it.

**Document analysis** is split so slow calls never hold a database connection (F-06):

| Step | Transaction |
|---|---|
| 1. Move document to `PROCESSING`; skip if it is already `READY` (a late duplicate must not pull it back) | short transaction |
| 2. Download, extract text, **replace** vector chunks (delete then insert, idempotent per document), call the LLM | none |
| 3. Claim event, save analysis, mark `READY`, audit event, `document.analyzed` outbox event | one transaction |

A duplicate delivery that reaches step 3 after another one committed fails the claim and changes nothing. Chunks are additionally protected by the database: `document_chunks` has `UNIQUE (document_id, chunk_index)` and a foreign key to `documents` (Phase 3).

Processed-event markers are purged after `docpilot.idempotency.retention` (default 30 days, longer than Kafka's default 7-day retention).

## 3. Delivery state machine (external side effects)

Sending an email or a post cannot be rolled back, so delivery uses a status guard with optimistic locking instead of a database transaction around the network call (F-01, F-07):

```mermaid
stateDiagram-v2
    APPROVED --> SENDING: claimForSending (tx, @Version)
    FAILED --> SENDING: Kafka retry
    SENDING --> SENT: markSent (tx + outbox communication.delivered)
    SENDING --> FAILED: markFailed (tx + outbox communication.failed)
```

| Situation | Result |
|---|---|
| Duplicate `communication.approved` after success | Status is `SENT` → skipped, nothing sent. |
| Two consumers claim at the same time | One gets an optimistic-lock conflict → skipped. |
| Provider error | `FAILED`, consumer throws → Kafka retries, which may move `FAILED → SENDING` again. |
| Worker crashes between the send and `markSent` | Status stays `SENDING`; redelivery skips it with a warning. Deliberately **at-most-once** for external effects: an operator decides instead of risking a double send. |

## 4. Retries and dead-letter queues

Exactly **one** layer retries any given call (F-09):

| Call | Retried by | Notes |
|---|---|---|
| Anything inside a Kafka consumer (download, embeddings, LLM analysis and generation, SMTP, X API) | Kafka `DefaultErrorHandler`: exponential backoff, 3 attempts, then `<topic>.dlq` | No in-process retry inside consumers. |
| OpenAI client (Spring AI) | none: `spring.ai.openai.max-retries: 0` | Spring AI's default of 3 client retries would multiply every Kafka attempt (Phase 7). |
| Document over `docpilot.ai.analysis.max-input-tokens` | not retried: `DocumentTooLargeException` is a not-retryable exception of the error handler | Checked before embedding and model calls; the document is `FAILED` with the reason, the record goes to the DLQ after one attempt. |
| SMTP / X API | (same) plus Resilience4j circuit breaker and time limiter per channel | Each attempt is a single call; the time limiter (5 s) cancels it via `Future.cancel(true)`. |
| Object storage | AWS SDK standard retry strategy | |

DLQ messages can be inspected and replayed with the admin API (`/api/v1/admin/dlq/*`); replay deletes the matching `processed_events` rows so the consumer processes them again.

Since Phase 4 the LLM generation runs in the worker as well (F-05), so `RetryHelper` (the only in-process retry) was deleted.

## 5. Failure modes

| Failure | Behaviour |
|---|---|
| LLM down during generation | Each attempt records `GENERATION_FAILED` + `communication.generation-failed`; Kafka retries, then DLQ. The document stays `READY`; the user can `POST /communications/{id}/retry`. |
| Object storage down during upload | HTTP 503, no rows or events written (F-04). |
| Object storage down during analysis | Consumer retries, then DLQ; document `FAILED` with an audit entry. |
| Kafka down | Outbox rows accumulate (`attempts`, `last_error` recorded) and are published when Kafka returns. |
| Email provider down | Circuit breaker opens after repeated failures; the social channel is unaffected (fault isolation). |
| Relay process crashes mid-batch | Its transaction rolls back and the row locks are released; another relay picks the rows up. |
| Worker pod stopped mid-record (KEDA scale-in, rolling update, node drain) | The offset is not committed; after the rebalance another pod gets the record. Analysis and generation redo their work; the idempotency claim and the status guards keep the effect single. A delivery cut off between send and `markSent` stays `SENDING` (see above). |
| Redis down | Rate limiting fails open (requests allowed, `docpilot_ratelimit_errors_total` counts it, Redis retried after 10 s); nothing else depends on Redis. |
| API down | Uploads and reviews stop, the pipeline does not: workers keep consuming, and their own outbox relays publish their events. Status events reach browsers once an API instance is back (the web app reconnects). |
| Database down | Requests fail with 5xx; consumers fail and Kafka retries, then dead-letters (replay afterwards); outbox rows are written only with their business change, so no event is lost or invented. |

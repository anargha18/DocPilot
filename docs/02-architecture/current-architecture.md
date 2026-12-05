# Current Architecture (as-is)

_Describes the code as of Phase 2 (2026-11-29). The target architecture is in [ADR-0001](../adr/0001-modular-monolith-plus-worker.md); known defects reference the [architecture review](../review/2026-11-22-architecture-review.md)._

## Containers

```mermaid
flowchart LR
    client[REST client / Swagger UI] -->|REST + JWT| api[docpilot-api :8080]
    api -->|S3 API upload| s3[(S3-compatible storage: RustFS :9000)]
    api -->|JPA + outbox rows| pg[(PostgreSQL 18 + pgvector :5432)]
    api -->|rate-limit keys, unused| redis[(Redis :6379)]
    api & worker -->|OutboxRelay, SKIP LOCKED| kafka{{Kafka KRaft :9092}}
    kafka -->|document.uploaded / content.approved| worker[docpilot-worker :8081]
    worker --> s3
    worker --> pg
    worker -->|SMTP| smtp[Email provider]
    worker -->|stub| x[X API]
    api & worker -->|LLM + embeddings, mock by default| openai[OpenAI]
    api & worker -->|OTLP traces| jaeger[Jaeger :16686]
    prom[Prometheus :9090] -->|scrape /actuator/prometheus| api & worker
    grafana[Grafana :3000] --> prom
```

## Gradle modules

| Module | Type | Contents |
|---|---|---|
| `docpilot-common` | `java-library` | JPA entities + repositories, Flyway migrations, event classes, Kafka config (topics, error handler, DLQ), `OutboxRelay` (+ retention cleanup), `IdempotentConsumerService`, `RetryHelper` (Spring Framework 7 core retry), Spring AI config + mock models, `DocumentEmbeddingService`, `OutboxWriter`, S3 storage (AWS SDK v2), **business services** `ContentGenerationService`, `CommunicationReviewService`, `CommunicationExecutionService`, `DlqManagementService`, observability (`DocPilotTracer`, metrics, correlation context, Kafka lag monitor) |
| `docpilot-api` | Spring Boot app | REST controllers, JWT security (in-memory users), `DocumentService` (upload), Redis rate limiter (unused), OpenAPI config, correlation-id filter |
| `docpilot-worker` | Spring Boot app | Kafka consumers (analysis, email, social), Tika text extraction, AI analysis, `DeliveryStateService` (SENDING/SENT/FAILED state machine), email (SMTP) and X delivery with Resilience4j circuit breaker + time limiter |

Both apps use `scanBasePackages = "com.docpilot"`, so every bean in `docpilot-common` is created in both processes (including the outbox relay and scheduling). Both run Flyway against the same database (F-14).

## Main flows

### 1. Upload and analysis
```mermaid
sequenceDiagram
    actor U as User
    participant A as docpilot-api
    participant S as Object storage (S3)
    participant D as PostgreSQL
    participant K as Kafka
    participant W as docpilot-worker
    participant L as LLM / embeddings
    U->>A: POST /api/documents (multipart)
    A->>S: PutObject (outside any DB transaction; 503 if storage is down)
    A->>D: TX: insert document(UPLOADED, checksum), audit_event, outbox(document.uploaded)
    A-->>U: 201 DocumentResponse
    loop every 1 s (API and worker)
        A->>D: lock unpublished outbox rows (SKIP LOCKED)
        A->>K: publish document.uploaded (key = documentId)
        A->>D: mark published
    end
    K->>W: document.uploaded
    W->>D: TX: status PROCESSING (skip if already READY)
    W->>S: download (no TX)
    W->>W: Tika extract text
    W->>L: replace chunks in document_chunks (delete + embed)
    W->>L: analyze (structured output)
    W->>D: TX: claim processed_events, document_analyses, status READY, audit_event, outbox(document.analyzed)
```

### 2. Generate, edit, approve, deliver
```mermaid
sequenceDiagram
    actor U as User
    participant A as docpilot-api
    participant L as LLM
    participant D as PostgreSQL
    participant K as Kafka
    participant W as docpilot-worker
    U->>A: POST /api/documents/{id}/communications {type}
    A->>D: similarity search (same document)
    A->>L: generate draft (synchronous with retries, no DB TX; F-05 → Phase 4)
    A->>D: TX: communication(DRAFT) + revision 1, audit_event, outbox(content.generated)
    A-->>U: 201 draft
    U->>A: PATCH /api/communications/{id} (one edit allowed → revision 2)
    U->>A: POST /api/communications/{id}/approve
    A->>D: TX: communication APPROVED, audit_event, outbox(content.approved)
    A->>K: relay publishes content.approved
    K->>W: email group and social group both receive it
    W->>D: TX: claim APPROVED/FAILED → SENDING (optimistic lock)
    W->>W: send via SMTP / X (circuit breaker + timeout, no DB TX)
    W->>D: TX: SENT or FAILED (+ delivery facts), audit_event, outbox(communication.sent/failed)
```

## Lifecycle states (Phase 3, [ADR-0007](../adr/0007-separate-lifecycles-rich-domain-model.md))

- **Document:** `UPLOADED → PROCESSING → READY | FAILED`; `FAILED → PROCESSING` on retry/replay. `READY` is terminal. Communications never change their document.
- **Communication:** `DRAFT → APPROVED → SENDING → SENT | FAILED`, `FAILED → SENDING` on retry, `DRAFT → REJECTED`. The single user edit keeps `DRAFT` and stores revision 2. Rules live in the `Document` / `Communication` entities.

## Cross-cutting
- **Security:** stateless JWT (HS256), roles `USER`, `ADMIN`; `/api/admin/**` requires `ADMIN`.
- **Reliability:** see [06-reliability](../06-reliability/README.md): transactional outbox with SKIP LOCKED relay, in-transaction idempotency claims, delivery state machine, single retry layer + DLQ.
- **Observability:** Logstash JSON logs with `correlationId`/`traceId`, Micrometer + Prometheus, OpenTelemetry → Jaeger, Kafka consumer-lag gauges.
- **AI:** Spring AI `ChatClient`; `MockChatModel` / `MockEmbeddingModel` replace OpenAI when `docpilot.ai.mock=true` (the default).

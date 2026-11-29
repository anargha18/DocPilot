# Current Architecture (as-is)

_Describes the code as of Phase 0 (2026-11-29). The target architecture is in [ADR-0001](../adr/0001-modular-monolith-plus-worker.md); known defects reference the [architecture review](../review/2026-11-22-architecture-review.md)._

## Containers

```mermaid
flowchart LR
    client[REST client / Swagger UI] -->|REST + JWT| api[docpilot-api :8080]
    api -->|upload file| minio[(MinIO :9000)]
    api -->|JPA + outbox rows| pg[(PostgreSQL 18 + pgvector :5432)]
    api -->|rate-limit keys, unused| redis[(Redis :6379)]
    api -->|OutboxRelay polls every 1s| kafka{{Kafka KRaft :9092}}
    kafka -->|document.uploaded / content.approved| worker[docpilot-worker :8081]
    worker --> minio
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
| `docpilot-common` | `java-library` | JPA entities + repositories, Flyway migrations, event classes, Kafka config (topics, error handler, DLQ), `OutboxRelay`, `IdempotentConsumerService`, `RetryHelper`, MinIO storage, Spring AI config + mock models, `DocumentEmbeddingService`, **business services** `ContentGenerationService`, `CommunicationReviewService`, `CommunicationExecutionService`, `DlqManagementService`, observability (`DocPilotTracer`, metrics, correlation context, Kafka lag monitor) |
| `docpilot-api` | Spring Boot app | REST controllers, JWT security (in-memory users), `DocumentService` (upload), Redis rate limiter (unused), OpenAPI config, correlation-id filter, `@EnableScheduling` (runs the outbox relay) |
| `docpilot-worker` | Spring Boot app | Kafka consumers (analysis, email, social), Tika text extraction, AI analysis, email (SMTP) and X delivery with Resilience4j circuit breaker + time limiter |

Both apps use `scanBasePackages = "com.docpilot"`, so every bean in `docpilot-common` is created in both processes. Both run Flyway against the same database.

## Main flows

### 1. Upload and analysis
```mermaid
sequenceDiagram
    actor U as User
    participant A as docpilot-api
    participant S as MinIO
    participant D as PostgreSQL
    participant K as Kafka
    participant W as docpilot-worker
    participant L as LLM / embeddings
    U->>A: POST /api/documents (multipart)
    A->>S: putObject
    A->>D: TX: insert document(UPLOADED), activity_log, outbox(document.uploaded)
    A-->>U: 201 DocumentResponse
    loop every 1 s
        A->>D: select unpublished outbox rows
        A->>K: publish document.uploaded (key = documentId)
        A->>D: mark published
    end
    K->>W: document.uploaded
    W->>D: status ANALYZING
    W->>S: download
    W->>W: Tika extract text
    W->>L: embed chunks → vector_store
    W->>L: analyze (structured output)
    W->>D: TX: document_analyses, status ANALYZED, activity_log, outbox(document.analyzed)
    W->>D: processed_events(eventId, consumer)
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
    A->>L: generate draft (synchronous, F-05)
    A->>D: communication(DRAFT), doc PENDING_APPROVAL, outbox(content.generated)
    A-->>U: 201 draft
    U->>A: PATCH /api/communications/{id} (one edit allowed)
    U->>A: POST /api/communications/{id}/approve
    A->>D: TX: communication APPROVED, doc APPROVED, outbox(content.approved)
    A->>K: relay publishes content.approved
    K->>W: email group and social group both receive it
    W->>W: matching consumer sends via SMTP / X (circuit breaker + timeout)
    W->>D: communication SENT or FAILED, activity_log, outbox(communication.sent/failed)
```

## Lifecycle states (as-is)

- **Document:** `UPLOADED → ANALYZING → ANALYZED → GENERATING → PENDING_APPROVAL → APPROVED`; any step can go to `FAILED`. `SENT` exists but is never set (F-10).
- **Communication:** `DRAFT → EDITED → APPROVED → SENT | FAILED`; `DRAFT/EDITED → REJECTED` (resets document to `ANALYZED`).

## Cross-cutting
- **Security:** stateless JWT (HS256), roles `USER`, `ADMIN`; `/api/admin/**` requires `ADMIN`.
- **Reliability:** transactional outbox, `processed_events` idempotency, Kafka retry + DLQ, `@Version` optimistic locking, Resilience4j on delivery.
- **Observability:** Logstash JSON logs with `correlationId`/`traceId`, Micrometer + Prometheus, OpenTelemetry → Jaeger, Kafka consumer-lag gauges.
- **AI:** Spring AI `ChatClient`; `MockChatModel` / `MockEmbeddingModel` replace OpenAI when `docpilot.ai.mock=true` (the default).

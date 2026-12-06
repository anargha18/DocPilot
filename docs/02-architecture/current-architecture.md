# Current Architecture

_Describes the code as of Phase 8 (2026-12-06). Decisions: [ADR-0001](../adr/0001-modular-monolith-plus-worker.md) (two deployables), [ADR-0007](../adr/0007-separate-lifecycles-rich-domain-model.md) (domain and schema), [ADR-0008](../adr/0008-async-generation-sse-modules-observation.md) (async generation, SSE, modules, observation), [ADR-0009](../adr/0009-security-tokens-ownership-limits.md) (security), [ADR-0010](../adr/0010-web-app-stack-session-contract.md) (web app), [ADR-0011](../adr/0011-ai-pipeline-structured-grounded-measured.md) (AI pipeline), [ADR-0012](../adr/0012-delivery-ci-kustomize-gateway-keda.md) (CI, Kubernetes, autoscaling). Findings referenced as `F-xx` are in the [architecture review](../review/2026-11-22-architecture-review.md)._

## Containers (Docker Compose)

```mermaid
flowchart LR
    browser[Browser] -->|HTML/JS, /api same origin| web[docpilot-web: nginx :4173]
    web -->|proxy /api, SSE unbuffered| api
    client[REST client / Swagger UI] -->|REST + Bearer JWT, SSE; refresh cookie| api[docpilot-api :8080, actuator :8090]
    api -->|S3 API upload| s3[(S3-compatible storage: RustFS :9000)]
    api -->|JPA, outbox rows, Flyway owner| pg[(PostgreSQL 18 + pgvector :5432)]
    api -->|rate-limit counters| redis[(Redis :6379)]
    api & worker -->|OutboxRelay, SKIP LOCKED| kafka{{Kafka KRaft :9092}}
    kafka -->|uploaded / requested / approved| worker[docpilot-worker :8081]
    kafka -->|status events, per-instance group| api
    worker --> s3
    worker -->|JPA, chunks, outbox rows| pg
    worker -->|SMTP| smtp["Mailpit (Compose) / email provider"]
    worker -->|"simulator (default) / OAuth 1.0a"| x[X API v2]
    worker -->|LLM + embeddings, mock by default| openai[OpenAI]
    api & worker -->|OTLP traces| jaeger[Jaeger :16686]
    prom[Prometheus :9090] -->|scrape /actuator/prometheus, API on :8090| api & worker
    grafana[Grafana :3000] --> prom
```

## Deployment (Kubernetes)

```mermaid
flowchart LR
    user[Browser] -->|HTTPS| gw[Gateway: Envoy or any Gateway API implementation]
    gw -->|HTTPRoute: all paths| web[docpilot-web: nginx, HPA]
    web -->|/api, X-Forwarded-*| api[docpilot-api: HPA on CPU]
    api --> pg[(PostgreSQL + pgvector)]
    api --> redis[(Redis)]
    api & wa & wg & wd -->|outbox relay| kafka{{Kafka}}
    kafka -->|document.uploaded| wa[worker-analysis]
    kafka -->|communication.requested| wg[worker-generation]
    kafka -->|communication.approved| wd[worker-delivery]
    keda[KEDA] -.->|consumer-group lag| kafka
    keda -.->|scales 1..partitions| wa & wg & wd
    wa & wg --> llm[OpenAI]
    wd --> smtp[SMTP] & x[X API]
    api & wa & wg & wd --> s3[(S3)]
```

Overlays (`k8s/`, ADR-0012): `dev` runs the backing services inside a kind cluster; `production` points at managed services, takes secrets from an external store and terminates TLS at the Gateway. The workers wait for the API's readiness before starting (the API owns the schema). Details: [10-operations](../10-operations/README.md).

## Gradle modules

```mermaid
flowchart BT
    domain[libs/domain]
    obs[libs/observability]
    persistence[libs/persistence] --> domain & obs
    messaging[libs/messaging] --> persistence
    ai[libs/ai]
    storage[libs/storage] --> obs
    api[apps/api] --> messaging & storage
    worker[apps/worker] --> messaging & storage & ai
```

| Module | Package | Contents |
|---|---|---|
| `libs/domain` | `com.docpilot.domain` | Entities and state machines (`Document`, `Communication`, `CommunicationRevision`, `DocumentAnalysis`, `AuditEvent`), `EmailContent`, domain exceptions. JPA annotations only. Test fixture `DomainFixtures`. |
| `libs/observability` | `com.docpilot.observability` | `CorrelationContext`, `DocPilotMetrics` (retries, DLQ, lag), `PipelineObservations` (stage / external-call observations), `TraceContext` (trace across the outbox), observation filter. Brings actuator, OpenTelemetry, Prometheus, JSON logging. |
| `libs/persistence` | `com.docpilot.persistence` | Repositories, `AuditTrail`, **Flyway migrations** (V1–V11), `UserRepository`, `RefreshTokenRepository`. Test fixtures `PostgresTestDatabase`, `PostgresIntegrationTest`, `NoOpTransactionManager`. |
| `libs/messaging` | `com.docpilot.messaging` | Event contracts + `KafkaTopics` + `InboundEvent`, `OutboxWriter` / `OutboxRelay` / `OutboxEvent`, `IdempotentConsumerService` / `ProcessedEvent`, Kafka config (topics, error handler, DLQ), DLQ inspect/replay, Kafka lag monitor. |
| `libs/ai` | `com.docpilot.ai` | Spring AI configuration, `AiGateway` + `AiInvocationRecorder` port, `PromptCatalog` (versioned prompt files), `DocumentAnalyzer`, `GroundingRetriever`, `CommunicationWriter`, `UntrustedText` / `SocialText`, mock chat/embedding models, `DocumentEmbeddingService` (pgvector `document_chunks`); eval harness in `src/evals`. A leaf library (no domain/persistence); only the worker depends on it. |
| `libs/storage` | `com.docpilot.storage` | `S3StorageService` (AWS SDK v2), properties, health indicator. Test fixture `S3TestContainer`. |
| `web` (npm, not Gradle) | — | React SPA ([09-frontend](../09-frontend/README.md)); API types generated from `web/openapi.json`, which `OpenApiContractTest` keeps equal to the API's document. |
| `apps/api` | `com.docpilot.api` | REST + SSE controllers, security (`security/`: resource-server JWT, refresh tokens, `AuthService`, `AuthenticatedUser`), rate limits (`ratelimit/`), upload validation (`upload/`), owner-scoped use-case services (`DocumentService`, `CommunicationRequestService`, `CommunicationReviewService`, `CommunicationQueryService`), SSE stream (`DocumentEventStream`, `PipelineEventListener`). Runs Flyway. |
| `apps/worker` | `com.docpilot.worker` | Kafka consumers (analysis, generation, email, social), Tika extraction, `DocumentAnalysisService` / `ContentGenerationService` (transactions around the AI calls), `JpaAiInvocationRecorder`, delivery (`DeliveryService` + `DeliveryChannel` per provider returning a `DeliveryReceipt`, `DeliveryStateService`, Resilience4j, `SimulatedXApiClient` / `XApiV2Client`). Flyway disabled. |

Gradle prevents compile-time dependencies against modules that are not declared. ArchUnit tests (`apps/*/…/ArchitectureTest`) add the rules Gradle cannot see: the domain is framework-free, entities have no public setters, libraries never depend on apps, only `libs/messaging` touches `KafkaTemplate` (events go through the outbox), controllers and consumers never use repositories, and the API has no AI code.

The worker runs all consumers in one process (Compose) or one role per Deployment (Kubernetes) with `DOCPILOT_ANALYSIS_CONSUMER_ENABLED`, `DOCPILOT_GENERATION_CONSUMER_ENABLED`, `DOCPILOT_EMAIL_CONSUMER_ENABLED`, `DOCPILOT_SOCIAL_CONSUMER_ENABLED`.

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
    U->>A: POST /api/v1/documents (multipart)
    A->>S: PutObject (outside any DB transaction, 503 if storage is down)
    A->>D: TX: document(UPLOADED, checksum), audit_event, outbox(document.uploaded + traceparent)
    A-->>U: 201 DocumentResponse
    loop every 1 s (API and worker)
        A->>D: lock pending outbox rows (SKIP LOCKED)
        A->>K: publish in a span continuing the stored trace
    end
    K->>W: document.uploaded
    W->>D: TX: status PROCESSING (skip if already READY)
    W->>S: download (no TX)
    W->>L: replace chunks in document_chunks, analyze (structured output)
    W->>D: TX: claim, analysis, READY, audit_event, outbox(document.analyzed)
```
On failure the document becomes `FAILED` and `document.analysis-failed` is emitted; Kafka retries, then dead-letters.

### 2. Request, generate, edit, approve, deliver
```mermaid
sequenceDiagram
    actor U as User
    participant A as docpilot-api
    participant D as PostgreSQL
    participant K as Kafka
    participant W as docpilot-worker
    participant L as LLM
    U->>A: GET /api/v1/documents/{id}/events (SSE, keeps open)
    U->>A: POST /api/v1/documents/{id}/communications {type}
    A->>D: TX: communication(REQUESTED), audit_event, outbox(communication.requested)
    A-->>U: 202 REQUESTED
    K->>W: communication.requested
    W->>D: TX: GENERATING
    W->>L: RAG search + generate (no TX)
    W->>D: TX: claim, DRAFT + revision 1, audit_event, outbox(communication.generated)
    K->>A: communication.generated (SSE listener)
    A-->>U: SSE event communication.generated
    U->>A: PATCH /api/v1/communications/{id} (one edit → revision 2)
    U->>A: POST /api/v1/communications/{id}/approve
    A->>D: TX: APPROVED, audit_event, outbox(communication.approved)
    K->>W: email group and social group both receive it
    W->>D: TX: claim APPROVED/FAILED → SENDING (optimistic lock)
    W->>W: send via SMTP / X (circuit breaker + timeout, no DB TX)
    W->>D: TX: SENT or FAILED, audit_event, outbox(communication.delivered / failed)
    A-->>U: SSE event communication.delivered
```
A generation failure records `GENERATION_FAILED` and `communication.generation-failed` per attempt; Kafka retries, then dead-letters. The user can then call `POST /api/v1/communications/{id}/retry`.

## Lifecycle states ([ADR-0007](../adr/0007-separate-lifecycles-rich-domain-model.md))

- **Document:** `UPLOADED → PROCESSING → READY | FAILED`; `FAILED → PROCESSING` on retry/replay. `READY` is terminal. Communications never change their document.
- **Communication:** `REQUESTED → GENERATING → DRAFT → APPROVED → SENDING → SENT | FAILED`; `GENERATING ↔ GENERATION_FAILED` (Kafka retries), `GENERATION_FAILED → REQUESTED` (user retry), `FAILED → SENDING` (delivery retry), `DRAFT → REJECTED`. The single user edit keeps `DRAFT` and stores revision 2.

## API

All endpoints are under `/api/v1` (Phase 4 removed the `/api` duplicates and aliases). Everything except register/login/refresh/logout needs `Authorization: Bearer <access token>`. List endpoints are paginated (`?page=0&size=20`, max 100). Unknown ids and other users' resources return 404, invalid transitions 409. `GET /api/v1/documents/{id}/events` is a Server-Sent Events stream: a `snapshot` event, then one event per status change named after its topic, heartbeats every 15 s. Swagger UI: `/swagger-ui.html`.

## Cross-cutting
- **Security:** see [07-security](../07-security/README.md). Accounts in `users`; 15-min HS256 access tokens validated by Spring Security's resource server; opaque rotating refresh tokens in an HttpOnly cookie; every query scoped to the owner (404 otherwise); roles `USER`, `ADMIN` (`/api/v1/admin/**`); Redis rate limits (fail open), keyed on the forwarded client IP behind trusted proxies; content-sniffed uploads; actuator on management port 8090.
- **Reliability:** see [06-reliability](../06-reliability/README.md): transactional outbox with SKIP LOCKED relay, in-transaction idempotency claims, delivery state machine, single retry layer (Kafka) + DLQ.
- **Observability:** Micrometer Observation everywhere: HTTP, Kafka producer/consumer, Spring AI (`gen_ai` / vector store), and DocPilot stages (`docpilot.stage.duration`) and provider calls (`docpilot.external.call.duration`). One trace follows a request through the outbox, Kafka and the worker; the relay re-opens the trace stored with the outbox row. Logstash JSON logs with `correlationId` / `traceId`; Prometheus + Grafana; Jaeger via OTLP (`OTEL_EXPORTER_OTLP_ENDPOINT` is the collector base URL). Details: [08-observability](../08-observability/README.md).
- **Schema ownership:** only the API runs Flyway; the worker validates the schema with Hibernate and starts after the API (Compose `depends_on: service_healthy`, Kubernetes init container).
- **AI:** `libs/ai` in the worker: `AiGateway` (structured output, per-call `ai_invocations`), versioned prompts, `DocumentAnalyzer` (single pass / map-reduce), `GroundingRetriever` + `CommunicationWriter` (citations). `MockChatModel` / `MockEmbeddingModel` replace OpenAI when `docpilot.ai.mock=true` (the default). Details: [05-ai](../05-ai/README.md).
- **Delivery:** CI on GitHub Actions builds and tests everything, runs the Compose end-to-end flow and publishes immutable images; see [10-operations](../10-operations/README.md#ci-github-actions).

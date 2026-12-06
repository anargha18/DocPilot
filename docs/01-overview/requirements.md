# DocPilot — AI-Assisted Organizational Communication Platform

## Resume-Ready Summary

Use these directly as resume/portfolio bullets, or adapt to your format:

- Designed and built **DocPilot**, an event-driven Java/Spring Boot platform that uses **Spring AI** to analyze uploaded organizational documents and auto-generate ready-to-send email or social media content.
- Architected an **asynchronous, Kafka-driven processing pipeline** with the **Transactional Outbox Pattern**, idempotent consumers, and exponential-backoff retries with Dead Letter Queues to guarantee reliable, fault-isolated delivery across independent communication channels.
- Implemented **RAG-based content grounding** using PostgreSQL + pgvector embeddings so AI-generated communications stay accurate to the source document.
- Built full observability into the platform — structured logging, Micrometer/Prometheus metrics, Grafana dashboards, and OpenTelemetry distributed tracing with correlation IDs across async Kafka events.

---

> This is the product specification. How each requirement is met today is in [Requirement status](#requirement-status) at the end; what works and what is simulated is in [status.md](../status.md).

## Project Description

**DocPilot** is an AI-assisted, event-driven platform that transforms organizational documents into ready-to-use communications. A user uploads a document, and the system uses **Spring AI** to analyze its content, extract key information, identify its context, and present two output options: **Email** or **Social Media Post**.

Based on the user's selection, DocPilot generates the corresponding content using AI. The user reviews and edits the generated content once, then approves it for delivery. Approved communications are processed asynchronously and delivered through the relevant external service.

The platform uses a distributed, event-driven architecture to provide scalable processing, reliable delivery, fault isolation, idempotent operations, and failure recovery. It also maintains a full document and activity history, so users can review previously uploaded documents and every action taken on them.

---

## Functional Requirements

### 1. Document Management
- Upload organizational documents in PDF, DOCX, or TXT format.
- Store original files in object storage.
- Persist document metadata and processing state in PostgreSQL.
- View previously uploaded documents and track their current processing status.

### 2. AI Document Analysis
- Analyze uploaded documents using Spring AI.
- Extract key facts and generate a concise summary.
- Identify the document's context/category.
- Pass extracted context and facts forward to the content-generation stage.
- Use RAG to ground generated content in the organization's uploaded source material.

### 3. Communication Selection
After analysis, the user selects an output type:

```text
📧 Email
📱 Social Media
```

The selection determines which type of content is generated next.

### 4. AI Content Generation
**Email**
- Generate a subject line and body.
- Adapt tone and content to the document's context.
- Produce professional, organization-ready communication.

**Social Media**
- Generate concise, public-facing content.
- Extract key announcements and highlights.
- Format the content for the target platform.

### 5. Content Review & Approval
- Display AI-generated content before execution.
- Allow the user one round of edits.
- Require explicit approval — only approved content can be executed.

### 6. Communication Execution
After approval, content flows through one of two independent pipelines:

```text
Email Selected → Email Service → Email Provider
Social Media Selected → Social Media Service → Social Media API
```

### 7. Activity History
DocPilot maintains a full history of actions taken on each document, for example:

```text
Document Uploaded → Document Analyzed → Email Selected →
Content Generated → Content Edited → Content Approved → Email Sent
```

Users can view their previous documents and every action performed on each one.

---

## Distributed-System & Non-Functional Requirements

**Asynchronous Processing** — Long-running operations (document processing, AI analysis, content generation, communication delivery) are handled asynchronously via Kafka.

**Scalability**
- Independently scale AI-processing and communication workers.
- Support horizontal scaling across multiple service instances.
- Distribute workload using Kafka consumer groups.

**Reliability**
- Prevent duplicate processing through idempotency (`processed_events` table tracking `event_id` + `consumer_name`).
- Retry transient failures with exponential backoff, with exactly one retry layer per call: the Kafka error handler for everything inside a consumer (AI calls, SMTP, X API, object storage), no in-process retries ([06-reliability](../06-reliability/README.md#4-retries-and-dead-letter-queues)).
- Route repeatedly failed messages to Dead Letter Queues (`*.dlq`) after consumer retries exhaust (`DeadLetterPublishingRecoverer` + `DefaultErrorHandler`).
- Dead Letter Queue inspection & replay mechanism:
  - **Admin REST API**:
    - Inspect: `GET /api/v1/admin/dlq/messages?topic={dlqTopic}&max={max}` (role `ADMIN`)
    - Replay: `POST /api/v1/admin/dlq/replay` with JSON body:
      ```json
      {
        "topic": "document.uploaded.dlq",
        "targetTopic": "document.uploaded",
        "maxRecords": 50
      }
      ```
  - **Kafka CLI**:
    - Inspect messages:
      ```bash
      docker exec -it docpilot-kafka /opt/kafka/bin/kafka-console-consumer.sh \
        --bootstrap-server localhost:9092 \
        --topic document.uploaded.dlq \
        --from-beginning \
        --property print.headers=true --property print.key=true
      ```
    - Replay messages via CLI pipe:
      ```bash
      docker exec -it docpilot-kafka /opt/kafka/bin/kafka-console-consumer.sh \
        --bootstrap-server localhost:9092 \
        --topic document.uploaded.dlq \
        --from-beginning | \
      docker exec -i docpilot-kafka /opt/kafka/bin/kafka-console-producer.sh \
        --bootstrap-server localhost:9092 \
        --topic document.uploaded
      ```
- Persist processing state to support recovery after failure without data loss or duplication.
- Isolate failures so one communication channel can't affect another (Resilience4j circuit breakers + timeouts).

**Data Consistency**
- Use PostgreSQL transactions for business operations.
- Implement the Transactional Outbox Pattern for reliable database-to-Kafka event publishing.
- Handle concurrent updates with optimistic locking (`@Version` on `Document` and `Communication` entities preventing lost updates).
- Keep document and communication states consistent throughout the pipeline.

**Fault Tolerance**
- Apply timeouts and circuit breakers to external service calls.
- Isolate failures between email and social-media processing paths.
- Recover from worker/service failures without losing pending operations.

**Observability**
- Centralized structured logging.
- Application and infrastructure metrics.
- Distributed tracing with correlation IDs across async requests and Kafka events.
- Monitoring of processing latency, failures, retries, and Kafka consumer lag.

---

## Technology Stack

| Category | Technology |
|---|---|
| Language | Java 25 |
| Backend | Spring Boot 4 |
| AI Framework | Spring AI |
| LLM | OpenAI |
| AI Interface | Spring AI `ChatClient` |
| RAG | Spring AI + Embeddings |
| Vector Storage | PostgreSQL + pgvector |
| Database | PostgreSQL |
| ORM | Spring Data JPA / Hibernate |
| Messaging | Apache Kafka |
| Rate limiting | Redis |
| Object Storage | S3 API (AWS SDK v2): RustFS locally, AWS S3 in production |
| Security | Spring Security + JWT |
| Email | SMTP (Mailpit locally) |
| Social Media | X API v2 (labelled simulator by default) |
| Containerization | Docker |
| Orchestration | Kubernetes (Kustomize, Gateway API, KEDA) |
| Frontend | React 19 + TypeScript (Vite) |
| CI | GitHub Actions, CodeQL, Dependabot |
| Metrics | Micrometer + Prometheus |
| Visualization | Grafana |
| Tracing | OpenTelemetry + Jaeger |
| API Documentation | Swagger / OpenAPI |
| Testing | JUnit 5, Mockito, Testcontainers, ArchUnit, Vitest, Playwright, AI eval harness |
| Build | Gradle |

---

## Core Concepts Covered

**Backend** — REST API design, layered architecture, authentication & authorization, database transactions, JPA/Hibernate, file processing, external API integration, state management

**Distributed Systems** — event-driven architecture, asynchronous communication, Kafka partitions, consumer groups, message ordering, consumer scaling, eventual consistency, backpressure, horizontal scaling

**Reliability** — idempotency, Transactional Outbox Pattern, retry with exponential backoff, Dead Letter Queues, circuit breakers, timeouts, fault isolation, failure recovery

**Data** — PostgreSQL, indexing, optimistic locking, ACID transactions, Redis-backed distributed rate limiting, pgvector and semantic search

**AI** — Spring AI, `ChatClient`, versioned prompt templates, structured output, embeddings, RAG, vector similarity search, map-reduce over large documents, citations, prompt-injection defence, evaluation, cost tracking, document classification, information extraction, AI content generation

**Cloud Native** — Docker, Kubernetes, Gateway API, horizontal pod scaling (HPA, KEDA on Kafka lag), service discovery, health/readiness probes, configuration and secrets management, CI/CD

**Observability** — structured logging, Prometheus, Grafana, OpenTelemetry, distributed tracing, correlation IDs, Kafka consumer-lag monitoring

---

## Architecture Summary

DocPilot uses AI to understand and transform documents, while a distributed backend handles reliably processing, approving, tracking, and delivering the resulting communication. AI is a well-bounded capability within a system whose core identity is backend engineering and distributed systems design — which is exactly what the project is meant to showcase.

React web app → nginx (same origin) → **docpilot-api** (REST + SSE, the only schema owner) → PostgreSQL + transactional outbox → Kafka → **docpilot-worker** roles (analysis, generation, delivery) → OpenAI / SMTP / X. Full picture: [02-architecture](../02-architecture/current-architecture.md); decisions: [ADRs](../adr/).

## Requirement status

| Requirement | How it is met | Where |
|---|---|---|
| Upload PDF/DOCX/TXT, object storage, metadata | Content-sniffed upload (≤ 10 MB) to S3, document row with checksum and status | [07-security](../07-security/README.md#uploads), [04-data](../04-data/current-schema.md) |
| AI analysis (summary, facts, category) | Structured output; map-reduce above ~12k tokens; refused above 150k | [05-ai](../05-ai/README.md) |
| RAG grounding | Chunks + embeddings in pgvector; whole document or per-fact retrieval; citations verified against the source | [05-ai](../05-ai/README.md) |
| Email / social selection and generation | Asynchronous (202 + SSE), subject and body separate, posts fit 280 characters | [02-architecture](../02-architecture/current-architecture.md#2-request-generate-edit-approve-deliver) |
| One edit, explicit approval | Domain state machine; every version kept in `communication_revisions` | [ADR-0007](../adr/0007-separate-lifecycles-rich-domain-model.md) |
| Independent delivery pipelines | Separate consumer groups, circuit breakers and time limiters per channel. Email goes to SMTP (Mailpit locally). **X posting is a labelled simulator by default**; the real X API v2 client is tested against a mock server only. | [05-ai](../05-ai/README.md#delivery-providers), [status.md](../status.md) |
| Activity history | Append-only `audit_events` with actors | [04-data](../04-data/current-schema.md) |
| Asynchronous processing via Kafka | Outbox → Kafka → worker roles | [03-design](../03-design/event-catalog.md) |
| Independent scaling of AI and delivery workers | One Deployment per role, KEDA on consumer lag (validated manifests, not yet run on a live cluster) | [10-operations](../10-operations/README.md#autoscaling) |
| Idempotency, retries, DLQ, replay | `processed_events` claim in the business transaction, one retry layer, DLQ + admin replay | [06-reliability](../06-reliability/README.md) |
| Transactional outbox, optimistic locking | `OutboxWriter` (mandatory transaction), `SKIP LOCKED` relay, `@Version` | [06-reliability](../06-reliability/README.md) |
| Fault isolation and recovery | Per-channel circuit breakers; at-most-once guard for external sends | [06-reliability](../06-reliability/README.md#5-failure-modes) |
| Observability | JSON logs with correlation and trace ids, Prometheus metrics incl. consumer lag and AI cost, one trace across the outbox and Kafka | [08-observability](../08-observability/README.md) |
| Security (implied by "organization-ready") | Accounts, JWT + rotating refresh cookie, owner-only access, rate limits | [07-security](../07-security/README.md) |

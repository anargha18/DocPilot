# DocPilot — AI-Assisted Organizational Communication Platform

[![Java](https://img.shields.io/badge/Java-25-orange.svg)](https://openjdk.org/projects/jdk/25/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.0-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1.0-blue.svg)](https://spring.io/projects/spring-ai)
[![Apache Kafka](https://img.shields.io/badge/Apache%20Kafka-4.4.0-black.svg)](https://kafka.apache.org/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL%20%2B%20pgvector-18-blue.svg)](https://github.com/pgvector/pgvector)
[![Swagger](https://img.shields.io/badge/OpenAPI%203.0-Swagger%20UI-green.svg)](http://localhost:8080/swagger-ui.html)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

> **Project status:** the phased redesign is complete (Phases 0–9, [docs/PROGRESS.md](docs/PROGRESS.md)). Two things are simulated or unverified, and the docs say so: social posts go to a labelled **X simulator** unless real X credentials are configured, and the **Kubernetes manifests** are schema-validated but have not been run on a live cluster in this project. AI runs on an offline mock model unless an OpenAI key is set. Details: [docs/status.md](docs/status.md). Full documentation: [docs/](docs/); interview walkthrough: [docs/interview-guide.md](docs/interview-guide.md).

DocPilot is an event-driven Java 25 / Spring Boot 4 platform that transforms organizational documents into ready-to-deliver communications (Email and Social Media). It combines **Spring AI** and **PostgreSQL + pgvector** retrieval-augmented generation (RAG) with a distributed, fault-tolerant backend engineered with **Apache Kafka**, the **Transactional Outbox Pattern**, idempotent consumers, Dead Letter Queue (DLQ) replay, **Redis** rate limiting, and full **OpenTelemetry** observability.

---

## What This Project Demonstrates

DocPilot shows backend engineering and distributed-systems practice end to end, from the domain model to CI and Kubernetes:

- **Backend Engineering**: Layered architecture, RESTful API design with Spring MVC, own user accounts with short-lived JWT access tokens and rotating HttpOnly refresh tokens, owner-scoped object-level authorization, role-based admin access (`ROLE_USER`, `ROLE_ADMIN`), Redis rate limits and content-sniffed uploads ([ADR-0009](docs/adr/0009-security-tokens-ownership-limits.md)), declarative transactions with Spring Data JPA/Hibernate, and Flyway database migrations.
- **Distributed Systems**: Asynchronous event-driven pipeline powered by Apache Kafka, KRaft cluster mode, partition keying for per-document ordering, consumer groups for horizontal scale-out, and eventual consistency.
- **Enterprise Reliability & Fault Isolation**:
  - **Transactional Outbox Pattern**: Eliminates dual-write vulnerabilities between PostgreSQL and Kafka by atomically persisting events and dispatching them via a scheduled outbox relay.
  - **Idempotency**: Message deduplication via a dedicated `processed_events` table tracking `(event_id, consumer_name)` preventing duplicate execution.
  - **Resilience & Circuit Breaking**: Resilience4j Circuit Breakers and Time Limiters isolating external service delivery (SMTP / X API) from core operations.
  - **Dead Letter Queue (DLQ) & Replay Engine**: Automatic error recovery routing exhausted retries to `*.dlq` topics with an administrative REST API for inspection and re-injection.
  - **Optimistic Locking**: Entity versioning (`@Version`) on `Document` and `Communication` guarding against lost updates in concurrent workflows.
- **Data & Storage**: PostgreSQL 18 with `pgvector` HNSW indexing for cosine similarity retrieval, S3-compatible object storage (AWS SDK v2; RustFS locally, AWS S3 in the cloud) for document files, and Redis for distributed rate limiting.
- **AI & RAG Integration**: Spring AI behind one `AiGateway` (native structured output, per-call token/cost records), versioned prompt files, Apache Tika text extraction, token-based chunking with OpenAI embeddings in pgvector, map-reduce for large documents, retrieval-grounded drafts whose citations are checked against the source, escaped delimiters against prompt injection, and a deterministic evaluation harness ([ADR-0011](docs/adr/0011-ai-pipeline-structured-grounded-measured.md)).
- **Cloud Native**: Multi-stage Docker builds with a jlink runtime and layered Spring Boot jars, running as non-root users; Kustomize overlays with Gateway API routing, KEDA autoscaling on Kafka lag and hardened pods; CI on GitHub Actions.
- **Web App**: React 19 + TypeScript single-page app (Vite, TanStack Query, Tailwind) with live status over fetch-based Server-Sent Events, an in-memory access token with silent refresh through the HttpOnly cookie, and an API client generated from the OpenAPI document and guarded by a contract test ([ADR-0010](docs/adr/0010-web-app-stack-session-contract.md)).
- **Full-Stack Observability**: Structured JSON logging via Logstash, Prometheus metrics scraping, custom business metrics via Micrometer, Grafana dashboards, OpenTelemetry distributed tracing with Jaeger, and correlation ID propagation across HTTP headers and Kafka records.

---

## Architecture

### System Architecture

```mermaid
flowchart LR
    browser[Browser] -->|same origin| web["docpilot-web (nginx) :4173"]
    web -->|/api, SSE unbuffered| api["docpilot-api :8080"]
    api -->|files| s3[(S3 storage: RustFS / AWS S3)]
    api -->|"JPA, outbox rows (one transaction)"| pg[(PostgreSQL 18 + pgvector)]
    api -->|rate-limit counters| redis[(Redis)]
    api & worker -->|outbox relay| kafka{{Kafka KRaft}}
    kafka -->|"document.uploaded, communication.requested / approved"| worker["docpilot-worker: analysis, generation, delivery"]
    kafka -->|status events| api
    worker --> s3
    worker -->|chunks, embeddings, results| pg
    worker -->|"LLM + embeddings (mock by default)"| openai[OpenAI]
    worker -->|"SMTP (Mailpit locally)"| mail[Email]
    worker -->|"X API v2 (simulator by default)"| x[X]
    api & worker -.->|OTLP traces| jaeger[Jaeger]
    prom[Prometheus] -.->|scrape| api & worker
```

Every event is written to `outbox_events` in the same transaction as the business change and published by a relay (`SKIP LOCKED`, any number of instances). Consumers claim each event in `processed_events` inside their own transaction, retries happen only in the Kafka error handler, and exhausted records go to `<topic>.dlq` for admin replay. Details: [docs/02-architecture](docs/02-architecture/current-architecture.md), [docs/06-reliability](docs/06-reliability/README.md).

### Module Structure

```text
DocPilot/
├── web/                 # React + TypeScript web app (Vite); nginx image proxies /api to the API
├── apps/api/            # REST + Server-Sent Events, JWT security, use cases; the only Flyway/schema owner
├── apps/worker/         # Kafka consumers: analysis, generation (Spring AI + RAG), SMTP & social delivery
├── libs/domain/         # Entities and state machines (framework-free)
├── libs/persistence/    # Repositories, audit trail, Flyway migrations
├── libs/messaging/      # Event contracts, transactional outbox, idempotent consumers, Kafka/DLQ tooling
├── libs/ai/             # AiGateway, versioned prompts, analysis (map-reduce), grounding + citations, evals, mock models
├── libs/storage/        # S3 API object storage
├── libs/observability/  # Correlation ids, metrics, Micrometer observations, trace context
├── k8s/                 # Kustomize: base, components (in-cluster infra, KEDA/HPA), overlays dev (kind) / production
├── .github/             # CI (GitHub Actions), CodeQL, Dependabot
├── docker/              # Prometheus, Grafana, and Jaeger provisioning configurations
└── docker-compose.yml   # Full-stack multi-container composition
```

---

## Interactive API Documentation (Swagger / OpenAPI)

When running the application, live OpenAPI 3.0 documentation and the interactive Swagger UI are accessible at:

- **Swagger UI**: [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)
- **OpenAPI JSON Specification**: [http://localhost:8080/v3/api-docs](http://localhost:8080/v3/api-docs)

### API Endpoints Summary

| Tag | HTTP Method | Path | Access | Description |
|---|---|---|---|---|
| **Authentication** | `POST` | `/api/v1/auth/register` | Public | Creates an account (role USER; password ≥ 12 characters) |
| **Authentication** | `POST` | `/api/v1/auth/login` | Public | Email + password → access token (JSON, 15 min) + refresh token (HttpOnly cookie) |
| **Authentication** | `POST` | `/api/v1/auth/refresh` | Refresh cookie | Rotates the refresh token, returns a new access token; reusing an old one ends the session |
| **Authentication** | `POST` | `/api/v1/auth/logout` | Refresh cookie | Revokes the session and clears the cookie |
| **Authentication** | `GET` | `/api/v1/auth/me` | Authenticated | Retrieves current authenticated user details and roles |
| **Documents** | `POST` | `/api/v1/documents` | Authenticated | Uploads a PDF/DOCX/TXT (type detected from content, ≤ 10 MB) to S3 object storage and enqueues Kafka outbox event |
| **Documents** | `GET` | `/api/v1/documents` | Authenticated | Lists the caller's documents, newest first, paginated (`page`, `size`) |
| **Documents** | `GET` | `/api/v1/documents/{id}` | Authenticated | Retrieves document processing status and metadata |
| **Documents** | `GET` | `/api/v1/documents/{id}/analysis` | Authenticated | Summary, category, key facts and provenance (model, prompt version, tokens, cost); 404 until analysed |
| **Documents** | `GET` | `/api/v1/documents/{id}/activities` | Authenticated | Chronological audit trail of document lifecycle events |
| **Documents** | `GET` | `/api/v1/documents/{id}/events` | Authenticated | Server-Sent Events: snapshot + live status changes |
| **Communications** | `POST` | `/api/v1/documents/{id}/communications` | Authenticated | Requests an AI draft (Email/Social); 202, generated asynchronously by the worker |
| **Communications** | `POST` | `/api/v1/communications/{id}/retry` | Authenticated | Requests generation again after it failed |
| **Communications** | `GET` | `/api/v1/communications/{id}/revisions` | Authenticated | Generated text and the single user edit |
| **Communications** | `GET` | `/api/v1/documents/{id}/communications` | Authenticated | Lists all communication drafts for a document |
| **Communications** | `GET` | `/api/v1/communications/{id}` | Authenticated | Communication details: text, citations, model, prompt version, simulated-delivery flag |
| **Communications** | `PATCH` | `/api/v1/communications/{id}` | Authenticated | Applies single-round user edit (max 280 chars for social) |
| **Communications** | `POST` | `/api/v1/communications/{id}/approve` | Authenticated | Approves draft and enqueues Kafka outbox event for dispatch |
| **Communications** | `POST` | `/api/v1/communications/{id}/reject` | Authenticated | Rejects draft communication |
| **Admin DLQ** | `GET` | `/api/v1/admin/dlq/messages` | `ROLE_ADMIN` | Inspects uncommitted dead letter queue messages |
| **Admin DLQ** | `POST` | `/api/v1/admin/dlq/replay` | `ROLE_ADMIN` | Replays DLQ messages and resets idempotency records |
| **Admin AI usage** | `GET` | `/api/v1/admin/ai-usage?days=` | `ROLE_ADMIN` | Model calls, tokens, cost and latency per operation and model; recent failures |
| **System** | `GET` | `/api/v1/ping` | Authenticated | Checks the token and the API |
| **Actuator** | `GET` | `/actuator/health`, `/actuator/prometheus` | Management port 8090 | Health (liveness / readiness) and metrics; never exposed publicly |

---

## Quickstart & Setup Instructions

### Prerequisites

- **Java 25** (JDK). Gradle downloads it automatically through the toolchain resolver if it is not installed.
- **Docker** and **Docker Compose**
- *(Optional, web development)* **Node.js 26** (`web/.nvmrc`); the Compose image builds the web app itself
- *(Optional)* **Kubernetes CLI (`kubectl`)** and **kind** for the local Kubernetes deployment

---

### Option 1: One-Command Full Stack (Docker Compose) — Recommended

Start all 12 services (web app, API, worker, PostgreSQL + pgvector, Kafka KRaft, Kafka UI, Redis, S3 object storage (RustFS), Mailpit, Prometheus, Grafana, Jaeger):

```bash
# 1. Clone repository
git clone https://github.com/anargha18/DocPilot.git
cd DocPilot

# 2. Create .env with random local secrets (git-ignored; never overwritten)
scripts/init-env.sh        # or: make env

# 3. Build and launch all services in detached mode
docker compose up -d --build
```

Every document and communication belongs to the user who uploaded it; other users get 404 for it, admins included. The first administrator is created from `DOCPILOT_BOOTSTRAP_ADMIN_EMAIL` / `DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD` in `.env`.

> Upgrading an existing Compose stack: Postgres and RustFS volumes keep the passwords they were created with (formerly `docpilot_secret` / `docpilot_storage_secret`). Put those values into `.env`, or recreate the volumes with `docker compose down -v`.

Verify all containers are up and healthy:

```bash
docker compose ps
```

#### Service Port Reference

| Service | Host Port | Purpose | UI / Health URL |
|---|---|---|---|
| **docpilot-web** | `4173` | **The web app** (nginx; proxies `/api` to the API) | [http://localhost:4173](http://localhost:4173) |
| **docpilot-api** | `8080` | Core REST API & Swagger UI | [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) |
| **docpilot-api management** | `8090` (127.0.0.1 only) | Actuator: health, Prometheus metrics | [http://localhost:8090/actuator/health](http://localhost:8090/actuator/health) |
| **docpilot-worker** | `8081` | Asynchronous Kafka Worker & RAG | [http://localhost:8081/actuator/health](http://localhost:8081/actuator/health) |
| **PostgreSQL** | `5432` | PostgreSQL + pgvector database | `localhost:5432` (`docpilot` / `POSTGRES_PASSWORD` from `.env`) |
| **Apache Kafka** | `9092` | Event Streaming Platform (KRaft) | `localhost:9092` |
| **Kafka UI** | `8085` | Topic & Consumer Group Console | [http://localhost:8085](http://localhost:8085) |
| **Redis** | `6379` | Rate-limit counters | `redis-cli -p 6379 ping` |
| **Object storage (S3 API)** | `9000` | RustFS, S3-compatible | [http://localhost:9000/health](http://localhost:9000/health) |
| **Object storage console** | `9001` | RustFS web console | [http://localhost:9001](http://localhost:9001) (`DOCPILOT_STORAGE_ACCESS_KEY` / `DOCPILOT_STORAGE_SECRET_KEY` from `.env`) |
| **Grafana** | `3000` | Metric Visualizations & Dashboards | [http://localhost:3000](http://localhost:3000) (`admin` / `GRAFANA_ADMIN_PASSWORD` from `.env`; anonymous viewers allowed) |
| **Prometheus** | `9090` | Timeseries Metrics Scraper | [http://localhost:9090](http://localhost:9090) |
| **Jaeger** | `16686` | Distributed Tracing Dashboard | [http://localhost:16686](http://localhost:16686) |
| **Mailpit** | `8025` (UI/API), `1025` (SMTP) | Local mail server: every email the worker sends lands here | [http://localhost:8025](http://localhost:8025) |

---

### Option 2: Local Development Setup (Gradle + Infra Containers)

If you wish to run the Spring Boot applications directly via Gradle with active debugger support:

```bash
# 1. Start backing infrastructure services only (creates .env first if missing)
make up-infra
# Or: docker compose up -d postgres kafka kafka-ui redis object-storage jaeger mailpit prometheus grafana

# 2. Run the API in a terminal (applies the Flyway migrations)
./gradlew :apps:api:bootRun

# 3. Run the worker in a second terminal (after the API is up)
./gradlew :apps:worker:bootRun
```

Both applications will bind to `localhost:8080` and `localhost:8081` using the `local` Spring profile, which reads the secrets from `.env` (the API's actuator is on `localhost:8090`).

```bash
# 4. Optional: the web app with hot reload on http://localhost:5173 (proxies /api to :8080)
cd web && nvm use && npm ci && npm run dev
```

See [docs/09-frontend](docs/09-frontend/README.md) for the web app's structure and workflow.

---

## End-to-End Pipeline Walkthrough

The easiest way is the web app at [http://localhost:4173](http://localhost:4173): create an account, upload a document, watch the analysis arrive live, generate a draft, edit it once and approve it. The same flow with `curl`:

Once the stack is running, execute this step-by-step walkthrough to test the entire lifecycle:

### 1. Register and log in

```bash
curl -s -X POST http://localhost:8080/api/v1/auth/register \
  -H "Content-Type: application/json" \
  -d '{"email": "me@example.com", "password": "a-long-password", "displayName": "Me"}' | jq .

# The access token comes back in JSON; the refresh token is an HttpOnly cookie (kept in cookies.txt here)
TOKEN=$(curl -s -c cookies.txt -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email": "me@example.com", "password": "a-long-password"}' | jq -r '.accessToken')

# After 15 minutes: get a new access token (the cookie is rotated)
TOKEN=$(curl -s -b cookies.txt -c cookies.txt -X POST http://localhost:8080/api/v1/auth/refresh | jq -r '.accessToken')
```

### 2. Upload a Document

```bash
# Create sample announcement document
cat << 'EOF' > product-launch.txt
DocPilot 1.0 has officially launched across enterprise environments.
Key capabilities include multi-channel AI generation, Kafka-driven reliability,
pgvector semantic grounding, and full OpenTelemetry distributed tracing.
EOF

# Upload document
DOC_RESPONSE=$(curl -s -X POST http://localhost:8080/api/v1/documents \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@product-launch.txt")

DOC_ID=$(echo $DOC_RESPONSE | jq -r '.id')
echo "Uploaded Document ID: $DOC_ID"
```

### 3. Verify Asynchronous AI Analysis & RAG Grounding

The document is stored in S3 object storage, an event `document.uploaded` is emitted to Kafka via the Transactional Outbox, and `docpilot-worker` extracts text, chunks content into pgvector, and runs AI analysis:

```bash
# Wait a few seconds (or follow GET .../documents/$DOC_ID/events with curl -N), then check the status
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/documents/$DOC_ID | jq '.status'

# Once READY: summary, category, key facts and provenance
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/documents/$DOC_ID/analysis | jq .
```

The status moves `UPLOADED → PROCESSING → READY` (or `FAILED` with a reason).

### 4. Generate AI Communication Content (Email or Social Media)

Select target channel:

```bash
# Generate Email draft
COMM_RESPONSE=$(curl -s -X POST "http://localhost:8080/api/v1/documents/$DOC_ID/communications" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "type": "EMAIL",
    "tone": "EXECUTIVE_ANNOUNCEMENT"
  }')

COMM_ID=$(echo $COMM_RESPONSE | jq -r '.id')
echo "Communication ID: $COMM_ID (status REQUESTED, HTTP 202)"

# The worker generates the draft; poll until DRAFT (or watch .../documents/$DOC_ID/events with curl -N)
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8080/api/v1/communications/$COMM_ID" | jq '.status, .subject, .body'
```

### 5. Review & Single-Round Edit

DocPilot enforces strict governance: exactly **one** edit round is permitted:

```bash
# Edit draft content
curl -s -X PATCH "http://localhost:8080/api/v1/communications/$COMM_ID" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"subject": "DocPilot 1.0 Enterprise Launch", "body": "Team,\nDocPilot 1.0 is live with Kafka and Spring AI support."}' | jq .
```

### 6. Approve for Asynchronous Dispatch

Only approved content can reach execution:

```bash
# Approve content
curl -s -X POST "http://localhost:8080/api/v1/communications/$COMM_ID/approve" \
  -H "Authorization: Bearer $TOKEN" | jq .
```

The transactional outbox publishes `communication.approved`, and `docpilot-worker` dispatches the message: emails via SMTP (to Mailpit in Compose, http://localhost:8025), social posts to the X simulator by default (`deliverySimulated: true`, nothing is published) or to the X API v2 with `DOCPILOT_X_MODE=api` (see [docs/05-ai](docs/05-ai/README.md#x-delivery)).

### 7. Audit Activity Trail

View the complete immutable audit trail of actions taken on the document:

```bash
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/documents/$DOC_ID/activities | jq .
```

---

## Testing & Quality Assurance

Backend tests run on real infrastructure in containers (PostgreSQL, Kafka, Redis, S3), plus unit tests, architecture rules, an OpenAPI contract test, an AI evaluation dataset, web component tests and two end-to-end flows. CI runs all of them ([docs/10-operations](docs/10-operations/README.md#ci-github-actions)):

```bash
# Run all backend tests across the multi-module project (Docker needed for Testcontainers)
./gradlew test

# Web app: lint, type-check, unit/component tests (Vitest + MSW)
make web-test

# End-to-end against the running Compose stack
scripts/smoke-test.sh          # API flow with curl
make web-e2e                   # the same flow in a real browser (Playwright)
```

### Test Coverage Breakdown

- **Service Logic Unit Tests (JUnit 5 + Mockito)**:
  - `DocumentServiceTest`: File storage delegation, entity persistence, activity logging, outbox event serialization.
  - `AuthenticationIntegrationTest`, `OwnershipIntegrationTest`: registration, login, refresh rotation and reuse detection, roles, 404 for other users' resources on every endpoint.
  - `RedisRateLimiterTest`, `RateLimitIntegrationTest`, `UploadValidatorTest`: rate limits (incl. fail-open), content-sniffed uploads.
  - `ForwardedHeadersIntegrationTest`: client IP, scheme, host and port from trusted proxies only (real Tomcat).
  - `libs/ai` tests (`AiGatewayTest`, `DocumentAnalyzerTest`, `GroundingRetrieverTest`, `CommunicationWriterTest`, `PromptCatalogTest`, …) and the eval harness (`./gradlew :libs:ai:evals`: 9 cases, 115 checks with the mock model; `make evals-live` against OpenAI).
  - `OpenApiContractTest`: the API's OpenAPI document matches `web/openapi.json`, from which the web client's types are generated.
  - `CommunicationReviewServiceTest`: Single-round edit enforcement, draft status checks, 280-char limit for social media, outbox dispatch.
  - `ContentGenerationServiceTest`: Asynchronous generation states, RAG chunk retrieval, LLM call, failure recording, outbox events.
  - `DlqManagementServiceTest`: DLQ consumer inspection, target topic auto-resolution, replay dispatch.
  - `OutboxRelayTest`: Scheduled polling, Kafka producer dispatch, published flag update.
  - `DeliveryServiceTest`: Shared delivery flow for the SMTP and X channels, skip/claim/sent/failed outcomes.
  - `ArchitectureTest` (API, worker): ArchUnit module and layer rules.
  - `DocumentTextExtractorTest`: Apache Tika text parsing across multiple file types.

- **Infrastructure Integration Tests (Testcontainers)**:
  - **PostgreSQL + pgvector** (shared `PostgresIntegrationTest` fixture): `OptimisticLockingConcurrencyTest`, `DocumentRepositoryTest`, `CommunicationRepositoryTest`, `OutboxEventRepositoryTest`, `PgVectorAnalysisIntegrationTest`.
  - **Apache Kafka**: `EventDrivenBackboneIntegrationTest`, `ConsumerIdempotencyIntegrationTest`, `DeliveryChannelIntegrationTest`, `DlqInspectionAndReplayIntegrationTest`, `RecoveryAfterCrashChaosTest`.
  - **S3 object storage**: `S3StorageServiceIntegrationTest` (runs `rustfs/rustfs`, tests bucket creation, uploads, downloads, key sanitising, missing objects).
  - **Redis**: `RedisRateLimiterTest` and `RateLimitIntegrationTest` (real Redis container: window counters, TTL expiry, 429 + `Retry-After`).

- **Web app** (`web/`, Vitest + Testing Library + MSW): session refresh single-flight, token retry, fetch-based SSE parsing and reconnect, sign-in/registration, upload validation and errors, edit-once/approve/retry on drafts, admin guard. Playwright (`web/e2e`) runs register → upload → live analysis → social post → edit → approve → sent → reload → sign out against Compose.

---

## Kubernetes Deployment

`k8s/` is a Kustomize base with two overlays (ADR-0012): `overlays/dev` runs everything on a local kind cluster, and `overlays/production` is a template for managed services. Traffic enters through a Gateway API `HTTPRoute`. The worker runs as three Deployments (analysis, generation, delivery); KEDA scales each on its Kafka consumer lag, and HPAs scale the API and web app on CPU.

```bash
make kind-up           # kind cluster + Envoy Gateway + KEDA + metrics-server, builds/loads images, applies overlays/dev
make k8s-dev-forward   # http://localhost:8088
kubectl -n docpilot get pods,scaledobjects,hpa
make kind-down
```

Details, the production checklist and runbooks: [docs/10-operations](docs/10-operations/README.md).

## CI

GitHub Actions (`.github/workflows/ci.yml`) runs the backend build with all tests, the web app checks, Kubernetes manifest validation, and the end-to-end flow on Compose (smoke test + Playwright) on every push and pull request. Pushes to `main` publish `sha-<commit>` images to GHCR. CodeQL and Dependabot run alongside; the live AI evals are a manual workflow.

---

## Dead Letter Queue (DLQ) Management & Replay

When unrecoverable errors occur or retry policies exhaust, messages route to Dead Letter Queues (`document.uploaded.dlq`, `communication.requested.dlq`, `communication.approved.dlq`, ...). Administrators can inspect and replay them via the REST API:

```bash
source .env   # bootstrap admin credentials
ADMIN_TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d "{\"email\": \"$DOCPILOT_BOOTSTRAP_ADMIN_EMAIL\", \"password\": \"$DOCPILOT_BOOTSTRAP_ADMIN_PASSWORD\"}" | jq -r '.accessToken')

# 1. Inspect uncommitted DLQ messages
curl -s -X GET "http://localhost:8080/api/v1/admin/dlq/messages?topic=document.uploaded.dlq&max=20" \
  -H "Authorization: Bearer $ADMIN_TOKEN" | jq .

# 2. Replay messages back into the pipeline
curl -s -X POST "http://localhost:8080/api/v1/admin/dlq/replay" \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "topic": "document.uploaded.dlq",
    "targetTopic": "document.uploaded",
    "maxRecords": 50
  }' | jq .
```

---

## Useful Makefile Commands

| Command | Action |
|---|---|
| `make web-dev` / `make web-test` / `make web-e2e` | Web app dev server (:5173), checks, end-to-end flow |
| `make openapi-update` | Accept an API change: refresh `web/openapi.json` and the generated client types |
| `make env` | Create `.env` with random local secrets (`scripts/init-env.sh`; never overwrites) |
| `make up` | Start full Docker Compose stack |
| `make up-build` | Rebuild application images and start full Docker Compose stack |
| `make up-infra` | Start infrastructure services only (Postgres, Kafka, Redis, object storage, Jaeger, Prometheus, Grafana) |
| `make down` | Stop and remove all containers and networks |
| `make ps` | Check health and status of all containers |
| `make logs` | Follow aggregate logs from all containers |
| `make test` | Run test suite across all subprojects |
| `make kind-up` / `make kind-down` | Local Kubernetes on kind (`k8s/overlays/dev`), delete the cluster |
| `make k8s-dev-apply` / `make k8s-dev-forward` | Re-apply the dev overlay; open it on http://localhost:8088 |
| `make k8s-validate` | Render all overlays and validate them against the Kubernetes/CRD schemas (CI does the same) |
| `make check-db` | Inspect PostgreSQL connectivity and pgvector extension status |

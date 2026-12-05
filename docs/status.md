# What Works Today

Honest, current status of each capability. Update this file whenever a phase changes behaviour.
_Last updated: 2026-12-05 (after Phase 4)._

| Capability | Status | Notes |
|---|---|---|
| Build (Gradle 9.9) | ✅ Works | Java 25, Spring Boot 4.2.0, Spring AI 2.1.0, Jackson 3. Modules: `apps/api`, `apps/worker`, `libs/{domain,observability,persistence,messaging,ai,storage}`; ArchUnit rules. |
| Automated tests | ✅ 186/186 passing | Hermetic: only Docker needed. All tests run on PostgreSQL (no H2, F-26). End-to-end: `scripts/smoke-test.sh` 22/22 on the Compose stack. |
| Login (JWT) | ✅ Works | In-memory users `user/password`, `admin/password`. No users table yet (F-11). |
| Upload document (PDF/DOCX/TXT) | ✅ Works | Stored through the S3 API (RustFS locally, AWS S3 by config). Storage down → HTTP 503, nothing written. SHA-256 checksum recorded. |
| Async analysis (Kafka → worker) | ✅ Works | Tika extraction → replace chunks in `document_chunks` (FK + unique per document) → LLM analysis → `READY`; no DB transaction held during external calls; duplicate or late events never pull a READY document back. |
| AI provider | ⚠️ Mock by default | `DOCPILOT_AI_MOCK=true` everywhere (Compose, defaults). Set `DOCPILOT_AI_MOCK=false` + `OPENAI_API_KEY` for real OpenAI. |
| Generate email / social draft | ✅ Asynchronous | `POST` returns 202 (`REQUESTED`); the worker generates the draft (`GENERATING → DRAFT`). AI failure → `GENERATION_FAILED`, Kafka retries then DLQ; `POST /communications/{id}/retry` afterwards. |
| Live status updates (SSE) | ✅ Works | `GET /api/v1/documents/{id}/events`: snapshot + every status change, from any API instance. Browsers need a fetch-based SSE client to send the JWT (Phase 5/6). |
| Single edit + approve / reject | ✅ Works | Communication has its own lifecycle (`DRAFT → APPROVED → SENDING → SENT/FAILED`, `REJECTED`); the document stays `READY`. Email subject/body stored separately; every version kept in `communication_revisions`. |
| Email delivery | ⚠️ Fails in Docker | No SMTP server in Compose (F-20); after 3 attempts the message goes to `content.approved.dlq`. Works against a reachable SMTP server. Never sent twice (SENDING guard). |
| Social (X) delivery | ⚠️ Stub | `DefaultXApiClient` only logs and fabricates a tweet id (F-20). |
| Activity history | ✅ Works | `audit_events`: actor (username or `system`), entity, structured payload; append-only (DB trigger). |
| DLQ inspect / replay (admin) | ✅ Works | `GET /api/v1/admin/dlq/messages`, `POST /api/v1/admin/dlq/replay`. |
| Outbox relay | ✅ Works | Runs in API and worker; `SKIP LOCKED` makes any number of instances safe; old rows purged after 7 days. |
| Rate limiting | ❌ Not wired | `DistributedRateLimiter` exists but is never called (F-11). |
| Observability | ✅ Works | Micrometer Observation: one trace from the HTTP request through the outbox, Kafka and the worker to SMTP/X (Jaeger :16686); stage and provider timers + Spring AI `gen_ai` metrics in Prometheus/Grafana :3000; JSON logs with correlation and trace ids. |
| Docker Compose stack | ✅ Starts on a fresh machine | 10 services, all images pinned; see root README for ports. |
| Kubernetes manifests | ⚠️ Demo only | Infra images pinned; single replica, app images `:latest`, plain-text secrets, no HPA/Ingress (F-21). |
| Frontend | ❌ None | Planned: React + Vite (Phase 6). |
| CI | ❌ None | Planned: Phase 8. |

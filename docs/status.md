# What Works Today

Honest, current status of each capability. Update this file whenever a phase changes behaviour.
_Last updated: 2026-11-29 (after Phase 2)._

| Capability | Status | Notes |
|---|---|---|
| Build (Gradle 9.9, 3 modules) | ✅ Works | Java 25, Spring Boot 4.2.0, Spring AI 2.1.0, Jackson 3 |
| Automated tests | ✅ 139/139 passing | Hermetic: only Docker needed (Testcontainers). Some API/worker tests still use H2 (F-26). End-to-end: `scripts/smoke-test.sh` 10/10 on the Compose stack. |
| Login (JWT) | ✅ Works | In-memory users `user/password`, `admin/password`. No users table yet (F-11). |
| Upload document (PDF/DOCX/TXT) | ✅ Works | Stored through the S3 API (RustFS locally, AWS S3 by config). Storage down → HTTP 503, nothing written. |
| Async analysis (Kafka → worker) | ✅ Works | Tika extraction → replace chunks in pgvector → LLM analysis → `ANALYZED`; no DB transaction held during external calls; duplicate events are no-ops. |
| AI provider | ⚠️ Mock by default | `DOCPILOT_AI_MOCK=true` everywhere (Compose, defaults). Set `DOCPILOT_AI_MOCK=false` + `OPENAI_API_KEY` for real OpenAI. |
| Generate email / social draft | ⚠️ Synchronous | Runs inside the HTTP request (F-05, Phase 4). AI failure → 502, document unchanged. |
| Single edit + approve / reject | ✅ Works | Status edge cases fixed (F-10); full lifecycle separation in Phase 3. |
| Email delivery | ⚠️ Fails in Docker | No SMTP server in Compose (F-20); after 3 attempts the message goes to `content.approved.dlq`. Works against a reachable SMTP server. Never sent twice (SENDING guard). |
| Social (X) delivery | ⚠️ Stub | `DefaultXApiClient` only logs and fabricates a tweet id (F-20). |
| Activity history | ✅ Works | No actor recorded. |
| DLQ inspect / replay (admin) | ✅ Works | `GET /api/admin/dlq/messages`, `POST /api/admin/dlq/replay`. |
| Outbox relay | ✅ Works | Runs in API and worker; `SKIP LOCKED` makes any number of instances safe; old rows purged after 7 days. |
| Rate limiting | ❌ Not wired | `DistributedRateLimiter` exists but is never called (F-11). |
| Observability | ✅ Works | JSON logs, Prometheus `/actuator/prometheus`, Grafana :3000, Jaeger :16686. |
| Docker Compose stack | ✅ Starts on a fresh machine | 10 services, all images pinned; see root README for ports. |
| Kubernetes manifests | ⚠️ Demo only | Infra images pinned; single replica, app images `:latest`, plain-text secrets, no HPA/Ingress (F-21). |
| Frontend | ❌ None | Planned: React + Vite (Phase 6). |
| CI | ❌ None | Planned: Phase 8. |

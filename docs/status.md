# What Works Today

Honest, current status of each capability. Update this file whenever a phase changes behaviour.
_Last updated: 2026-11-29 (after Phase 1)._

| Capability | Status | Notes |
|---|---|---|
| Build (Gradle 9.9, 3 modules) | ✅ Works | Java 25, Spring Boot 4.2.0, Spring AI 2.1.0, Jackson 3 |
| Automated tests | ✅ 117/117 passing | Hermetic: only Docker needed (Testcontainers). API and worker unit-level tests still use H2 (F-26). |
| Login (JWT) | ✅ Works | In-memory users `user/password`, `admin/password`. No users table yet (F-11). |
| Upload document (PDF/DOCX/TXT) | ✅ Works | Stored in MinIO. Silently falls back to API memory if MinIO is down at startup (F-04). MinIO images are no longer published, so a fresh machine cannot start it (F-28). |
| Async analysis (Kafka → worker) | ✅ Works | Tika extraction → chunk + embed into pgvector → LLM analysis → `ANALYZED`. |
| AI provider | ⚠️ Mock by default | `DOCPILOT_AI_MOCK=true` everywhere (Compose, defaults). Set `DOCPILOT_AI_MOCK=false` + `OPENAI_API_KEY` for real OpenAI. |
| Generate email / social draft | ⚠️ Synchronous | Runs inside the HTTP request (F-05). |
| Single edit + approve / reject | ✅ Works | Status edge cases are buggy (F-10). |
| Email delivery | ⚠️ Fails in Docker | No SMTP server in Compose (F-20). Works against a reachable SMTP server. |
| Social (X) delivery | ⚠️ Stub | `DefaultXApiClient` only logs and fabricates a tweet id (F-20). |
| Activity history | ✅ Works | No actor recorded. |
| DLQ inspect / replay (admin) | ✅ Works | `GET /api/admin/dlq/messages`, `POST /api/admin/dlq/replay`. |
| Outbox relay | ⚠️ API only | Runs only in the API (worker has no `@EnableScheduling`); unsafe with >1 API replica (F-08). |
| Rate limiting | ❌ Not wired | `DistributedRateLimiter` exists but is never called (F-11). |
| Observability | ✅ Works | JSON logs, Prometheus `/actuator/prometheus`, Grafana :3000, Jaeger :16686. |
| Docker Compose stack | ⚠️ Starts only with a cached MinIO image | 11 services, all other images pinned; see root README for ports and F-28. |
| Kubernetes manifests | ⚠️ Demo only | Infra images pinned (except MinIO); single replica, app images `:latest`, plain-text secrets, no HPA/Ingress (F-21). |
| Frontend | ❌ None | Planned: React + Vite (Phase 6). |
| CI | ❌ None | Planned: Phase 8. |

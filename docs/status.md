# What Works Today

Honest, current status of each capability. Update this file whenever a phase changes behaviour.
_Last updated: 2026-11-29 (after Phase 0)._

| Capability | Status | Notes |
|---|---|---|
| Build (Gradle, 3 modules) | ✅ Works | Java 21 toolchain, Spring Boot 3.3.4, Spring AI 1.0.0 |
| Automated tests | ✅ 117/117 passing | Needs Docker. 3 tests also need the local Compose infra running (`make up-infra`) (F-27). API and worker tests use H2 (F-26). |
| Login (JWT) | ✅ Works | In-memory users `user/password`, `admin/password`. No users table yet (F-11). |
| Upload document (PDF/DOCX/TXT) | ✅ Works | Stored in MinIO. Silently falls back to API memory if MinIO is down at startup (F-04). |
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
| Docker Compose stack | ✅ Starts | 11 services; see root README for ports. |
| Kubernetes manifests | ⚠️ Demo only | Single replica, `:latest` images, plain-text secrets, no HPA/Ingress (F-21). |
| Frontend | ❌ None | Planned: React + Vite (Phase 6). |
| CI | ❌ None | Planned: Phase 8. |

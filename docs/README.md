# DocPilot Documentation

| Start with | Why |
|---|---|
| [PROGRESS.md](PROGRESS.md) | Redesign phases, what has been done, what is next. Read this first in every session. |
| [status.md](status.md) | What actually works today, and what is stubbed or broken. |
| [review/2026-11-22-architecture-review.md](review/2026-11-22-architecture-review.md) | Full list of findings (`F-xx`) driving the redesign. |

## Sections

| Folder | Contents | State |
|---|---|---|
| [01-overview/](01-overview/) | [requirements.md](01-overview/requirements.md): product description, functional and non-functional requirements | Available |
| [02-architecture/](02-architecture/) | [current-architecture.md](02-architecture/current-architecture.md): containers, Kubernetes deployment, modules, sequence diagrams, lifecycles | Available |
| [03-design/](03-design/) | [event-catalog.md](03-design/event-catalog.md): Kafka topics, keys, headers, payloads, retries | Available |
| [04-data/](04-data/) | [current-schema.md](04-data/current-schema.md): ERD, migrations V1–V11, indexes | Available |
| [05-ai/](05-ai/) | [README.md](05-ai/README.md): AI pipeline, prompts and versions, large documents, grounding and citations, evaluation harness, cost visibility, Mailpit and X delivery | Available |
| [06-reliability/](06-reliability/) | Outbox, idempotency, delivery state machine, retries/DLQ, failure modes | Available |
| [07-security/](07-security/) | Authentication, authorization, rate limits, secrets, threat model | Available |
| [08-observability/](08-observability/) | Traces across the outbox, logs, metrics catalogue, PromQL for common questions, dashboards, gaps | Available |
| [09-frontend/](09-frontend/) | Web app: screens, flow, structure, workflow | Available |
| [10-operations/](10-operations/) | Ways to run, Kubernetes (kind, production checklist, autoscaling), CI, configuration reference, runbooks | Available |
| [adr/](adr/) | Architecture Decision Records | 12 accepted |
| [interview-guide.md](interview-guide.md) | Pitch, what to draw, decisions to defend, deep-dive answers, stories, limits, demo script | Available |

## Keeping docs in sync
- Every phase updates [PROGRESS.md](PROGRESS.md) and [status.md](status.md) before it is considered done.
- "As-is" documents describe the code exactly as it is; they are rewritten (not appended to) when the code changes.
- Diagrams are Mermaid inside Markdown so they are versioned and reviewed with the code.
- A new significant decision gets a new ADR; accepted ADRs are not edited, only superseded.

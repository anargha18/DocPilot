# ADR-0001: Modular monolith API + async worker

- **Status:** Accepted (2026-11-29); implemented in Phase 4, see [ADR-0008](0008-async-generation-sse-modules-observation.md) (adds `libs/observability`)
- **Deciders:** project owner

## Context
DocPilot has two kinds of work: short interactive requests (upload, review, approve) and slow, failure-prone background work (text extraction, embeddings, LLM calls, email/social delivery). The current code already has two deployables, but a shared `docpilot-common` module holds almost everything (finding F-13) and both apps own the schema (F-14).

## Decision
Keep **two deployables**, and do not split into microservices:
- `docpilot-api`: REST + Server-Sent Events, the only Flyway/schema owner, writes outbox events.
- `docpilot-worker`: Kafka consumers. Same image, run as separately scaled deployments via profiles (ingestion, generation, delivery).

Restructure code into clear modules (`apps/`, `libs/domain`, `libs/persistence`, `libs/messaging`, `libs/ai`, `libs/storage`) with boundaries enforced by architecture tests (Phase 4).

Target event flow: `document.uploaded → document.analyzed`, `communication.requested → communication.generated`, `communication.approved → communication.delivered | communication.failed`.

## Consequences
- One database and one transaction boundary per use case, which keeps the outbox pattern simple.
- Independent scaling of the slow work without the cost of service-to-service networking, distributed transactions or per-service databases.
- Interview talking point: the system is decomposed by workload, not by noun, and the split can still happen later along module boundaries.

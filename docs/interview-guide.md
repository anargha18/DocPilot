# Interview Guide

How to present DocPilot, what to draw, which decisions to defend and which limits to admit. Every claim here points to code, a test or a document in this repository.

## The pitch

**30 seconds.** DocPilot turns an uploaded document into an email or a social post. AI analyses the document; the user edits the draft once and approves it; the system delivers it. The AI part is small on purpose. The project is about the backend around it: a transactional outbox into Kafka, idempotent consumers, one retry layer with dead-letter queues and replay, owner-scoped security, live status over Server-Sent Events, measured AI quality and cost, and autoscaling on Kafka lag.

**2 minutes.** Add the story. I started from a working but fragile prototype, reviewed it and found 28 problems (`docs/review/`). Examples: events published twice, retries multiplying to 9 SMTP attempts, any user able to approve anyone's document, tests on H2 while production ran Postgres. I then redesigned it in ten phases, each with a decision record (12 ADRs) and tests before it was called done.

## What to draw

```mermaid
flowchart LR
    B[Browser] --> N[nginx: SPA + /api proxy] --> A[API]
    A -->|"one transaction: business rows + outbox row"| P[(Postgres + pgvector)]
    P -.->|"relay, SKIP LOCKED"| K{{Kafka}}
    K --> W1[analysis worker] & W2[generation worker] & W3[delivery worker]
    W1 & W2 -->|LLM, embeddings| AI[OpenAI]
    W3 --> M[SMTP] & X[X API]
    K -->|status events| A -->|SSE| B
```

Walk one upload through it: `POST /documents` → file to S3 *outside* any transaction (storage down → 503, nothing written) → one transaction writes the document, the audit event and the outbox row → the relay publishes `document.uploaded` → the analysis worker claims the event in `processed_events` inside its own transaction → the analysis is stored and `document.analyzed` goes out the same way → the API's SSE listener pushes it to the browser.

## Decisions to defend

| Decision | One-line reason | Alternative and why not | Source |
|---|---|---|---|
| Modular monolith API + worker | Two deployables with separate scaling needs; modules enforced by Gradle + ArchUnit | Microservices: one team, one database, distributed transactions for nothing | ADR-0001, `ArchitectureTest` |
| Transactional outbox | DB change and event commit together; no dual write | Send to Kafka after commit (lost events on crash), CDC/Debezium (another system to run) | `OutboxWriter` (MANDATORY tx), `OutboxRelay` |
| Idempotency claim inside the business transaction | A duplicate fails the claim and rolls back everything | Check-then-act across transactions (what the prototype did: duplicate emails, F-07) | `IdempotentConsumerService` |
| At-most-once for external sends | `SENDING` guard + optimistic lock; a crash after sending leaves it `SENDING` for an operator | Retry blindly: risk sending an email twice | `DeliveryStateService`, 06-reliability |
| One retry layer (Kafka error handler) | Predictable attempt count, DLQ after it | Retries in code + client + Kafka multiply (F-09: 3 × 3 = 9); Spring AI's default 3 client retries were switched off for the same reason | 06-reliability §4 |
| Separate document and communication lifecycles | A failed draft must not fail the document | One status column for both (the prototype marked documents `FAILED` permanently, F-10) | ADR-0007 |
| Async generation: 202 + SSE | LLM calls take seconds; HTTP threads stay free | Synchronous call (F-05); WebSockets (bidirectional not needed; SSE works through plain HTTP proxies) | ADR-0008 |
| JWT access token in memory + rotating refresh cookie | XSS cannot read the refresh token; a reused refresh token ends the session | localStorage (readable by scripts); server sessions (state in every API instance) | ADR-0009, ADR-0010 |
| 404 for other users' resources | Doesn't reveal that the id exists | 403 (confirms existence) | `OwnershipIntegrationTest` |
| Rate limits fail open | Redis outage must not take login down | Fail closed (Redis becomes a single point of failure for the API) | `RedisRateLimiter` |
| Structured output + checked citations | Parsing free text broke (subject lines); citations to unknown sources are dropped, quotes are checked word for word (normalised) and shown as verified or not | Prompt-and-parse; trusting the model's quotes | ADR-0011, `CommunicationWriter` |
| Map-reduce above ~12k tokens, hard limit at 150k | Bounded cost and context; refuse before spending money | Send everything (context overflow, F-19) | `DocumentAnalyzer` |
| Deterministic eval harness | Prompt changes are tested like code: 115 checks in CI with a mock model, live run on demand | Eyeballing outputs | `libs/ai/src/evals` |
| KEDA on consumer lag for workers | Lag is work waiting; an analysis pod waits on the model, so CPU stays low while the backlog grows | HPA on CPU | ADR-0012 |
| Kustomize, Gateway API | Two environments, plain YAML patches; ingress-nginx was retired in March 2026 | Helm (templating for one app), Ingress | ADR-0012 |
| Testcontainers everywhere | Tests use the same Postgres, Kafka, Redis, S3 as production | H2 (dialect drift: JSONB, pgvector, `SKIP LOCKED`, F-26) | 274 backend tests |

## Deep dives (likely questions)

**"How do you guarantee an event is published exactly once?"** I don't. Publishing is at-least-once: the relay can send a row and crash before marking it published. Effects are made single by the consumer: the event id is the outbox row id, and the consumer inserts `(consumer, event_id)` into `processed_events` in the same transaction as its work. A duplicate inserts nothing and rolls back. External sends add the status guard.

**"What if two relays run at once?"** They claim rows with `FOR NO KEY UPDATE SKIP LOCKED`, so each row goes to one relay (`OutboxRelaySkipLockedIntegrationTest`). If one event of an aggregate fails, later events of that aggregate in the batch wait, which keeps per-document ordering (the record key is the aggregate id).

**"How does a trace survive the outbox?"** The relay runs later on another thread, which would start a new trace. The `traceparent` is stored with the outbox row, and the relay opens its span as a child of it. Spring Kafka's observation then carries it to the worker. In Jaeger, one upload is one trace from the HTTP request to the model call.

**"What happens when the LLM is down?"** Each attempt records `GENERATION_FAILED` and an event. Kafka retries with backoff, then dead-letters. The document stays `READY`. The user can retry from the UI; an admin can replay the DLQ, and replay deletes the idempotency markers so the work actually reruns.

**"How do you scale it?"** API and web scale on CPU. Each worker role scales on its own consumer-group lag, up to the partition count, because extra consumers would sit idle. Scale-in can stop a pod mid-record; the offset isn't committed, another pod redoes the work, and idempotency keeps the effect single.

**"How do you stop prompt injection?"** Untrusted document text goes into the prompt inside delimiters with escaping, and the system prompt says it is data. The model answers in a JSON schema, not free text. Citations must name a source that was actually provided, and each quote is checked against that source and labelled verified or not in the UI. The eval set contains an injection case. It reduces the risk; it doesn't remove it, and a human approves every draft before sending.

**"How do you know the AI is any good?"** The eval harness (9 cases, 115 deterministic checks: facts kept, no invented numbers, injection ignored, citations valid, lengths) runs in CI with a mock model, so the pipeline logic is tested. Model quality needs `make evals-live` with an API key, which hasn't been run in this environment (admit it).

**"What does it cost?"** Every model call is a row in `ai_invocations` (tokens, latency, cost from a configured price list), visible on the admin AI usage page and in Prometheus. Analyses and drafts show which model and prompt version produced them.

## Stories (problems found and fixed)

Use one or two; each shows how you work.
- **Retry amplification (F-09).** A helper retried 3 times inside a circuit breaker inside a Kafka handler that also retried 3 times: up to 9 SMTP attempts per message, with a time limiter firing mid-backoff. Fix: one retry layer. Later, Spring AI's default of 3 client retries would have brought it back; it is switched off and a test checks it (`ExternalCallRetryPolicyIntegrationTest`).
- **Self-invocation (F-01).** `@Transactional` methods called on `this` ran without a transaction, so a crash left partial state. Fix: explicit `TransactionTemplate` and separate beans; now a rule in `CLAUDE.md`.
- **Tests that lied (F-26, F-27).** Tests ran on H2 while production ran Postgres, and some silently needed the local Compose stack. Fix: every test on Testcontainers Postgres with Flyway + `validate`.
- **The 403 that only a browser saw (Phase 8).** Making the rate limiter proxy-aware (trusting `X-Forwarded-*`) made Tomcat assume port 80, so the browser's `Origin: http://localhost:4173` looked cross-origin and every POST failed. The curl smoke test passed; the Playwright flow caught it. Fix: nginx forwards the port; a test covers it. Lesson: end-to-end tests need a real browser.
- **CI that never could have worked (Phase 9).** The first CI run failed: `gradle-wrapper.jar` had never been committed, because `*.jar` in `.gitignore` overrode its re-include. Local builds hid it. Fix: reorder `.gitignore`, commit the jar (checksum verified against Gradle's), and rerun the build on a clean copy of the repository.

## Limits to admit (and what you'd do next)

| Limit | Next step |
|---|---|
| X posting is a labelled simulator by default; the real client is tested against a mock server only | Run against a test account |
| Kubernetes manifests are schema-validated, not run on a live cluster here | `make kind-up`, load test, watch KEDA |
| Model quality not measured with a real model here | `make evals-live`, compare prompt versions |
| Access tokens stay valid for up to 15 min after logout | Short deny-list in Redis if needed |
| A delivery stuck in `SENDING` after a crash needs an operator | Provider idempotency keys where the API supports them |
| No alert rules, no percentiles, no NetworkPolicies | Alerts on lag/DLQ/5xx, histograms, default-deny policies |
| Open registration allows cost abuse across many accounts | Invite-only or per-organisation quotas |

## Numbers worth remembering

- 274 backend tests (all on real Postgres/Kafka/Redis/S3 in containers), 46 web tests, 115 eval checks, smoke test 48 checks, 1 Playwright flow; all in CI.
- 12 ADRs, 28 findings (all closed), Phases 0–9.
- Access token 15 min; refresh 7 days rotating, 30-day session limit; auth limit 20/min per IP; uploads ≤ 10 MB.
- Analysis: single pass up to ~12k tokens, map-reduce over 6k-token sections, refused above 150k.
- Images: API 550 → 359 MB, worker 798 → 608 MB; jlink runtime 187 → 62 MB; a code change ships an ~86 kB layer.

## Five-minute demo

1. `make up-build`, open http://localhost:4173, register.
2. Upload a PDF; watch `UPLOADED → PROCESSING → READY` arrive live (SSE).
3. Show the analysis and its provenance (model, prompt version, tokens).
4. Generate an email and a social post; show **Sources** with verified quotes.
5. Edit once, approve; open Mailpit (http://localhost:8025) to see the email; point at the "Simulated delivery" label on the post.
6. Jaeger (http://localhost:16686): open the trace of the upload, from HTTP through the outbox and Kafka to the model call.
7. As admin: AI usage page, dead letters (replay).

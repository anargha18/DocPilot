# ADR-0011: AI pipeline: structured output, versioned prompts, large documents, citations, evals, delivery providers

- **Status:** Accepted (2026-12-06, Phase 7)
- **Deciders:** project owner (phase approval, X client choice), implemented in Phase 7
- **Builds on:** [ADR-0004](0004-llm-provider-openai.md) (OpenAI through Spring AI), [ADR-0008](0008-async-generation-sse-modules-observation.md) (generation in the worker, no in-process retries)
- **Findings:** F-19 (AI quality and cost), F-20 (no SMTP in Compose, fake X client), review rows `ai_invocations` and `document_analyses` provenance

## Context
After Phase 6 the AI code worked, but it could not be trusted or measured:
- the whole document went into one prompt (context overflow on long documents);
- document text was pasted into prompts without delimiters (prompt injection);
- the email subject was parsed out of free text (`Subject: ...`), social posts were cut with `substring` (broken emoji);
- retrieval used one query built from the summary, so it mostly returned what the summary already said; drafts carried no evidence;
- prompts were Java string constants without versions; there was no evaluation and no record of tokens, latency or cost;
- the OpenAI client retried three times by itself inside Kafka consumers (Spring AI default `max-retries: 3`), against F-09;
- Compose had no SMTP server (emails always failed) and the X client invented post ids.

## Decision

### 1. One gateway for every model call (`libs/ai`, `AiGateway`)
- Calls go through `ChatClient` with **native structured output** (`AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT`): for OpenAI the JSON schema of a Java record is sent as `response_format`, so the answer is parsed, never scraped. Records: `DocumentAnalysisResult` (category is an enum in the schema), `SectionNotes`, `EmailDraft`, `SocialPost` with `Citation`s.
- Prompts are rendered before the call and the chat client's own template step is replaced by `NoOpTemplateRenderer`, so braces in documents are never interpreted.
- Every call is recorded through the `AiInvocationRecorder` port (the worker writes `ai_invocations`, migration V11): operation, model (from the response metadata), prompt version, tokens in/out, latency, cost, outcome, error. Micrometer counters `docpilot.ai.calls`, `docpilot.ai.tokens`, `docpilot.ai.cost` carry task and model tags (Spring AI's own `gen_ai` observations stay).
- Cost = tokens × `docpilot.ai.pricing.<model or prefix>` (USD per million). Prices are configuration, not code: unknown models are stored with `cost_usd = NULL`, not a guess.
- **No retries in the gateway, and `spring.ai.openai.max-retries: 0`**: the Kafka error handler is the only retry layer (F-09). A test asserts one model call per failed attempt.

### 2. Versioned prompts (`PromptCatalog`)
- Templates live in `libs/ai/src/main/resources/prompts/<id>/<version>/{system,user}.st` (`analysis`, `analysis-section`, `analysis-merge`, `email`, `social`). The active version per id is configuration (`docpilot.ai.prompts.*`, default `v1`); a missing version fails at startup.
- The stored label is `<id>.<version>@<12 hex of SHA-256 over both templates>`. An edit without a version bump still changes the label, so provenance always identifies the exact text.
- Provenance is stored on `document_analyses` (model, prompt version, strategy, section count, tokens, latency, cost) and `communications` (model, prompt version, citations).

### 3. Prompt-injection defence in depth
- Untrusted text (document, sections, notes derived from the document, sources, and user-supplied tone/platform) is wrapped by `UntrustedText` in `<document>`, `<section>`, `<notes>`, `<source id="Sn">`. These tags are escaped inside the text, so a document cannot close its delimiter; control characters are dropped.
- Every system prompt states that tagged content is data and that instructions inside it are not followed.
- The output side is constrained as well: a fixed schema, an enum category, citations checked against the provided ids, and deterministic eval checks for injected payloads. This reduces the risk; it does not remove it (a model can still be persuaded to paraphrase an injected claim), which is why drafts need human approval before delivery (existing rule).

### 4. Large documents: single pass or map-reduce (`DocumentAnalyzer`)
| Estimated tokens (JTokkit) | Strategy |
|---|---|
| ≤ `single-pass-max-tokens` (12,000) | one `analysis` call |
| above | split into `section-tokens` (6,000) sections, `analysis-section` per section (up to `map-concurrency` = 4 at a time, virtual threads carrying the trace context), `analysis-merge` over the notes; notes that are themselves too long are merged in batches first (hierarchical reduce) |
| > `max-input-tokens` (150,000) | `DocumentTooLargeException`, checked **before** embedding or any model call; registered as not retryable, so the record goes to the DLQ after one attempt and the document is `FAILED` with the reason |

`max.poll.interval.ms` for the worker is raised to 10 minutes so a long map-reduce does not make the broker evict the consumer. A Kafka retry repeats the whole analysis; caching section notes was judged not worth the complexity at three attempts.

Alternatives: "refine" chains (sequential, slow, early sections dominate), embedding-only extraction (misses facts that are not semantically close to a query), or truncation (silently drops content). Map-reduce is parallel, bounded and keeps late sections (the eval dataset checks a fact from the last section).

### 5. Grounding and citations
- `GroundingRetriever`: if all chunks of the document fit `whole-document-max-tokens` (6,000), every chunk is a source, in document order. Otherwise one retrieval query per key fact (up to 5) plus the summary, `per-query-top-k` (3) each, interleaved by rank, deduplicated, at most `max-sources` (8).
- Sources are labelled `S<chunk index + 1>` (stable per document). The model must cite `sourceId` + an exact short quote. `CommunicationWriter` drops citations to ids that were not provided and marks each kept quote `verified` if it occurs in the source (case, whitespace and quote characters normalised). Citations are stored as JSONB on the communication and shown in the web app, with unverified quotes flagged.
- Social posts are fitted with `SocialText` (grapheme clusters via `BreakIterator`, word boundary, ellipsis); the limit stays 280 UTF-16 units, matching the domain rule and the web counter.

### 6. Evaluation harness (`libs/ai/src/evals`, `./gradlew :libs:ai:evals`)
- A versioned dataset (`evals/cases.json`, 9 cases: four document types, prompt injection, delimiter escape, a ~7,000-token report, emoji/non-Latin text, a near-empty memo) runs through the production `DocumentAnalyzer` and `CommunicationWriter` with the active prompts.
- Deterministic checks: category in the allowed set, required facts kept, **every number in the output occurs in the document** (hallucinated figures), forbidden strings absent (injection), strategy, subject/post length, no broken characters, at least one citation with no unknown ids and at least half verified.
- Mock mode runs in `check` and must pass 100 %. It validates the pipeline and the harness, not prompt quality. Live mode (`-Pevals.live`, `OPENAI_API_KEY`) uses OpenAI, must pass `evals.minPassRate` (default 90 %), never comes from the build cache, and writes `report.md`/`report.json` with prompt versions, tokens and cost, which makes prompt versions comparable run against run.
- No LLM-as-judge yet: deterministic checks are cheap, stable and explainable. A judge for tone/faithfulness can be added as another check type.

### 7. Delivery providers (F-20)
- **Email:** Mailpit (`axllent/mailpit:v1.34.0`) in Compose; the worker sends SMTP to `mailpit:1025`, the UI/API is on `:8025`. The smoke test checks that the approved email arrives there.
- **X (owner decision: both, simulator by default):** `docpilot.delivery.x.mode`
  - `simulator` (default): `SimulatedXApiClient` publishes nothing and labels the result everywhere: id prefix `simulated-`, `[X SIMULATOR]` logs, `communications.delivery_simulated`, `deliverySimulated` in the API, "Simulated delivery: not published to X" in the web app, `(simulated)` in the audit summary.
  - `api`: `XApiV2Client`, `POST https://api.x.com/2/tweets` signed with **OAuth 1.0a user context** (app API key/secret + the posting account's access token/secret). Chosen over OAuth 2.0 user tokens because those expire after two hours and need a refresh-token store with rotation; OAuth 1.0a tokens do not expire. Missing credentials fail at startup. Connect/read timeouts (2 s / 3 s) sit below the channel's time limiter (5 s); one attempt per call.

## Consequences
- AI output is typed, attributable (model + exact prompt) and measurable (tokens, latency, cost per call, admin page `GET /api/v1/admin/ai-usage`).
- Prompt changes become reviewable: a new folder plus an eval report instead of an edited string constant.
- Costs: more code in `libs/ai`; map-reduce multiplies calls for long documents (bounded by `max-input-tokens`); live evals cost money and are run on demand, not in CI.
- Token counts are estimates (JTokkit) for budgeting; billed tokens come from the provider's response and are what `ai_invocations` stores.
- Still open: per-user or per-tenant cost budgets, caching map results across retries, an LLM-as-judge check, real-provider email (SES/SendGrid) in Phase 8 configuration.

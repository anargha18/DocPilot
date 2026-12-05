# ADR-0007: Separate document and communication lifecycles, rich domain model, schema V8

- **Status:** Accepted (2026-12-05, Phase 3)
- **Deciders:** project owner (phase approval), implemented in Phase 3

## Context
- `documents.status` mixed two lifecycles: document processing (`UPLOADED/ANALYZING/ANALYZED`) and communication review/delivery (`PENDING_APPROVAL/APPROVED/SENT`). A document has several communications, so one status could not describe them (F-10). Every service carried `if` chains to avoid moving the document "backwards".
- Entities were anemic: public setters everywhere, transitions scattered across services (F-15).
- Communication text was a single blob; the email subject was parsed from a `Subject:` line at send time. `edited`, `edit_count` and the `EDITED` status said the same thing three ways.
- `activity_logs` had no actor, free-text details and no constraint on the action.
- `vector_store` (Spring AI's default table) had no link to documents except a JSON field: chunks of deleted documents stayed forever and re-processing could duplicate them.
- API and worker tests ran on H2 while production runs PostgreSQL (F-26).

## Decision
1. **Two state machines.**
   - Document: `UPLOADED → PROCESSING → READY | FAILED`; `FAILED → PROCESSING` (retry/replay); `PROCESSING → PROCESSING` (redelivery). `READY` is terminal: a late or duplicate `document.uploaded` event is skipped instead of pulling the document back.
   - Communication: `DRAFT → APPROVED → SENDING → SENT | FAILED`, `FAILED → SENDING` (retry), `DRAFT → REJECTED`. A user edit keeps `DRAFT` and adds a revision.
   - Generating, reviewing and delivering a communication never changes its document.
2. **Rich entities.** `Document`, `Communication`, `DocumentAnalysis` have no public setters. They are created through factories (`Document.uploaded`, `Communication.draft`) and changed through transition methods (`startProcessing`, `markReady`, `edit`, `approve`, `startSending`, `markSent`, ...). Illegal transitions throw `InvalidStateTransitionException` (HTTP 409). Missing aggregates throw `NotFoundException` (HTTP 404, part of F-18).
3. **Structured communications.** `subject` / `body` columns; every version in `communication_revisions` (revision 1 = generated, revision 2 = the single user edit). The rule "one edit" lives in `Communication.edit`. Delivery facts are columns: `approved_at`, `sent_at`, `destination`, `external_id`, `failure_reason`, `delivery_attempts`.
4. **Audit trail.** `audit_events` replaces `activity_logs`: `actor`, `entity_type/entity_id`, `action` (CHECK-constrained), `payload JSONB`, `correlation_id`, identity primary key for a stable order. A trigger rejects `UPDATE` (append-only). `AuditTrail` requires an existing transaction, like `OutboxWriter`. The actor is the authenticated user in the API and `system` in the worker (a user id once the `users` table exists, Phase 5).
5. **Chunks owned by documents.** `document_chunks` replaces `vector_store`. Spring AI `PgVectorStore` still writes it (same `id/content/metadata/embedding` columns, metadata now `JSONB`); `document_id` and `chunk_index` are **generated columns** derived from the metadata, with a foreign key (`ON DELETE CASCADE`) and `UNIQUE (document_id, chunk_index)`. The vector store library needs no customisation and the database enforces ownership and uniqueness.
6. **Smaller fixes.** `processed_events` gets the natural primary key `(consumer_name, event_id)` and is written with `INSERT ... ON CONFLICT DO NOTHING` (a duplicate no longer aborts the transaction) plus a retention purge (default 30 days). `outbox_events.published` is dropped: `published_at IS NULL` means pending. `documents.upload_timestamp` (duplicate of `created_at`) is dropped; `checksum_sha256` and `failure_reason` are added. `document_analyses.key_facts JSONB` is extracted from the raw model output.
7. **One migration, data preserved.** `V8__domain_redesign.sql` converts existing rows (status mapping, subject split, revisions, activity log → audit events, chunk numbering; orphaned chunks are dropped).
8. **Tests on PostgreSQL only.** H2 is removed. `PostgresTestDatabase` (test fixture) shares one pgvector container per JVM and creates a fresh database per Spring context, migrated by Flyway with `ddl-auto=validate`.

## Deferred (and why)
- `users` table and `owner_id` foreign keys → Phase 5 (security), where authentication is redesigned (ADR-0003).
- `ai_invocations`, model/prompt provenance on analyses → Phase 7 (AI), together with prompt versioning and token tracking.
- `REQUESTED/GENERATING` communication states → Phase 4, when generation becomes asynchronous; adding them now would add states nothing uses.
- Soft delete (`deleted_at`): no delete feature exists yet.

## Consequences
- API responses changed: documents report `READY` instead of `ANALYZED`, communications return `subject`/`body`/delivery facts instead of `generatedContent`/`editedContent`/`edited`, the activity endpoint returns audit events (`action`, `actor`, `details`). There is no released client yet (frontend is Phase 6), so no compatibility layer was added; `PATCH` still accepts the old `editedContent`/`content` field names.
- Event payloads gained a `subject` field (additive; schema version stays `1`).
- The document's state no longer tells the UI whether something was sent; the UI reads the document's communications instead.
- Interview talking point: the state machine is in the entity, the database enforces what the entity cannot (append-only audit, chunk ownership, one edit at most), and tests run on the production database engine.

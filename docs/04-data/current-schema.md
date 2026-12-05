# Database Schema

_PostgreSQL 18 + pgvector 0.8. Source of truth: Flyway migrations in `libs/persistence/src/main/resources/db/migration` (V1–V10), applied **only by the API** (F-14). Describes the schema after Phase 5 (2026-12-06). Design decisions: [ADR-0007](../adr/0007-separate-lifecycles-rich-domain-model.md), [ADR-0008](../adr/0008-async-generation-sse-modules-observation.md), [ADR-0009](../adr/0009-security-tokens-ownership-limits.md)._

## Entity relationship diagram

```mermaid
erDiagram
    users ||--o{ documents : "owns (FK)"
    users ||--o{ refresh_tokens : "sessions (FK, cascade)"
    users |o--o{ communications : "approved_by (FK)"
    documents ||--o| document_analyses : "has (1:1)"
    documents ||--o{ communications : "has (1:N)"
    documents ||--o{ document_chunks : "embedded as (FK, cascade)"
    documents ||--o{ audit_events : "audit trail (FK, cascade)"
    communications ||--|{ communication_revisions : "versions (FK, cascade)"

    users {
        uuid id PK
        varchar email "UNIQUE, stored lower-case (CHECK)"
        varchar password_hash "{bcrypt}..."
        varchar display_name
        varchar role "USER|ADMIN"
        boolean enabled
        timestamptz last_login_at
        bigint version "optimistic lock"
        timestamptz created_at
        timestamptz updated_at
    }
    refresh_tokens {
        uuid id PK
        uuid user_id FK "ON DELETE CASCADE"
        uuid family_id "one login session"
        varchar token_hash "SHA-256, UNIQUE"
        timestamptz issued_at
        timestamptz expires_at "<= session_expires_at"
        timestamptz session_expires_at "absolute session end"
        timestamptz revoked_at
        varchar revoked_reason "ROTATED|LOGOUT|REUSE_DETECTED|USER_DISABLED"
        uuid replaced_by
        bigint version "optimistic lock"
    }
    documents {
        uuid id PK
        uuid owner_id FK "NOT NULL"
        varchar filename
        varchar storage_key
        varchar content_type
        bigint file_size
        varchar checksum_sha256 "SHA-256 of the uploaded bytes"
        varchar status "UPLOADED|PROCESSING|READY|FAILED"
        text failure_reason
        bigint version "optimistic lock"
        varchar correlation_id
        timestamptz created_at
        timestamptz updated_at
    }
    document_analyses {
        uuid id PK
        uuid document_id FK "UNIQUE, ON DELETE CASCADE"
        text summary
        text extracted_context
        varchar category
        jsonb key_facts "array of strings"
        jsonb raw_extraction_json "full model output"
        timestamptz created_at
        timestamptz updated_at
    }
    communications {
        uuid id PK
        uuid document_id FK "ON DELETE CASCADE"
        varchar type "EMAIL|SOCIAL"
        varchar subject "email only"
        text body "NULL only while REQUESTED/GENERATING/GENERATION_FAILED"
        varchar tone
        varchar target_platform
        int generation_attempts
        varchar status "REQUESTED|GENERATING|GENERATION_FAILED|DRAFT|APPROVED|REJECTED|SENDING|SENT|FAILED"
        int edit_count "0..1 (CHECK)"
        timestamptz approved_at
        uuid approved_by FK "NULL before Phase 5"
        timestamptz sent_at
        varchar destination
        varchar external_id "provider message/post id"
        text failure_reason
        int delivery_attempts
        bigint version "optimistic lock"
        varchar correlation_id
        timestamptz created_at
        timestamptz updated_at
    }
    communication_revisions {
        uuid id PK
        uuid communication_id FK "ON DELETE CASCADE"
        int revision_number "UNIQUE per communication"
        varchar source "GENERATED|USER_EDIT"
        varchar subject
        text body
        timestamptz created_at
    }
    audit_events {
        bigint id PK "identity: stable order"
        uuid document_id FK "ON DELETE CASCADE"
        varchar entity_type "DOCUMENT|COMMUNICATION"
        uuid entity_id
        varchar action "CHECK: 11 actions"
        varchar actor "email at the time, or system"
        uuid actor_id "user id; NULL = system; no FK"
        text summary
        jsonb payload
        varchar correlation_id
        timestamptz occurred_at
    }
    document_chunks {
        uuid id PK
        text content
        jsonb metadata "documentId, chunkIndex, filename"
        vector embedding "1536 dims, HNSW cosine"
        uuid document_id FK "GENERATED from metadata, ON DELETE CASCADE"
        int chunk_index "GENERATED from metadata"
        timestamptz created_at
    }
    outbox_events {
        uuid id PK "= event id (app-assigned)"
        varchar aggregate_type
        varchar aggregate_id
        varchar event_type "= Kafka topic"
        jsonb payload
        timestamptz published_at "NULL = pending"
        int attempts
        text last_error
        varchar correlation_id
        varchar trace_parent "W3C context of the producing span"
        timestamptz created_at
    }
    processed_events {
        varchar consumer_name PK
        varchar event_id PK
        timestamptz processed_at
    }
```

`outbox_events` and `processed_events` are infrastructure tables without foreign keys. `audit_events.actor_id` has no foreign key on purpose: the audit trail outlives accounts.

## Lifecycles

```mermaid
stateDiagram-v2
    state "Document" as D {
        [*] --> UPLOADED
        UPLOADED --> PROCESSING
        PROCESSING --> PROCESSING: redelivery
        PROCESSING --> READY
        PROCESSING --> FAILED
        UPLOADED --> FAILED
        FAILED --> PROCESSING: retry / DLQ replay
        READY --> [*]
    }
    state "Communication" as C {
        [*] --> REQUESTED: POST (202)
        REQUESTED --> GENERATING: worker
        GENERATING --> GENERATING: redelivery
        GENERATING --> GENERATION_FAILED
        GENERATION_FAILED --> GENERATING: Kafka retry
        GENERATION_FAILED --> REQUESTED: user retry
        GENERATING --> DRAFT: generated (revision 1)
        DRAFT --> DRAFT: one edit (revision 2)
        DRAFT --> APPROVED
        DRAFT --> REJECTED
        APPROVED --> SENDING
        FAILED --> SENDING: retry
        SENDING --> SENT
        SENDING --> FAILED
    }
```

The transitions are enforced by `Document` and `Communication` (`InvalidStateTransitionException`, HTTP 409) and the allowed values by CHECK constraints.

## Database-enforced rules
- `audit_events` is append-only: trigger `trg_audit_events_append_only` rejects every `UPDATE`.
- `document_chunks`: `document_id` / `chunk_index` are generated from the metadata Spring AI writes; FK to `documents` and `UNIQUE (document_id, chunk_index)` make orphaned or duplicated chunks impossible.
- `communications.edit_count BETWEEN 0 AND 1`; `communication_revisions (communication_id, revision_number)` unique.
- `communications.body` may be NULL only while the text is not generated yet (`chk_communication_body`).
- `processed_events` primary key `(consumer_name, event_id)`; claims use `INSERT ... ON CONFLICT DO NOTHING`.
- `users.email` is unique and must equal `lower(btrim(email))`, so uniqueness is case-insensitive.
- `refresh_tokens`: `expires_at <= session_expires_at`; `revoked_at` and `revoked_reason` are set together.

## Migrations

| Version | Purpose |
|---|---|
| V1 | Extensions (`uuid-ossp`, `pgcrypto`), `documents`, `document_analyses`, `communications`, `activity_logs`, `outbox_events` |
| V2 | `processed_events` (idempotent consumers) |
| V3 | `vector` extension + `vector_store` with HNSW index (Spring AI PgVectorStore layout) |
| V4 | `communications.edit_count`, `communications.edited` |
| V5 | `version` columns for optimistic locking on `documents`, `communications` |
| V6 | `correlation_id` / `trace_parent` columns + indexes |
| V7 | Outbox relay bookkeeping (`published_at`, `attempts`, `last_error`), partial indexes; `SENDING` communication status |
| V8 | Phase 3 redesign: separate lifecycles, `checksum_sha256`/`failure_reason`, `key_facts`, structured communications + `communication_revisions`, `audit_events` (replaces `activity_logs`), `document_chunks` (replaces `vector_store`), composite key for `processed_events`, outbox `published` flag dropped. Existing rows are converted. |
| V9 | Phase 4: asynchronous generation (`REQUESTED/GENERATING/GENERATION_FAILED`, nullable `body` with CHECK, `tone`, `target_platform`, `generation_attempts`), `COMMUNICATION_REQUESTED` audit action, `documents.trace_parent` dropped (trace context travels with outbox rows), unpublished outbox rows moved to the renamed topics. |
| V10 | Phase 5: `users`, `refresh_tokens`, `documents.owner_id` (NOT NULL FK; existing documents go to a disabled placeholder account `legacy-owner@docpilot.invalid`, created only if documents exist), `communications.approved_by`, `audit_events.actor_id`, `actor` widened to 320. `documents(created_at)` index replaced by `(owner_id, created_at DESC)`. |

## Indexes
- `documents(status)`, `documents(owner_id, created_at DESC)` (per-owner lists), `documents(correlation_id)`
- `users` unique `email`; `refresh_tokens` unique `token_hash`, `(family_id)`, `(user_id)`, `(session_expires_at)` (purge)
- `communications(document_id, type)`, `communications(status)`, `communications(correlation_id)`
- `audit_events(document_id, id)`, `audit_events(entity_type, entity_id, id)`
- `document_chunks` HNSW on `embedding vector_cosine_ops`; unique `(document_id, chunk_index)` also serves lookups by document
- `outbox_events(created_at) WHERE published_at IS NULL` (relay), `outbox_events(published_at) WHERE published_at IS NOT NULL` (retention), `outbox_events(aggregate_type, aggregate_id)`, `outbox_events(correlation_id)`
- `processed_events(processed_at)` (retention purge)

## Retention
- Published outbox rows: `docpilot.outbox.retention` (default 7 days).
- Processed-event markers: `docpilot.idempotency.retention` (default 30 days, longer than Kafka's default 7-day log retention).
- Refresh tokens: rows whose session ended are deleted daily (`docpilot.security.refresh-token.purge-cron`).

## Rules
- Never edit an applied migration; add a new `V<n>__*.sql`.
- Hibernate runs with `ddl-auto: validate`, so entity changes must ship with a migration.
- Tests run on PostgreSQL only (`PostgresTestDatabase`, fresh database per Spring context); there is no H2 profile. Test profiles enable Flyway; the worker's production config does not.

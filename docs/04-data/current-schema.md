# Database Schema

_PostgreSQL 18 + pgvector 0.8. Source of truth: Flyway migrations in `docpilot-common/src/main/resources/db/migration` (V1–V8). Describes the schema after Phase 3 (2026-12-05). Design decisions: [ADR-0007](../adr/0007-separate-lifecycles-rich-domain-model.md)._

## Entity relationship diagram

```mermaid
erDiagram
    documents ||--o| document_analyses : "has (1:1)"
    documents ||--o{ communications : "has (1:N)"
    documents ||--o{ document_chunks : "embedded as (FK, cascade)"
    documents ||--o{ audit_events : "audit trail (FK, cascade)"
    communications ||--|{ communication_revisions : "versions (FK, cascade)"

    documents {
        uuid id PK
        varchar filename
        varchar storage_key
        varchar content_type
        bigint file_size
        varchar checksum_sha256 "SHA-256 of the uploaded bytes"
        varchar status "UPLOADED|PROCESSING|READY|FAILED"
        text failure_reason
        bigint version "optimistic lock"
        varchar correlation_id
        varchar trace_parent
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
        text body
        varchar status "DRAFT|APPROVED|REJECTED|SENDING|SENT|FAILED"
        int edit_count "0..1 (CHECK)"
        timestamptz approved_at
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
        varchar action "CHECK: 10 actions"
        varchar actor "username or system"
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
        varchar trace_parent
        timestamptz created_at
    }
    processed_events {
        varchar consumer_name PK
        varchar event_id PK
        timestamptz processed_at
    }
```

`outbox_events` and `processed_events` are infrastructure tables without foreign keys.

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
        [*] --> DRAFT: generated (revision 1)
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
- `processed_events` primary key `(consumer_name, event_id)`; claims use `INSERT ... ON CONFLICT DO NOTHING`.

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

## Indexes
- `documents(status)`, `documents(created_at DESC)`, `documents(correlation_id)`
- `communications(document_id, type)`, `communications(status)`, `communications(correlation_id)`
- `audit_events(document_id, id)`, `audit_events(entity_type, entity_id, id)`
- `document_chunks` HNSW on `embedding vector_cosine_ops`; unique `(document_id, chunk_index)` also serves lookups by document
- `outbox_events(created_at) WHERE published_at IS NULL` (relay), `outbox_events(published_at) WHERE published_at IS NOT NULL` (retention), `outbox_events(aggregate_type, aggregate_id)`, `outbox_events(correlation_id)`
- `processed_events(processed_at)` (retention purge)

## Retention
- Published outbox rows: `docpilot.outbox.retention` (default 7 days).
- Processed-event markers: `docpilot.idempotency.retention` (default 30 days, longer than Kafka's default 7-day log retention).

## Rules
- Never edit an applied migration; add a new `V<n>__*.sql`.
- Hibernate runs with `ddl-auto: validate`, so entity changes must ship with a migration.
- Tests run on PostgreSQL only (`PostgresTestDatabase`, fresh database per Spring context); there is no H2 profile.

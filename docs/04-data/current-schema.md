# Database Schema (as-is)

_PostgreSQL 18 + pgvector 0.8. Source of truth: Flyway migrations in `docpilot-common/src/main/resources/db/migration` (V1–V7). Describes the schema as of Phase 2 (2026-11-29). Planned redesign: see the database section of the [architecture review](../review/2026-11-22-architecture-review.md#database-findings-to-be-addressed-in-phase-3)._

## Entity relationship diagram

```mermaid
erDiagram
    documents ||--o| document_analyses : "has (1:1)"
    documents ||--o{ communications : "has (1:N)"
    documents ||--o{ activity_logs : "audit trail"

    documents {
        uuid id PK
        varchar filename
        varchar storage_key
        varchar content_type
        bigint file_size
        timestamptz upload_timestamp
        varchar status "UPLOADED|ANALYZING|ANALYZED|GENERATING|PENDING_APPROVAL|APPROVED|SENT|FAILED"
        bigint version "optimistic lock (V5)"
        varchar correlation_id "V6"
        varchar trace_parent "V6"
        timestamptz created_at
        timestamptz updated_at
    }
    document_analyses {
        uuid id PK
        uuid document_id FK "UNIQUE, ON DELETE CASCADE"
        text summary
        text extracted_context
        varchar category
        jsonb raw_extraction_json
        timestamptz created_at
        timestamptz updated_at
    }
    communications {
        uuid id PK
        uuid document_id FK "ON DELETE CASCADE"
        varchar type "EMAIL|SOCIAL"
        text generated_content
        text edited_content
        varchar status "DRAFT|EDITED|APPROVED|REJECTED|SENDING|SENT|FAILED"
        int edit_count "V4"
        boolean edited "V4"
        bigint version "optimistic lock (V5)"
        varchar correlation_id "V6"
        timestamptz created_at
        timestamptz updated_at
    }
    activity_logs {
        uuid id PK
        uuid document_id FK "ON DELETE CASCADE"
        varchar action_type
        timestamptz timestamp
        text details
        timestamptz created_at
    }
    outbox_events {
        uuid id PK "= event id (app-assigned)"
        varchar aggregate_type
        varchar aggregate_id
        varchar event_type "= Kafka topic"
        jsonb payload
        boolean published
        timestamptz published_at "V7"
        int attempts "V7"
        text last_error "V7"
        varchar correlation_id "V6"
        varchar trace_parent "V6"
        timestamptz created_at
    }
    processed_events {
        uuid id PK
        varchar event_id "UNIQUE(event_id, consumer_name)"
        varchar consumer_name
        varchar payload_hash
        timestamptz processed_at
    }
    vector_store {
        uuid id PK
        text content
        json metadata "documentId, filename"
        vector embedding "1536 dims, HNSW cosine"
    }
```

`outbox_events`, `processed_events` and `vector_store` have no foreign keys. `vector_store` links to documents only through `metadata->>'documentId'`.

## Migrations

| Version | Purpose |
|---|---|
| V1 | Extensions (`uuid-ossp`, `pgcrypto`), `documents`, `document_analyses`, `communications`, `activity_logs`, `outbox_events` |
| V2 | `processed_events` (idempotent consumers) |
| V3 | `vector` extension + `vector_store` with HNSW index (Spring AI PgVectorStore layout) |
| V4 | `communications.edit_count`, `communications.edited` |
| V5 | `version` columns for optimistic locking on `documents`, `communications` |
| V6 | `correlation_id` / `trace_parent` columns + indexes |
| V7 | Outbox relay bookkeeping (`published_at`, `attempts`, `last_error`), partial indexes for pending / published rows; `SENDING` communication status |

## Indexes
- `documents(status)`, `documents(upload_timestamp DESC)`, `documents(correlation_id)`
- `document_analyses(document_id)` (redundant with its UNIQUE constraint)
- `communications(document_id)`, `communications(document_id, type)`, `communications(status)`, `communications(correlation_id)`
- `activity_logs(document_id, timestamp)`
- `outbox_events(created_at) WHERE published = false` (relay), `outbox_events(published_at) WHERE published = true` (retention cleanup), `outbox_events(aggregate_type, aggregate_id)`, `outbox_events(correlation_id)`
- `processed_events(consumer_name, event_id)` (redundant with its UNIQUE constraint)
- `vector_store` HNSW on `embedding vector_cosine_ops`

## Rules
- Never edit an applied migration; add a new `V<n>__*.sql`.
- Hibernate runs with `ddl-auto: validate`, so entity changes must ship with a migration.

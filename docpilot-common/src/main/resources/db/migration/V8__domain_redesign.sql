-- DocPilot V8 (Phase 3): domain + database redesign
-- * documents: document-only lifecycle UPLOADED -> PROCESSING -> READY | FAILED (communication states moved out, F-10/F-15)
-- * communications: structured subject/body, delivery facts, revisions table, lifecycle DRAFT -> APPROVED -> SENDING -> SENT | FAILED
-- * audit_events replaces activity_logs (actor, entity, structured payload, append-only)
-- * document_chunks replaces vector_store (JSONB metadata, FK to documents, one row per (document, chunk_index))
-- * processed_events: composite primary key; outbox_events: published_at replaces the boolean flag
-- Existing rows are migrated, not dropped.

-- ---------------------------------------------------------------------------------------------------------------
-- documents
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE documents ADD COLUMN checksum_sha256 VARCHAR(64);
ALTER TABLE documents ADD COLUMN failure_reason TEXT;

ALTER TABLE documents DROP CONSTRAINT chk_document_status;
UPDATE documents d SET status = CASE
    WHEN d.status = 'UPLOADED' THEN 'UPLOADED'
    WHEN d.status = 'ANALYZING' THEN 'PROCESSING'
    -- Before Phase 2 a failed generation also marked the document FAILED; it is usable if it has an analysis
    WHEN d.status = 'FAILED' AND NOT EXISTS (SELECT 1 FROM document_analyses a WHERE a.document_id = d.id) THEN 'FAILED'
    ELSE 'READY'
END;
ALTER TABLE documents ADD CONSTRAINT chk_document_status
    CHECK (status IN ('UPLOADED', 'PROCESSING', 'READY', 'FAILED'));

-- upload_timestamp duplicated created_at
DROP INDEX IF EXISTS idx_documents_upload_timestamp;
ALTER TABLE documents DROP COLUMN upload_timestamp;
CREATE INDEX idx_documents_created_at ON documents (created_at DESC);

-- ---------------------------------------------------------------------------------------------------------------
-- document_analyses
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE document_analyses ADD COLUMN key_facts JSONB NOT NULL DEFAULT '[]'::jsonb;
UPDATE document_analyses
SET key_facts = raw_extraction_json -> 'keyFacts'
WHERE jsonb_typeof(raw_extraction_json -> 'keyFacts') = 'array';
-- Redundant with the UNIQUE constraint on document_id
DROP INDEX IF EXISTS idx_document_analyses_document_id;

-- ---------------------------------------------------------------------------------------------------------------
-- communications + communication_revisions
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE communications ADD COLUMN subject VARCHAR(998);
ALTER TABLE communications ADD COLUMN body TEXT;
ALTER TABLE communications ADD COLUMN approved_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE communications ADD COLUMN sent_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE communications ADD COLUMN destination VARCHAR(320);
ALTER TABLE communications ADD COLUMN external_id VARCHAR(255);
ALTER TABLE communications ADD COLUMN failure_reason TEXT;
ALTER TABLE communications ADD COLUMN delivery_attempts INT NOT NULL DEFAULT 0;

CREATE TABLE communication_revisions (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    communication_id UUID NOT NULL REFERENCES communications (id) ON DELETE CASCADE,
    revision_number  INT  NOT NULL,
    source           VARCHAR(20) NOT NULL,
    subject          VARCHAR(998),
    body             TEXT NOT NULL,
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_communication_revisions_number UNIQUE (communication_id, revision_number),
    CONSTRAINT chk_communication_revisions_source CHECK (source IN ('GENERATED', 'USER_EDIT')),
    CONSTRAINT chk_communication_revisions_number CHECK (revision_number >= 1)
);

-- Revision 1: the generated text. Email subjects used to be embedded as a "Subject:" line; split them out.
INSERT INTO communication_revisions (communication_id, revision_number, source, subject, body, created_at)
SELECT c.id, 1, 'GENERATED',
       CASE WHEN c.type = 'EMAIL' THEN substring(c.generated_content FROM '(?n)^[ \t]*Subject:[ \t]*(.*?)[ \t]*$') END,
       CASE WHEN c.type = 'EMAIL'
            THEN btrim(regexp_replace(COALESCE(c.generated_content, ''), '(?n)^[ \t]*Subject:.*$\n?', ''), E' \t\r\n')
            ELSE COALESCE(c.generated_content, '') END,
       c.created_at
FROM communications c;

-- Revision 2: the single user edit, if any
INSERT INTO communication_revisions (communication_id, revision_number, source, subject, body, created_at)
SELECT c.id, 2, 'USER_EDIT',
       CASE WHEN c.type = 'EMAIL' THEN
           COALESCE(substring(c.edited_content FROM '(?n)^[ \t]*Subject:[ \t]*(.*?)[ \t]*$'),
                    substring(c.generated_content FROM '(?n)^[ \t]*Subject:[ \t]*(.*?)[ \t]*$')) END,
       CASE WHEN c.type = 'EMAIL'
            THEN btrim(regexp_replace(c.edited_content, '(?n)^[ \t]*Subject:.*$\n?', ''), E' \t\r\n')
            ELSE c.edited_content END,
       c.updated_at
FROM communications c
WHERE c.edited_content IS NOT NULL AND btrim(c.edited_content) <> '';

-- Current content = latest revision
UPDATE communications c
SET subject = r.subject, body = r.body
FROM communication_revisions r
WHERE r.communication_id = c.id
  AND r.revision_number = (SELECT max(r2.revision_number) FROM communication_revisions r2 WHERE r2.communication_id = c.id);
ALTER TABLE communications ALTER COLUMN body SET NOT NULL;

UPDATE communications SET edit_count = (
    SELECT count(*) FROM communication_revisions r WHERE r.communication_id = communications.id AND r.source = 'USER_EDIT');

-- Lifecycle: EDITED is not a state (edits are revisions); remember delivery facts we can infer
ALTER TABLE communications DROP CONSTRAINT chk_communication_status;
UPDATE communications SET status = 'DRAFT' WHERE status = 'EDITED';
UPDATE communications SET sent_at = updated_at WHERE status = 'SENT';
UPDATE communications SET approved_at = updated_at WHERE status IN ('APPROVED', 'SENDING', 'SENT', 'FAILED');
ALTER TABLE communications ADD CONSTRAINT chk_communication_status
    CHECK (status IN ('DRAFT', 'APPROVED', 'REJECTED', 'SENDING', 'SENT', 'FAILED'));
ALTER TABLE communications ADD CONSTRAINT chk_communication_edit_count CHECK (edit_count BETWEEN 0 AND 1);

ALTER TABLE communications DROP COLUMN generated_content;
ALTER TABLE communications DROP COLUMN edited_content;
ALTER TABLE communications DROP COLUMN edited;

-- (document_id) alone is covered by (document_id, type)
DROP INDEX IF EXISTS idx_communications_document_id;

-- ---------------------------------------------------------------------------------------------------------------
-- audit_events (replaces activity_logs)
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE audit_events (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id    UUID NOT NULL REFERENCES documents (id) ON DELETE CASCADE,
    entity_type    VARCHAR(20)  NOT NULL,
    entity_id      UUID         NOT NULL,
    action         VARCHAR(50)  NOT NULL,
    actor          VARCHAR(100) NOT NULL,
    summary        TEXT,
    payload        JSONB        NOT NULL DEFAULT '{}'::jsonb,
    correlation_id VARCHAR(255),
    occurred_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_audit_events_entity_type CHECK (entity_type IN ('DOCUMENT', 'COMMUNICATION')),
    CONSTRAINT chk_audit_events_action CHECK (action IN (
        'DOCUMENT_UPLOADED', 'DOCUMENT_ANALYZED', 'DOCUMENT_ANALYSIS_FAILED',
        'COMMUNICATION_GENERATED', 'COMMUNICATION_GENERATION_FAILED', 'COMMUNICATION_EDITED',
        'COMMUNICATION_APPROVED', 'COMMUNICATION_REJECTED', 'COMMUNICATION_SENT', 'COMMUNICATION_DELIVERY_FAILED'
    ))
);
CREATE INDEX idx_audit_events_document ON audit_events (document_id, id);
CREATE INDEX idx_audit_events_entity ON audit_events (entity_type, entity_id, id);

-- Copy the old activity log. Communication ids only exist inside the free-text details ("id: <uuid>").
INSERT INTO audit_events (document_id, entity_type, entity_id, action, actor, summary, payload, occurred_at)
SELECT l.document_id,
       CASE WHEN m.comm_id IS NOT NULL THEN 'COMMUNICATION' ELSE 'DOCUMENT' END,
       COALESCE(m.comm_id, l.document_id),
       m.action,
       'system',
       l.details,
       jsonb_build_object('migratedFrom', 'activity_logs', 'legacyActionType', l.action_type),
       l.timestamp
FROM activity_logs l
CROSS JOIN LATERAL (
    SELECT CAST(substring(l.details FROM 'id: ([0-9a-fA-F-]{36})') AS UUID) AS comm_id,
           CASE l.action_type
               WHEN 'DOCUMENT_UPLOADED' THEN 'DOCUMENT_UPLOADED'
               WHEN 'DOCUMENT_ANALYZED' THEN 'DOCUMENT_ANALYZED'
               WHEN 'CONTENT_GENERATED' THEN 'COMMUNICATION_GENERATED'
               WHEN 'CONTENT_EDITED'    THEN 'COMMUNICATION_EDITED'
               WHEN 'CONTENT_APPROVED'  THEN 'COMMUNICATION_APPROVED'
               WHEN 'CONTENT_REJECTED'  THEN 'COMMUNICATION_REJECTED'
               WHEN 'EMAIL_SENT'        THEN 'COMMUNICATION_SENT'
               WHEN 'SOCIAL_SENT'       THEN 'COMMUNICATION_SENT'
               WHEN 'FAILED' THEN CASE
                   WHEN l.details ILIKE 'Document analysis failed%' THEN 'DOCUMENT_ANALYSIS_FAILED'
                   WHEN l.details ILIKE 'Content generation failed%' THEN 'COMMUNICATION_GENERATION_FAILED'
                   WHEN l.details ILIKE '%delivery failed%' THEN 'COMMUNICATION_DELIVERY_FAILED'
                   ELSE 'DOCUMENT_ANALYSIS_FAILED' END
           END AS action
) m
WHERE m.action IS NOT NULL -- EMAIL_SELECTED / SOCIAL_SELECTED duplicated COMMUNICATION_GENERATED
ORDER BY l.timestamp, l.created_at;

-- Append-only: the application never updates an audit event (deletes only happen through the document cascade)
CREATE FUNCTION audit_events_reject_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only (attempted UPDATE of id %)', OLD.id;
END;
$$;
CREATE TRIGGER trg_audit_events_append_only BEFORE UPDATE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION audit_events_reject_update();

DROP TABLE activity_logs;

-- ---------------------------------------------------------------------------------------------------------------
-- document_chunks (replaces vector_store; still written by Spring AI PgVectorStore)
-- document_id and chunk_index are derived from the metadata PgVectorStore writes, so the store needs no changes
-- while the database enforces ownership (FK, cascade delete) and uniqueness (no duplicate chunks on reprocessing).
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE document_chunks (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    content     TEXT  NOT NULL,
    metadata    JSONB NOT NULL,
    embedding   vector(1536) NOT NULL,
    document_id UUID GENERATED ALWAYS AS (CAST(metadata ->> 'documentId' AS UUID)) STORED NOT NULL,
    chunk_index INT  GENERATED ALWAYS AS (CAST(metadata ->> 'chunkIndex' AS INT)) STORED NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_document_chunks_document FOREIGN KEY (document_id) REFERENCES documents (id) ON DELETE CASCADE,
    CONSTRAINT uq_document_chunks_index UNIQUE (document_id, chunk_index),
    CONSTRAINT chk_document_chunks_index CHECK (chunk_index >= 0)
);
CREATE INDEX idx_document_chunks_embedding_hnsw ON document_chunks USING hnsw (embedding vector_cosine_ops);

-- Keep existing chunks of existing documents (orphans are dropped); number them per document
INSERT INTO document_chunks (id, content, metadata, embedding)
SELECT v.id,
       COALESCE(v.content, ''),
       jsonb_set(v.metadata::jsonb, '{chunkIndex}',
                 to_jsonb(row_number() OVER (PARTITION BY v.metadata ->> 'documentId' ORDER BY v.id) - 1)),
       v.embedding
FROM vector_store v
WHERE v.embedding IS NOT NULL
  AND v.metadata ->> 'documentId' ~ '^[0-9a-fA-F-]{36}$'
  AND EXISTS (SELECT 1 FROM documents d WHERE d.id = CAST(v.metadata ->> 'documentId' AS UUID));

DROP TABLE vector_store;

-- ---------------------------------------------------------------------------------------------------------------
-- processed_events: natural composite key, retention cleanup by processed_at
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE processed_events DROP CONSTRAINT uq_processed_events_event_consumer;
DROP INDEX IF EXISTS idx_processed_events_consumer_event;
ALTER TABLE processed_events DROP CONSTRAINT processed_events_pkey;
ALTER TABLE processed_events DROP COLUMN id;
ALTER TABLE processed_events DROP COLUMN payload_hash;
ALTER TABLE processed_events ADD CONSTRAINT processed_events_pkey PRIMARY KEY (consumer_name, event_id);
CREATE INDEX idx_processed_events_processed_at ON processed_events (processed_at);

-- ---------------------------------------------------------------------------------------------------------------
-- outbox_events: published_at IS NULL means pending (V7 already back-filled published_at)
-- ---------------------------------------------------------------------------------------------------------------
UPDATE outbox_events SET published_at = COALESCE(published_at, created_at) WHERE published = TRUE;
DROP INDEX IF EXISTS idx_outbox_events_pending;
DROP INDEX IF EXISTS idx_outbox_events_published_at;
ALTER TABLE outbox_events DROP COLUMN published;
CREATE INDEX idx_outbox_events_pending ON outbox_events (created_at) WHERE published_at IS NULL;
CREATE INDEX idx_outbox_events_published_at ON outbox_events (published_at) WHERE published_at IS NOT NULL;

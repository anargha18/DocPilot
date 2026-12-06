-- DocPilot V11 (Phase 7): AI provenance, per-call usage and cost, citations, simulated deliveries (ADR-0011, F-19, F-20)

-- ---------------------------------------------------------------------------------------------------------------
-- ai_invocations: one row per model call (success or failure). Model, prompt version, tokens, latency, cost.
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE ai_invocations (
    id               UUID PRIMARY KEY,
    operation        VARCHAR(40)  NOT NULL,
    model            VARCHAR(100),
    -- "<prompt id>.<version>@<first 12 hex of the template SHA-256>"
    prompt_version   VARCHAR(120) NOT NULL,
    document_id      UUID REFERENCES documents (id) ON DELETE CASCADE,
    communication_id UUID REFERENCES communications (id) ON DELETE CASCADE,
    outcome          VARCHAR(20)  NOT NULL,
    tokens_in        INTEGER,
    tokens_out       INTEGER,
    latency_ms       BIGINT       NOT NULL,
    -- NULL when no price is configured for the model
    cost_usd         NUMERIC(12, 6),
    error            TEXT,
    correlation_id   VARCHAR(255),
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_ai_invocations_operation CHECK (operation IN
        ('ANALYSIS', 'ANALYSIS_SECTION', 'ANALYSIS_MERGE', 'EMAIL_GENERATION', 'SOCIAL_GENERATION')),
    CONSTRAINT chk_ai_invocations_outcome CHECK (outcome IN ('SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_ai_invocations_tokens CHECK (
        (tokens_in IS NULL OR tokens_in >= 0) AND (tokens_out IS NULL OR tokens_out >= 0) AND latency_ms >= 0)
);
CREATE INDEX idx_ai_invocations_created_at ON ai_invocations (created_at);
CREATE INDEX idx_ai_invocations_document ON ai_invocations (document_id);
CREATE INDEX idx_ai_invocations_communication ON ai_invocations (communication_id);

-- ---------------------------------------------------------------------------------------------------------------
-- document_analyses: which model and prompt produced the analysis, how it was produced, and what it cost
-- (totals over all calls of the successful attempt)
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE document_analyses
    ADD COLUMN model          VARCHAR(100),
    ADD COLUMN prompt_version VARCHAR(120),
    ADD COLUMN strategy       VARCHAR(20),
    ADD COLUMN section_count  INTEGER,
    ADD COLUMN tokens_in      INTEGER,
    ADD COLUMN tokens_out     INTEGER,
    ADD COLUMN latency_ms     BIGINT,
    ADD COLUMN cost_usd       NUMERIC(12, 6),
    ADD CONSTRAINT chk_document_analyses_strategy CHECK (strategy IS NULL OR strategy IN ('SINGLE_PASS', 'MAP_REDUCE'));

-- ---------------------------------------------------------------------------------------------------------------
-- communications: provenance and citations of the generated text; simulated deliveries are labelled
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE communications
    ADD COLUMN model              VARCHAR(100),
    ADD COLUMN prompt_version     VARCHAR(120),
    -- [{"sourceId":"S3","chunkIndex":2,"quote":"...","verified":true}] for the generated revision
    ADD COLUMN citations          JSONB   NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN delivery_simulated BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT chk_communications_citations CHECK (jsonb_typeof(citations) = 'array');

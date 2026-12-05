-- DocPilot V10 (Phase 5): users, refresh tokens, document ownership (ADR-0003, ADR-0009, finding F-11)

-- ---------------------------------------------------------------------------------------------------------------
-- users: own accounts instead of in-memory users with a shared password
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE users (
    id            UUID PRIMARY KEY,
    email         VARCHAR(320) NOT NULL,
    -- Spring Security DelegatingPasswordEncoder format: {bcrypt}$2a$...
    password_hash VARCHAR(255) NOT NULL,
    display_name  VARCHAR(100),
    role          VARCHAR(20)  NOT NULL,
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    last_login_at TIMESTAMP WITH TIME ZONE,
    version       BIGINT       NOT NULL DEFAULT 0,
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_users_email UNIQUE (email),
    -- Emails are stored normalised, so the unique constraint is case-insensitive
    CONSTRAINT chk_users_email_normalised CHECK (email = lower(btrim(email))),
    CONSTRAINT chk_users_role CHECK (role IN ('USER', 'ADMIN'))
);

-- ---------------------------------------------------------------------------------------------------------------
-- refresh_tokens: opaque tokens, stored only as SHA-256 hashes; rotated on every use.
-- A family is one login session: reusing a rotated token revokes the whole family (theft detection).
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE refresh_tokens (
    id                 UUID PRIMARY KEY,
    user_id            UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    family_id          UUID        NOT NULL,
    token_hash         VARCHAR(64) NOT NULL,
    issued_at          TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at         TIMESTAMP WITH TIME ZONE NOT NULL,
    -- Absolute end of the login session; rotation never extends a token past it
    session_expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at         TIMESTAMP WITH TIME ZONE,
    revoked_reason     VARCHAR(30),
    replaced_by        UUID,
    version            BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT chk_refresh_tokens_expiry CHECK (expires_at <= session_expires_at),
    CONSTRAINT chk_refresh_tokens_revocation CHECK (
        (revoked_at IS NULL AND revoked_reason IS NULL)
        OR (revoked_at IS NOT NULL AND revoked_reason IN ('ROTATED', 'LOGOUT', 'REUSE_DETECTED', 'USER_DISABLED'))
    )
);
CREATE INDEX idx_refresh_tokens_family ON refresh_tokens (family_id);
CREATE INDEX idx_refresh_tokens_user ON refresh_tokens (user_id);
CREATE INDEX idx_refresh_tokens_session_expiry ON refresh_tokens (session_expires_at);

-- ---------------------------------------------------------------------------------------------------------------
-- documents.owner_id: every read and write is checked against the caller (object-level authorization)
-- ---------------------------------------------------------------------------------------------------------------
-- Documents uploaded before accounts existed belong to a disabled placeholder account that cannot log in
-- (the password hash matches nothing). It is only created when such documents exist.
INSERT INTO users (id, email, password_hash, display_name, role, enabled)
SELECT '00000000-0000-0000-0000-00000000000a', 'legacy-owner@docpilot.invalid', '{bcrypt}!login-disabled',
       'Documents uploaded before Phase 5', 'USER', FALSE
WHERE EXISTS (SELECT 1 FROM documents);

ALTER TABLE documents ADD COLUMN owner_id UUID;
UPDATE documents SET owner_id = '00000000-0000-0000-0000-00000000000a' WHERE owner_id IS NULL;
ALTER TABLE documents ALTER COLUMN owner_id SET NOT NULL;
ALTER TABLE documents ADD CONSTRAINT fk_documents_owner FOREIGN KEY (owner_id) REFERENCES users (id);

-- Lists are per owner now; this index replaces the global created_at index
DROP INDEX IF EXISTS idx_documents_created_at;
CREATE INDEX idx_documents_owner_created ON documents (owner_id, created_at DESC);

-- ---------------------------------------------------------------------------------------------------------------
-- Who approved a communication (null for approvals before Phase 5)
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE communications ADD COLUMN approved_by UUID REFERENCES users (id);

-- ---------------------------------------------------------------------------------------------------------------
-- audit_events.actor_id: the acting user's id (null = system). No foreign key on purpose: the audit trail must
-- outlive any account. "actor" keeps the human-readable name (the email) as it was at the time.
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE audit_events ADD COLUMN actor_id UUID;
-- Room for an email address (users.email)
ALTER TABLE audit_events ALTER COLUMN actor TYPE VARCHAR(320);

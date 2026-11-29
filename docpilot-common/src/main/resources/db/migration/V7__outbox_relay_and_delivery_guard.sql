-- DocPilot V7 (Phase 2): reliable outbox relay + delivery guard
-- F-08: relay bookkeeping (when published, attempts, last error), index for pending rows, retention cleanup
ALTER TABLE outbox_events ADD COLUMN IF NOT EXISTS published_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE outbox_events ADD COLUMN IF NOT EXISTS attempts INT NOT NULL DEFAULT 0;
ALTER TABLE outbox_events ADD COLUMN IF NOT EXISTS last_error TEXT;

UPDATE outbox_events SET published_at = created_at WHERE published = TRUE AND published_at IS NULL;

DROP INDEX IF EXISTS idx_outbox_events_published_created;
-- The relay only ever reads unpublished rows: keep that index small with a partial index
CREATE INDEX IF NOT EXISTS idx_outbox_events_pending ON outbox_events (created_at) WHERE published = FALSE;
-- Retention cleanup deletes published rows by age
CREATE INDEX IF NOT EXISTS idx_outbox_events_published_at ON outbox_events (published_at) WHERE published = TRUE;

-- F-07: SENDING marks a communication whose external send is in progress, so a duplicate or concurrent
-- delivery of the same approval cannot send it twice
ALTER TABLE communications DROP CONSTRAINT IF EXISTS chk_communication_status;
ALTER TABLE communications ADD CONSTRAINT chk_communication_status CHECK (status IN (
    'DRAFT', 'EDITED', 'APPROVED', 'REJECTED', 'SENDING', 'SENT', 'FAILED'
));

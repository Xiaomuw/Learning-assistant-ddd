ALTER TABLE mastery_learning_events
    ADD COLUMN IF NOT EXISTS mastery_evaluation_requested_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS ix_mastery_learning_events_pending_evaluation
    ON mastery_learning_events (created_at ASC)
    WHERE mastery_evaluation_requested_at IS NULL;

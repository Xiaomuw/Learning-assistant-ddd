CREATE TABLE IF NOT EXISTS practice_packs (
    id VARCHAR(100) PRIMARY KEY,
    user_id VARCHAR(100) NOT NULL,
    session_id VARCHAR(100) NOT NULL DEFAULT '',
    subject_id VARCHAR(100) NOT NULL,
    request_text TEXT NOT NULL DEFAULT '',
    client_request_id VARCHAR(160),
    quiz_request JSONB NOT NULL DEFAULT '{}'::jsonb,
    items JSONB NOT NULL DEFAULT '[]'::jsonb,
    generation_status JSONB NOT NULL DEFAULT '{}'::jsonb,
    errors JSONB NOT NULL DEFAULT '[]'::jsonb,
    message TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_practice_packs_user_created
    ON practice_packs(user_id, created_at DESC);

CREATE UNIQUE INDEX IF NOT EXISTS ix_practice_packs_client_request_id
    ON practice_packs(user_id, client_request_id)
    WHERE client_request_id IS NOT NULL AND client_request_id <> '';

CREATE TABLE IF NOT EXISTS practice_attempts (
    id VARCHAR(100) PRIMARY KEY,
    user_id VARCHAR(100) NOT NULL,
    session_id VARCHAR(100) NOT NULL DEFAULT '',
    subject_id VARCHAR(100) NOT NULL,
    question_id VARCHAR(160) NOT NULL DEFAULT '',
    question_snapshot JSONB NOT NULL DEFAULT '{}'::jsonb,
    selected_option VARCHAR(8) NOT NULL,
    correct_option VARCHAR(8) NOT NULL,
    is_correct BOOLEAN NOT NULL DEFAULT false,
    result_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    idempotency_key VARCHAR(200) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS ix_practice_attempts_idempotency
    ON practice_attempts(user_id, idempotency_key);

CREATE INDEX IF NOT EXISTS idx_practice_attempts_user_created
    ON practice_attempts(user_id, created_at DESC);

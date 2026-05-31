CREATE TABLE IF NOT EXISTS chat_async_jobs (
    job_id VARCHAR(100) PRIMARY KEY,
    user_id VARCHAR(100) NOT NULL,
    session_id VARCHAR(100) NOT NULL,
    conversation_id VARCHAR(100) NOT NULL,
    client_request_id VARCHAR(160),
    request_id VARCHAR(100) NOT NULL,
    trace_id VARCHAR(160) NOT NULL,
    status VARCHAR(30) NOT NULL,
    request_payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    final_answer TEXT NOT NULL DEFAULT '',
    error_code VARCHAR(120) NOT NULL DEFAULT '',
    error_message TEXT NOT NULL DEFAULT '',
    route VARCHAR(60) NOT NULL DEFAULT '',
    result_json JSONB,
    error_json JSONB,
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_chat_async_jobs_user_status
    ON chat_async_jobs(user_id, status);

CREATE INDEX IF NOT EXISTS idx_chat_async_jobs_expires_at
    ON chat_async_jobs(expires_at);

CREATE UNIQUE INDEX IF NOT EXISTS ix_chat_async_jobs_client_request_id
    ON chat_async_jobs(user_id, client_request_id)
    WHERE client_request_id IS NOT NULL AND client_request_id <> '';

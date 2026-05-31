CREATE TABLE IF NOT EXISTS identity_users (
    id VARCHAR(100) PRIMARY KEY,
    email VARCHAR(320) NOT NULL UNIQUE,
    display_name VARCHAR(120) NOT NULL,
    agent_style_name VARCHAR(120) NOT NULL DEFAULT '',
    agent_style_prompt TEXT NOT NULL DEFAULT '',
    onboarding_completed BOOLEAN NOT NULL DEFAULT false,
    password_hash TEXT,
    wechat_openid VARCHAR(160) UNIQUE,
    wechat_unionid VARCHAR(160),
    status VARCHAR(30) NOT NULL DEFAULT 'active',
    last_login_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS identity_refresh_tokens (
    token_jti VARCHAR(120) PRIMARY KEY,
    user_id VARCHAR(100) NOT NULL REFERENCES identity_users(id) ON DELETE CASCADE,
    token_hash VARCHAR(128) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_identity_refresh_tokens_user_id
    ON identity_refresh_tokens(user_id);

CREATE TABLE IF NOT EXISTS identity_register_codes (
    id VARCHAR(100) PRIMARY KEY,
    email VARCHAR(320) NOT NULL,
    code_hash VARCHAR(128) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_identity_register_codes_email_active
    ON identity_register_codes(email, consumed_at, created_at DESC);

CREATE TABLE IF NOT EXISTS mastery_learning_events (
    id VARCHAR(120) PRIMARY KEY,
    event_type VARCHAR(120) NOT NULL,
    user_id VARCHAR(100) NOT NULL,
    subject_id VARCHAR(100) NOT NULL DEFAULT 'data-structure',
    knowledge_point TEXT NOT NULL DEFAULT '',
    chapter_id VARCHAR(160) NOT NULL DEFAULT '',
    topic_id VARCHAR(160) NOT NULL DEFAULT '',
    concept_id VARCHAR(160) NOT NULL DEFAULT '',
    concept_name TEXT NOT NULL DEFAULT '',
    graph_run_id VARCHAR(160) NOT NULL DEFAULT '',
    hash_key VARCHAR(200),
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_mastery_learning_events_user_hash
    ON mastery_learning_events (user_id, hash_key)
    WHERE hash_key IS NOT NULL AND hash_key <> '';

CREATE INDEX IF NOT EXISTS ix_mastery_learning_events_user_created
    ON mastery_learning_events (user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS mastery_user_memory (
    user_id VARCHAR(100) PRIMARY KEY,
    weak_points JSONB NOT NULL DEFAULT '[]'::jsonb,
    error_count JSONB NOT NULL DEFAULT '{}'::jsonb,
    recent_topics JSONB NOT NULL DEFAULT '[]'::jsonb,
    last_session TEXT NOT NULL DEFAULT '',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS mastery_snapshots (
    id VARCHAR(96) PRIMARY KEY,
    user_id VARCHAR(100) NOT NULL,
    subject_id VARCHAR(100) NOT NULL,
    knowledge_point TEXT NOT NULL,
    chapter_id VARCHAR(160) NOT NULL DEFAULT '',
    topic_id VARCHAR(160) NOT NULL DEFAULT '',
    concept_id VARCHAR(160) NOT NULL DEFAULT '',
    concept_name TEXT NOT NULL DEFAULT '',
    concept_mapping_status VARCHAR(60) NOT NULL DEFAULT '',
    exposure_count INTEGER NOT NULL DEFAULT 0,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    correct_count INTEGER NOT NULL DEFAULT 0,
    wrong_count INTEGER NOT NULL DEFAULT 0,
    mastery_score DOUBLE PRECISION NOT NULL DEFAULT 0,
    mastery_level VARCHAR(40) NOT NULL DEFAULT 'weak',
    last_seen_at TIMESTAMPTZ,
    last_practiced_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_mastery_snapshots_user_subject_point
    ON mastery_snapshots (user_id, subject_id, knowledge_point);

CREATE INDEX IF NOT EXISTS ix_mastery_snapshots_user_subject_score
    ON mastery_snapshots (user_id, subject_id, mastery_score ASC, updated_at DESC);

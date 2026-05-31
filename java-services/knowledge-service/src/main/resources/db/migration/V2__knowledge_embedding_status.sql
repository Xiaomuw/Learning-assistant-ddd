ALTER TABLE kb_chunk
    ADD COLUMN IF NOT EXISTS vector_id VARCHAR(240) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS embedding_status VARCHAR(30) NOT NULL DEFAULT 'pending',
    ADD COLUMN IF NOT EXISTS embedding_model VARCHAR(160) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS embedded_at TIMESTAMPTZ NULL;

CREATE INDEX IF NOT EXISTS idx_kb_chunk_vector_id
    ON kb_chunk(vector_id);

CREATE INDEX IF NOT EXISTS idx_kb_chunk_embedding_status
    ON kb_chunk(embedding_status, notebook_id);

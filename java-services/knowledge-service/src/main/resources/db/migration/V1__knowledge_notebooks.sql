CREATE TABLE IF NOT EXISTS knowledge_notebooks (
    id VARCHAR(100) PRIMARY KEY,
    owner_user_id VARCHAR(100) NOT NULL DEFAULT '',
    name VARCHAR(120) NOT NULL,
    icon VARCHAR(32) NOT NULL DEFAULT '',
    description TEXT NOT NULL DEFAULT '',
    system_default BOOLEAN NOT NULL DEFAULT false,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_knowledge_notebooks_owner
    ON knowledge_notebooks(owner_user_id, system_default);

CREATE TABLE IF NOT EXISTS kb_chunk (
    id VARCHAR(120) PRIMARY KEY,
    notebook_id VARCHAR(100) NOT NULL REFERENCES knowledge_notebooks(id) ON DELETE CASCADE,
    source_type VARCHAR(40) NOT NULL DEFAULT 'notebook',
    source_id VARCHAR(512) NOT NULL DEFAULT '',
    content_text TEXT NOT NULL,
    score DOUBLE PRECISION NOT NULL DEFAULT 0,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_kb_chunk_notebook_score
    ON kb_chunk(notebook_id, score DESC);

CREATE INDEX IF NOT EXISTS idx_kb_chunk_source
    ON kb_chunk(source_type, source_id);

INSERT INTO knowledge_notebooks(id, owner_user_id, name, icon, description, system_default)
VALUES
    ('data-structure', '', '数据结构与算法', '🌳', '线性表、树、图、排序、查找、动态规划、贪心等', true),
    ('computer-network', '', '计算机网络', '🌐', 'TCP/IP、HTTP、DNS、路由协议、网络安全等', true),
    ('computer-organization', '', '计算机组成原理', '🧠', '数据表示、存储系统、指令系统、CPU、总线与 I/O 等', true),
    ('operating-system', '', '操作系统原理', '⚙️', '进程管理、内存管理、文件系统、I/O、死锁等', true)
ON CONFLICT (id) DO NOTHING;

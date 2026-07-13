CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS fuzzystrmatch;

CREATE TABLE documents (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name            TEXT NOT NULL,
    version         INT NOT NULL DEFAULT 1,
    module          TEXT,
    category        TEXT,
    upload_date     TIMESTAMPTZ NOT NULL DEFAULT now(),
    uploaded_by     TEXT,
    status          TEXT NOT NULL DEFAULT 'pending', -- pending, ocr_running, embedding, indexed, ready, failed
    language        TEXT,
    page_count      INT,
    checksum        TEXT NOT NULL,
    file_path       TEXT NOT NULL,
    deleted_at      TIMESTAMPTZ
);

CREATE TABLE pages (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id     UUID NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    page_number     INT NOT NULL,
    ocr_required    BOOLEAN NOT NULL DEFAULT false,
    text            TEXT
);

CREATE TABLE chunks (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    page_id         UUID NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
    chunk_order     INT NOT NULL,
    chunk_text      TEXT NOT NULL,
    embedding       VECTOR(384),   -- 384 dims for all-MiniLM-L6-v2
    start_line      INT,
    end_line        INT,
    text_search     TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', chunk_text)) STORED,
    text_search_simple TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', chunk_text)) STORED
);

CREATE TABLE search_vocabulary (
    word            TEXT PRIMARY KEY,
    frequency       INT NOT NULL DEFAULT 1
);

CREATE TABLE jobs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id     UUID NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    status          TEXT NOT NULL DEFAULT 'pending', -- pending, processing, completed, failed
    stage           TEXT,          -- ocr, chunk, embed, index
    started_at      TIMESTAMPTZ,
    completed_at    TIMESTAMPTZ,
    error           TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE search_history (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    app_user        TEXT,
    question        TEXT NOT NULL,
    answer          TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Indexes
CREATE INDEX idx_chunks_embedding ON chunks USING ivfflat (embedding vector_cosine_ops) WITH (lists = 100);
CREATE INDEX idx_chunks_text_search ON chunks USING GIN (text_search);
CREATE INDEX idx_chunks_text_search_simple ON chunks USING GIN (text_search_simple);
CREATE INDEX idx_chunks_trgm ON chunks USING GIN (chunk_text gin_trgm_ops);
CREATE INDEX idx_documents_module_category ON documents (module, category);
CREATE INDEX idx_jobs_status ON jobs (status) WHERE status = 'pending';
CREATE UNIQUE INDEX idx_documents_checksum_active ON documents (checksum) WHERE deleted_at IS NULL;
CREATE INDEX idx_documents_deleted_at ON documents (deleted_at) WHERE deleted_at IS NULL;

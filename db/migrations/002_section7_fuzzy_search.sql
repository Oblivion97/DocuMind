-- Section 7: Advanced Search (fuzzy matching, spelling correction, sequence ranking)
-- Safe to run against an already-initialized database.

CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS fuzzystrmatch;

ALTER TABLE chunks ADD COLUMN IF NOT EXISTS text_search_simple TSVECTOR
    GENERATED ALWAYS AS (to_tsvector('simple', chunk_text)) STORED;

CREATE TABLE IF NOT EXISTS search_vocabulary (
    word            TEXT PRIMARY KEY,
    frequency       INT NOT NULL DEFAULT 1
);

CREATE INDEX IF NOT EXISTS idx_chunks_text_search_simple ON chunks USING GIN (text_search_simple);
CREATE INDEX IF NOT EXISTS idx_chunks_trgm ON chunks USING GIN (chunk_text gin_trgm_ops);

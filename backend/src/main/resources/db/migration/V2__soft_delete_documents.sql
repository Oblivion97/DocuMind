ALTER TABLE documents ADD COLUMN deleted_at TIMESTAMPTZ;

ALTER TABLE documents DROP CONSTRAINT documents_checksum_key;

CREATE UNIQUE INDEX idx_documents_checksum_active ON documents (checksum) WHERE deleted_at IS NULL;
CREATE INDEX idx_documents_deleted_at ON documents (deleted_at) WHERE deleted_at IS NULL;

-- Uploaded documents. Safe to run on every start and from several pods (IF NOT EXISTS).
CREATE TABLE IF NOT EXISTS documents (
    id           UUID PRIMARY KEY,
    file_name    VARCHAR(255) NOT NULL,
    category     VARCHAR(40)  NOT NULL,
    storage_key  VARCHAR(500) NOT NULL,
    size_bytes   BIGINT       NOT NULL,
    chunk_count  INT          NOT NULL,
    uploaded_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Duplicate protection: SHA-256 of the document's extracted text.
-- The unique index makes the check safe even when two pods receive the same upload at once.
ALTER TABLE documents ADD COLUMN IF NOT EXISTS content_hash VARCHAR(64);
CREATE UNIQUE INDEX IF NOT EXISTS ux_documents_content_hash ON documents (content_hash);

-- Phase 5: who owns each conversation. Chat memory is keyed by conversation id only,
-- so this table stops one user from reading or continuing another user's chat.
CREATE TABLE IF NOT EXISTS conversations (
    id         VARCHAR(36) PRIMARY KEY,
    owner      VARCHAR(50) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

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

-- Phase 6: refund workflow state. Every step is saved here, so a workflow waiting for the
-- customer's confirmation or a staff approval survives restarts and can resume on any pod.
CREATE TABLE IF NOT EXISTS refund_workflows (
    id                UUID          PRIMARY KEY,
    conversation_id   VARCHAR(36)   NOT NULL,
    customer_id       VARCHAR(50)   NOT NULL,
    order_number      VARCHAR(20)   NOT NULL,
    reason            VARCHAR(20)   NOT NULL,
    -- AWAITING_CUSTOMER, NOT_ELIGIBLE, CANCELLED, SUBMITTING, PENDING_APPROVAL, DECIDING, APPROVED, REJECTED, FAILED
    status            VARCHAR(30)   NOT NULL,
    order_total_inr   NUMERIC(10,2),
    deduction_inr     NUMERIC(10,2),
    refund_inr        NUMERIC(10,2),
    approval_required BOOLEAN       NOT NULL DEFAULT false,
    eligibility       TEXT,                      -- the order service's explanation
    policy_files      TEXT,                      -- policy documents used (citations)
    decided_by        VARCHAR(50),
    decision_note     TEXT,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_refund_workflows_status ON refund_workflows (status);

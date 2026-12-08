-- V73: issue vouchers to a list of named people (FC-64, owner's go 2026-12-08).
--
-- A merchant uploads a CSV of (phone, amount, optional name); every line
-- becomes one voucher assigned to that person, and each voucher's message is
-- sent by a paced, retrying, database-backed queue instead of the
-- drop-and-count notificationExecutor. A failed message is recorded on its
-- line, never lost silently.
--
--   * voucher_lists: one row per upload. (tenant_id, merchant_id, reference)
--     is UNIQUE: the reference is the upload's idempotency key, so a repeated
--     upload with the same reference returns the first list and issues nothing.
--   * voucher_list_rows: one row per CSV line, pointing at the voucher it
--     issued, and carrying that line's delivery state. The voucher CODE is
--     never stored here: the sender reads it from the voucher at send time.
--
-- The vouchers themselves carry NO new column and NO batch_id, so the voucher
-- report's `bulk` filter keeps meaning /issue-bulk stock only.
--
-- Additive only: two new tables. The previous image ignores them.

CREATE TABLE IF NOT EXISTS voucher_lists (
    id                  UUID           PRIMARY KEY,
    tenant_id           UUID           NOT NULL REFERENCES tenants(id),
    merchant_id         UUID           NOT NULL REFERENCES merchants(id),
    reference           VARCHAR(100)   NOT NULL,
    currency            VARCHAR(8)     NOT NULL,
    sender_name         VARCHAR(200),
    sender_phone        VARCHAR(32),
    row_count           INTEGER        NOT NULL,
    total_value         NUMERIC(19, 4) NOT NULL,
    created_by_user_id  UUID,
    created_by_phone    VARCHAR(32),
    created_by_email    VARCHAR(254),
    created_at          TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_voucher_lists_reference UNIQUE (tenant_id, merchant_id, reference),
    CONSTRAINT chk_voucher_lists_row_count CHECK (row_count > 0)
);

CREATE TABLE IF NOT EXISTS voucher_list_rows (
    id               UUID           PRIMARY KEY,
    list_id          UUID           NOT NULL REFERENCES voucher_lists(id),
    line_number      INTEGER        NOT NULL,
    phone            VARCHAR(32)    NOT NULL,
    name             VARCHAR(200),
    amount           NUMERIC(19, 4) NOT NULL,
    voucher_id       UUID           NOT NULL REFERENCES vouchers(id),
    status           VARCHAR(16)    NOT NULL,
    channel          VARCHAR(16),
    attempts         INTEGER        NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ,
    failure_code     VARCHAR(32),
    failure_reason   VARCHAR(300),
    sent_at          TIMESTAMPTZ,
    updated_at       TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_voucher_list_rows_line UNIQUE (list_id, line_number),
    CONSTRAINT uq_voucher_list_rows_phone UNIQUE (list_id, phone),
    CONSTRAINT uq_voucher_list_rows_voucher UNIQUE (voucher_id),
    CONSTRAINT chk_voucher_list_rows_status CHECK (status IN ('QUEUED', 'SENT', 'FAILED')),
    CONSTRAINT chk_voucher_list_rows_channel CHECK (channel IS NULL OR channel IN ('WHATSAPP', 'SMS')),
    CONSTRAINT chk_voucher_list_rows_sent CHECK ((status = 'SENT') = (sent_at IS NOT NULL)),
    CONSTRAINT chk_voucher_list_rows_queued CHECK (status <> 'QUEUED' OR next_attempt_at IS NOT NULL),
    CONSTRAINT chk_voucher_list_rows_amount CHECK (amount > 0)
);

-- The sender's only question: which queued lines are due now, oldest first.
CREATE INDEX IF NOT EXISTS idx_voucher_list_rows_due
    ON voucher_list_rows (next_attempt_at)
    WHERE status = 'QUEUED';

-- V87: who exported what (2026-12-18, "Every export is on the record" in CLAUDE.md).
--
-- The three CSV exports (/loyalty/reports/transactions/export,
-- /reports/vouchers/export, /reports/vouchers/export/operator) hand out customer
-- phones and names and issuer emails, and nothing recorded who took them. Every
-- export attempt is now ONE row here, written when the attempt ends (its
-- outcome and row count are only known then), in its own short transaction
-- after the last byte has gone to the client. Refusals before the first byte
-- (EXPORT_BUSY, FEATURE_PAUSED, a scope the caller does not own) are rows too.
--
-- What a row never holds: a token, a whole customer phone (the phone and q
-- filters are stored masked to their last four), a voucher code.
--
-- V85 is intentionally unused (V86 already exists; Flyway would refuse a V85
-- now). New table, nothing else touched. The previous image ignores it.
CREATE TABLE IF NOT EXISTS export_audit (
    id             BIGSERIAL     PRIMARY KEY,
    export_kind    VARCHAR(30)   NOT NULL,
    outcome        VARCHAR(20)   NOT NULL,
    caller_kind    VARCHAR(30)   NOT NULL,
    caller_user_id UUID,
    caller_subject VARCHAR(200),
    scope_level    VARCHAR(10),
    tenant_id      UUID,
    merchant_id    UUID,
    shop_id        UUID,
    filters        VARCHAR(2000),
    client_ip      VARCHAR(45),
    started_at     TIMESTAMPTZ   NOT NULL,
    finished_at    TIMESTAMPTZ   NOT NULL,
    rows_written   BIGINT,
    CONSTRAINT chk_export_audit_kind
        CHECK (export_kind IN ('transactions', 'vouchers', 'vouchers_operator')),
    CONSTRAINT chk_export_audit_outcome
        CHECK (outcome IN ('completed', 'truncated', 'failed', 'refused', 'refused_busy', 'paused')),
    CONSTRAINT chk_export_audit_rows CHECK (rows_written IS NULL OR rows_written >= 0)
);

-- The read: newest first, optionally one caller or one tenant.
CREATE INDEX IF NOT EXISTS idx_export_audit_started
    ON export_audit (started_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_export_audit_caller
    ON export_audit (caller_user_id, started_at DESC) WHERE caller_user_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_export_audit_tenant
    ON export_audit (tenant_id, started_at DESC) WHERE tenant_id IS NOT NULL;

-- No UPDATE and no DELETE, whoever asks: who took which file is never rewritten.
CREATE OR REPLACE FUNCTION export_audit_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'export_audit is append-only';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_export_audit_append_only ON export_audit;
CREATE TRIGGER trg_export_audit_append_only
    BEFORE UPDATE OR DELETE ON export_audit
    FOR EACH ROW EXECUTE FUNCTION export_audit_is_append_only();

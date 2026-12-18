-- V86: runtime off-switches (2026-12-18, "Kill switches that act" in CLAUDE.md).
--
-- InnBucks staff (SUPER_ADMIN) can pause transfers, adjustments, exports,
-- voucher issue and customer messages at runtime, without a restart, to stop an
-- abuse wave. Every change is one row here: the switch, whether it is now ON,
-- the reason (required), who and when. The current state of a switch is its
-- LATEST row (highest id); a switch with no row is ON. So the table is the
-- state AND its history, and nothing ever rewrites it.
--
-- New table, nothing else touched. The previous image ignores it.
CREATE TABLE IF NOT EXISTS runtime_switch_changes (
    id            BIGSERIAL    PRIMARY KEY,
    switch_name   VARCHAR(40)  NOT NULL,
    enabled       BOOLEAN      NOT NULL,
    reason        VARCHAR(500) NOT NULL,
    changed_by    VARCHAR(200) NOT NULL,
    changed_by_id UUID,
    changed_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_runtime_switch_reason CHECK (length(btrim(reason)) > 0)
);

-- The current state of every switch: the newest row per switch_name.
CREATE INDEX IF NOT EXISTS idx_runtime_switch_changes_name
    ON runtime_switch_changes (switch_name, id DESC);

-- No UPDATE and no DELETE, whoever asks: who paused what, and why, is never
-- rewritten.
CREATE OR REPLACE FUNCTION runtime_switch_changes_are_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'runtime_switch_changes is append-only';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_runtime_switch_changes_append_only ON runtime_switch_changes;
CREATE TRIGGER trg_runtime_switch_changes_append_only
    BEFORE UPDATE OR DELETE ON runtime_switch_changes
    FOR EACH ROW EXECUTE FUNCTION runtime_switch_changes_are_append_only();

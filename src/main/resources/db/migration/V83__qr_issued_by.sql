-- V83: who issued a QR code, so one issuer's live QR codes can be capped
-- (2026-12-17, "Lookups, QR codes and guess locks are bounded per caller" in
-- CLAUDE.md). Until now nothing bounded how many QR codes one caller kept live:
-- a merchant QR mints points to whoever scans it, and every one is a row.
--
-- issued_by = the issuing token's userUuid (a till supervisor's account, a
-- merchant admin, a customer's account), or for a customer's transfer QR whose
-- token carries none, the sender's loyalty account (the QR's source_id). NULL on
-- every row issued before V83: those are not counted, and they expire within
-- their own TTL.
--
-- The partial index serves exactly the cap's count (issued_by = ? AND used_at IS
-- NULL AND expires_at > now()): only unused rows, so it stays small. A new
-- nullable column with no default is a catalogue change; the index is built on
-- a column that is NULL everywhere, under a brief SHARE lock on qr_tokens (QR
-- issue and consume wait for it, none fails).
ALTER TABLE qr_tokens ADD COLUMN IF NOT EXISTS issued_by UUID;

CREATE INDEX IF NOT EXISTS idx_qr_issued_by_live
    ON qr_tokens (issued_by, expires_at)
    WHERE used_at IS NULL;

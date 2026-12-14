-- 2026-12-14: a QR consume of an unknown token is recorded with its own reason,
-- QR_NOT_FOUND. It used to be recorded as INVALID_CODE, the voucher redeem's
-- unknown code, and the fraud auto-block counts INVALID_CODE by the caller's
-- proven phone: five mistyped or stale QR scans in a minute blocked the
-- customer, although QR refusals were never meant to block.
--
-- Widening only (the V52 shape): every value the old constraint accepted is
-- still accepted, so no existing row can fail it and no data is rewritten.
-- Rows written as INVALID_CODE by a QR consume before this keep that value.
ALTER TABLE fraud_attempts DROP CONSTRAINT IF EXISTS chk_fraud_attempts_reason;
ALTER TABLE fraud_attempts
    ADD CONSTRAINT chk_fraud_attempts_reason
    CHECK (reason IN ('INVALID_CODE','BAD_SIGNATURE','EXPIRED','ALREADY_REDEEMED','USAGE_EXCEEDED',
                      'WRONG_MERCHANT','NOT_ASSIGNEE','BLOCKED_DEVICE','BLOCKED_USER','QR_REUSED',
                      'QR_EXPIRED','QR_BAD_SIGNATURE','SELF_EARN','STAFF_RECIPIENT','ADJUSTMENT_LIMIT',
                      'QR_NOT_FOUND'));

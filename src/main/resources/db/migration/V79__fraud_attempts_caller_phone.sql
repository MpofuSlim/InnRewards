-- Security hardening batch (2026-12-09): the fraud auto-block counts a caller's
-- refused voucher redeems by the caller's PROVEN phone, not by the
-- caller-chosen device fingerprint (FC-84 left that as a stated residual: anyone
-- sending the same fingerprint counted toward the caller, and a caller who
-- rotated or omitted it was never counted at all).
--
-- caller_phone is the phone of the plain-customer token that made the attempt
-- (CallerDetails.currentProvenPhone), NULL for staff, POS keys, S2S and every
-- row written before this migration. It is evidence of WHO presented the
-- attempt, unlike user_id, which stays the unvalidated claim it always was.
-- Every existing column is unchanged.
ALTER TABLE fraud_attempts ADD COLUMN caller_phone VARCHAR(32);

-- The velocity count: one caller's rows in the window. Partial, because only
-- customer attempts carry a phone.
CREATE INDEX idx_fraud_caller_phone_created
    ON fraud_attempts (caller_phone, created_at)
    WHERE caller_phone IS NOT NULL;

-- V84: indexes for two bounds on voucher purchase orders (2026-12-17, "Outage
-- risks are bounded" in CLAUDE.md). No column, no data change.
--
-- 1. The open-order cap (VoucherOrderLimits): unpaid, unexpired orders one
--    creating account holds (issuer_user_id = ? AND status = 'PENDING_PAYMENT'
--    AND expires_at > now()). issuer_user_id had no index, so the count would
--    read the whole table on every order create. Partial on PENDING_PAYMENT,
--    so it holds only open orders and stays small once the purge below runs.
--    (The payer-phone count uses V55's idx on payer_phone.)
--
-- 2. The purge (VoucherOrderPurgeJob): unpaid orders past their deadline plus
--    the retention, oldest first. Partial on the never-paid shape the purge
--    may delete, so a paid order is never even in this index.
--
-- Plain CREATE INDEX (Flyway runs this in a transaction, where CONCURRENTLY is
-- not allowed): a SHARE lock on voucher_purchase_orders while each builds, so
-- an order create, a payment confirmation and extend-expiry WAIT for it (none
-- fails). The table holds one row per voucher sale. The bound below makes this
-- migration fail fast rather than queue behind a long transaction (every
-- request behind it would queue too); Flyway then stops the boot and the old
-- pod keeps serving: deploy again at a quiet moment.
SET LOCAL lock_timeout = '10s';

CREATE INDEX IF NOT EXISTS idx_vpo_issuer_open
    ON voucher_purchase_orders (issuer_user_id, expires_at)
    WHERE status = 'PENDING_PAYMENT';

CREATE INDEX IF NOT EXISTS idx_vpo_unpaid_expires
    ON voucher_purchase_orders (expires_at)
    WHERE paid_at IS NULL AND voucher_id IS NULL AND partner_id IS NULL;

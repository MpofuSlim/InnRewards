-- V78: one card-machine approval code confirms one voucher order (FC-82).
--
-- POST /loyalty/vouchers/purchase/{ref}/confirm-card took the approval code
-- printed on the card machine's slip as the proof of payment (V54), and nothing
-- stopped the same code confirming any number of orders: one real swipe could
-- make every voucher a cashier issued look card-paid. The service now refuses a
-- code the merchant already used on another order in the last 24 hours
-- (409 APPROVAL_CODE_ALREADY_USED), under a transaction-scoped advisory lock on
-- (merchant, code) so two racing confirmations cannot both pass.
--
-- This index serves that lookup (merchant, code, paid since). It is NOT unique,
-- on purpose: the rule is a rolling window, which no unique index can express,
-- and a unique index would refuse to build over the duplicate codes a cell may
-- already hold (the very reuse this closes). The lock is the guarantee.
--
-- Additive only: one partial index on a small table, no data change. The
-- previous image ignores it. The lock timeout makes the build fail fast rather
-- than queue every voucher order behind a long transaction.

SET LOCAL lock_timeout = '10s';

CREATE INDEX IF NOT EXISTS idx_vpo_card_approval_code
    ON voucher_purchase_orders (merchant_id, card_approval_code, paid_at)
    WHERE paid_via = 'CARD_POS';

-- V75: who made a voucher use, at which shop, and under what kind of token
-- (FC-91, owner's go 2026-12-08).
--
-- (merchant_id, reference) is the till's idempotency key for a voucher use
-- (V61, uq_voucher_redemption_merchant_reference), and a redeem retried under
-- it is answered from the use already there. Nothing recorded who made that
-- use, so a customer who redeemed their own voucher under a till's NEXT
-- receipt number had the till's later redeem of that voucher answered with
-- the customer's use (replayed, nothing spent this time). Like FC-78's burn,
-- a use now replays only for the till that made it, which needs these three:
--
--   redeemed_by      the caller's userUuid from the verified token (a POS
--                    key's id, a cashier's or admin's account, a customer's).
--                    NULL for a partner's use (named by partner_id), a token
--                    with none, and every row before this migration.
--   shop_id          the shop on the caller's token. NULL for a token with no
--                    shop (a merchant-wide key that named none, a merchant
--                    admin, SUPER_ADMIN, a customer) and before V75.
--   posted_by_staff  TRUE under a business or staff token, FALSE under a
--                    customer's, NULL for a partner's use, with no token and
--                    before V75 (loyalty_transactions has the same column,
--                    V74).
--
-- The service sets all three from the verified token, never from a request
-- field. A use with posted_by_staff NULL never replays for a till, so a use a
-- customer made under a till's receipt before this migration never does.
-- Written on REJECTED rows too, for tracing (FC-82 reads redeemed_by and
-- shop_id).
--
-- Additive only: three nullable columns, no default, no backfill, no index, so
-- Postgres records them in the catalogue and rewrites nothing. The previous
-- image ignores them. The lock timeout makes the ALTER fail fast rather than
-- queue every redeem behind it if a long transaction holds the table.

SET LOCAL lock_timeout = '10s';

ALTER TABLE voucher_redemptions
    ADD COLUMN IF NOT EXISTS redeemed_by     UUID,
    ADD COLUMN IF NOT EXISTS shop_id         UUID,
    ADD COLUMN IF NOT EXISTS posted_by_staff BOOLEAN;

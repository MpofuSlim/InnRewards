-- V74: whether a transaction was written under a business or staff token, or
-- under a customer's own (FC-78, owner's go 2026-12-08).
--
-- (merchant_id, reference) is the till's idempotency key, and a burn retried
-- under it is answered from the row already there. Since FC-78 a burn replays
-- only for the till that wrote it: the same poster (posted_by), or the same
-- shop (shop_id against the token's shop). A till whose token names NO shop (a
-- merchant-wide POS key that named none, a merchant admin, SUPER_ADMIN) and
-- that retries under another userUuid (a rotated key, another admin) matched
-- neither, and was told 409 "nothing was debited" for a burn that was. posted_by
-- cannot tell it a till's row from a customer's: it is NULL for a loyalty
-- phone-session customer and for the service-to-service paths alike.
--
--   TRUE   written under a business or staff token: any role besides exactly
--          CUSTOMER (a POS key, a cashier, a shop or merchant admin, InnBucks
--          staff)
--   FALSE  written under a customer's own token
--   NULL   written with no token (the service-to-service paths, jobs), and
--          every row written before this migration
--
-- The service sets it from the verified token's roles, never from a request
-- field. A NULL row keeps the rule it had before (same poster or same shop),
-- so a burn a customer planted before this migration never replays.
--
-- Additive only: one nullable column, no default, no backfill, so Postgres
-- records it in the catalogue and rewrites nothing. The previous image ignores
-- it. The lock timeout makes the ALTER fail fast rather than queue every
-- earn and burn behind it if a long transaction holds the table.

SET LOCAL lock_timeout = '10s';

ALTER TABLE loyalty_transactions ADD COLUMN IF NOT EXISTS posted_by_staff BOOLEAN;

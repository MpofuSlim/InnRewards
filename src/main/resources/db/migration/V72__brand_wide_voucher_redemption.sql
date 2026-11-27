-- V72: a voucher can be redeemed at every merchant of its own brand (owner's
-- go, 2026-11-27).
--
-- Simbisa holds Chicken Inn, Pizza Inn and Bakers Inn as separate merchants of
-- one tenant, and a customer reasonably expects a voucher bought at one to
-- spend at another. Until now `usableAt` admitted only the voucher's own
-- merchant, or a merchant in its `redeemable_merchant_ids` — a per-voucher list
-- that ONLY the partner generate API ever fills in (V68). So the till surface
-- had no way to express "any outlet of this brand" at all.
--
-- The split this migration encodes:
--
--   * the SCOPE is frozen on the voucher at issue (`vouchers.redeem_scope`),
--     like its currency, its base value, its expiry and its single-use flag.
--     That is what makes turning the tenant setting back to MERCHANT safe: new
--     vouchers go back to merchant-only and the ones customers already hold
--     keep working where their WhatsApp message said they would.
--   * the MEMBERSHIP is resolved live at redeem, never stamped. So a merchant
--     the brand onboards next month accepts every brand voucher already in
--     circulation, with no backfill and no stale array of ids on every row.
--
-- Widening a voucher's reach never harms its holder; narrowing it breaks a
-- promise already made. Freezing the scope and resolving the members is what
-- keeps every change in the safe direction.
--
-- `vouchers.excluded_merchant_ids` is the opt-OUT, stamped at issue from the
-- issuing merchant's rule: blank (the usual case, NULL) means every merchant of
-- the brand. Storing the exclusions rather than the allow-list is what keeps a
-- newly-onboarded merchant included by default and the column empty on almost
-- every row.
--
-- DEFAULTS, and why they differ between the two tables:
--
--   * `tenants.voucher_redeem_scope` defaults to BRAND, so every tenant created
--     from here on gets the behaviour a brand expects with nobody remembering
--     to flip a switch;
--   * every tenant that exists TODAY is then set to MERCHANT by the UPDATE
--     below, so not one voucher in circulation changes reach when this ships.
--     Simbisa is switched over deliberately, after GAAP has certified VR-07
--     against the 403 WRONG_MERCHANT the POS guide documents.
--   * `vouchers.redeem_scope` defaults to MERCHANT, which is the truth for
--     every voucher already issued: merchant-only is what its holder was told.
--
-- Both defaults are constants, so Postgres adds the columns without rewriting
-- `vouchers`. The CHECKs are added NOT VALID and validated separately: the
-- validation scan takes SHARE UPDATE EXCLUSIVE, which does not block the
-- redemptions running against these tables, where a plain CHECK would hold
-- ACCESS EXCLUSIVE for the whole scan.
--
-- NOTE both scope columns are read as @Enumerated(STRING) VoucherRedeemScope.
-- Removing a value from that enum is a DATA migration, never a code change:
-- Hibernate throws per row at query execution on a string the enum lacks, with
-- no compile, boot or CI signal.

SET LOCAL lock_timeout = '10s';

-- The brand's setting. BRAND for tenants created after this migration.
ALTER TABLE tenants
    ADD COLUMN voucher_redeem_scope VARCHAR(16) NOT NULL DEFAULT 'BRAND';

-- Every tenant that already exists keeps today's behaviour until switched over.
UPDATE tenants SET voucher_redeem_scope = 'MERCHANT';

ALTER TABLE tenants
    ADD CONSTRAINT chk_tenants_voucher_redeem_scope
    CHECK (voucher_redeem_scope IN ('MERCHANT', 'BRAND'));

-- What the voucher itself promises, frozen at issue.
ALTER TABLE vouchers
    ADD COLUMN redeem_scope VARCHAR(16) NOT NULL DEFAULT 'MERCHANT';

ALTER TABLE vouchers
    ADD CONSTRAINT chk_vouchers_redeem_scope
    CHECK (redeem_scope IN ('MERCHANT', 'BRAND')) NOT VALID;

ALTER TABLE vouchers VALIDATE CONSTRAINT chk_vouchers_redeem_scope;

-- The opt-out, stamped at issue. NULL = every merchant of the brand.
-- TEXT holding a UuidListConverter list, exactly as redeemable_merchant_ids
-- (V68) already does.
ALTER TABLE vouchers
    ADD COLUMN excluded_merchant_ids TEXT;

-- Where the issuing merchant configures that opt-out: its own rule, beside
-- voucher_validity_days, resolved merchant rule -> tenant global rule -> none
-- by EffectiveFees. Issuer-side only in v1 (owner's decision): the merchant
-- whose vouchers they are says where they must not be spent. An acceptor-side
-- list ("I do not honour other merchants' vouchers") is deliberately not built
-- — within one brand the invoices already reach one set of people, so there is
-- no second party needing to refuse.
ALTER TABLE loyalty_rules
    ADD COLUMN voucher_excluded_merchant_ids TEXT;

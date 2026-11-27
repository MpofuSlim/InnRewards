package com.innbucks.loyaltyservice.entity;

/**
 * Where a voucher may be spent: at the merchant that issued it only, or at
 * every merchant of its own brand (V72).
 *
 * <p>Simbisa holds Chicken Inn, Pizza Inn and Bakers Inn as separate merchants
 * of one tenant, and a customer reasonably expects a voucher bought at one to
 * spend at another. {@code BRAND} is that, and it needs no partnership: a
 * partnership (V68) is for CROSS-tenant redemption, and the per-voucher
 * {@code redeemable_merchant_ids} list it fills in is only ever written by the
 * partner generate API.
 *
 * <p><b>The scope is frozen on the voucher at issue; the membership is resolved
 * live at redeem.</b> Two halves, and both matter:
 *
 * <ul>
 *   <li>freezing the SCOPE puts it beside the voucher's currency, base value,
 *       expiry and single-use flag — every other term of the promise made when
 *       it was sold. That is what makes a tenant switching back to
 *       {@code MERCHANT} safe: new vouchers go back to merchant-only, and the
 *       ones customers already hold keep working where their message said they
 *       would;</li>
 *   <li>resolving the MEMBERSHIP live means a merchant the brand onboards next
 *       month accepts every brand voucher already in circulation, with no
 *       backfill and no stale array of merchant ids on every row.</li>
 * </ul>
 *
 * <p>The asymmetry is the whole argument: widening a voucher's reach never
 * harms its holder, narrowing it breaks a promise already made. Freezing the
 * scope and resolving the members keeps every change in the safe direction.
 *
 * <p><b>Never remove a value from this enum without a data migration first.</b>
 * Both columns are {@code @Enumerated(EnumType.STRING)}, so a row holding a
 * string the enum lacks makes Hibernate throw per row at query EXECUTION — with
 * no compile, boot or CI signal, because every {@code @SpringBootTest} applies
 * Flyway first and never sees a legacy value.
 */
public enum VoucherRedeemScope {

    /** The issuing merchant only. Every voucher issued before V72. */
    MERCHANT,

    /**
     * Every merchant of the voucher's own tenant, less the issuer's exclusions
     * ({@code vouchers.excluded_merchant_ids}) and never an escrow merchant,
     * whose vouchers are the partner's to fund and settle.
     */
    BRAND
}

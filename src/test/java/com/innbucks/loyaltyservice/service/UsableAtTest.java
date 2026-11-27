package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedeemScope;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a voucher may be spent: {@link VoucherService#usableAt}, the one place
 * that answers it for every surface.
 *
 * <p>The brand branch (V72) is additive, and these cases exist to keep it that
 * way. Each of the three reaches is independent — the voucher's own merchant,
 * the partner's {@code redeemableAt} list (V68), and the brand — so a change to
 * one must leave the other two exactly as they were. The partner's reach in
 * particular is a signed-off integration contract, and {@code brandScopeAllowed}
 * is what keeps brand scope out of it: every partner-path call site passes
 * false, so no tenant setting can widen a partner voucher.
 *
 * <p>Both escrow directions are pinned here rather than left to the ITs, because
 * each fails silently in its own way: a partner voucher gaining reach beyond
 * {@code redeemableAt} contradicts what the partner was told, and a brand
 * voucher discharged at an escrow merchant owes value from holding that no
 * funding leg paid in — which the V70 reconciliation reports as
 * {@code LEDGER_MISMATCH} long after the fact.
 */
class UsableAtTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID OTHER_TENANT = UUID.randomUUID();
    private static final UUID ISSUER = UUID.randomUUID();
    private static final UUID SIBLING = UUID.randomUUID();
    private static final UUID STRANGER = UUID.randomUUID();

    private static Voucher voucher(VoucherRedeemScope scope) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(ISSUER);
        v.setRedeemScope(scope);
        return v;
    }

    @Nested
    class TheIssuingMerchant {

        @Test
        void isAlwaysUsable_whateverTheScope() {
            assertThat(VoucherService.usableAt(voucher(VoucherRedeemScope.MERCHANT), TENANT, ISSUER, false)).isTrue();
            assertThat(VoucherService.usableAt(voucher(VoucherRedeemScope.BRAND), TENANT, ISSUER, false)).isTrue();
        }

        @Test
        void butNotFromAnotherTenant() {
            // The same merchant id read under a different tenant header is not
            // this voucher's merchant: tenancy is checked on every reach.
            assertThat(VoucherService.usableAt(voucher(VoucherRedeemScope.BRAND), OTHER_TENANT, ISSUER, true))
                    .isFalse();
        }

        @Test
        void andANullMerchantIsNeverUsable() {
            assertThat(VoucherService.usableAt(voucher(VoucherRedeemScope.BRAND), TENANT, null, true)).isFalse();
        }
    }

    @Nested
    class BrandScope {

        @Test
        void letsASiblingMerchantOfTheSameBrandRedeemIt() {
            assertThat(VoucherService.usableAt(voucher(VoucherRedeemScope.BRAND), TENANT, SIBLING, true)).isTrue();
        }

        @Test
        void butNotWhenTheVoucherWasIssuedMerchantScoped() {
            // The scope is FROZEN on the voucher. A tenant switched to BRAND
            // after this voucher was issued must not widen it, which is what
            // makes switching back safe in the other direction too.
            assertThat(VoucherService.usableAt(voucher(VoucherRedeemScope.MERCHANT), TENANT, SIBLING, true)).isFalse();
        }

        @Test
        void andNeverReachesAnotherTenant() {
            // Brand means THIS brand. Crossing tenants is V68's partnership
            // question and is answered by redeemableAt, never by scope.
            Voucher v = voucher(VoucherRedeemScope.BRAND);
            assertThat(VoucherService.usableAt(v, OTHER_TENANT, SIBLING, true)).isFalse();
        }

        @Test
        void skipsAMerchantTheIssuerExcluded() {
            Voucher v = voucher(VoucherRedeemScope.BRAND);
            v.setExcludedMerchantIds(List.of(SIBLING));
            assertThat(VoucherService.usableAt(v, TENANT, SIBLING, true)).isFalse();
            // and leaves every other merchant of the brand alone
            assertThat(VoucherService.usableAt(v, TENANT, STRANGER, true)).isTrue();
        }

        @Test
        void isRefusedAtAnEscrowMerchant() {
            // The caller resolves this: an escrow merchant is a partner's
            // storefront, not part of the brand's voucher pool. Discharging a
            // brand voucher there would owe its value from holding with no
            // funding leg having paid it in.
            assertThat(VoucherService.usableAt(voucher(VoucherRedeemScope.BRAND), TENANT, SIBLING, false)).isFalse();
        }
    }

    @Nested
    class ThePartnerSurface {

        @Test
        void keepsItsOwnReach_whateverTheBrandSetting() {
            // redeemableAt is honoured with brandScopeAllowed false, which is
            // what every partner-path call site passes.
            Voucher v = voucher(VoucherRedeemScope.MERCHANT);
            v.setRedeemableMerchantIds(List.of(SIBLING));
            assertThat(VoucherService.usableAt(v, TENANT, SIBLING, false)).isTrue();
        }

        @Test
        void readsItsListAcrossTenants() {
            // A partnership (V68) is exactly the cross-tenant case, so the list
            // is not tenant-filtered the way brand scope is.
            Voucher v = voucher(VoucherRedeemScope.MERCHANT);
            v.setRedeemableMerchantIds(List.of(SIBLING));
            assertThat(VoucherService.usableAt(v, OTHER_TENANT, SIBLING, false)).isTrue();
        }

        @Test
        void gainsNothingFromBrandScope() {
            // The guard that keeps a signed-off partner contract true: a
            // partner voucher is stamped MERCHANT at issue AND every partner
            // call site passes false, so neither alone is load-bearing.
            Voucher v = voucher(VoucherRedeemScope.BRAND);
            v.setRedeemableMerchantIds(List.of(STRANGER));
            assertThat(VoucherService.usableAt(v, TENANT, SIBLING, false)).isFalse();
            assertThat(VoucherService.usableAt(v, TENANT, STRANGER, false)).isTrue();
        }

        @Test
        void andAnEmptyListReachesNobodyNew() {
            Voucher v = voucher(VoucherRedeemScope.MERCHANT);
            v.setRedeemableMerchantIds(List.of());
            assertThat(VoucherService.usableAt(v, TENANT, SIBLING, false)).isFalse();
        }
    }
}

package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.dto.Dtos;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Which voucher CODES a staff caller sees on the reads that list a customer's
 * vouchers across the whole tenant (FC-79, owner decision 2026-12-08).
 *
 * <p>A code is a bearer credential: whoever holds it can spend it. A tenant is
 * a brand that can hold merchants of several businesses, and the customer reads
 * ({@code GET /vouchers/users/by-phone/{phone}/active}, {@code GET
 * /reports/user/{id}}, {@code GET /reports/user/phone/{phone}}) list every
 * voucher the customer holds in the tenant. They handed a merchant or shop
 * admin the codes of every OTHER merchant's vouchers too.
 *
 * <p>The rule: a staff caller sees a voucher's code only when the voucher's
 * merchant is one it may read ({@link MerchantAuthz#readableMerchants}: every
 * merchant for SUPER_ADMIN and the tenant/platform admin roles, its
 * organization's merchants for a MERCHANT_ADMIN, its token's merchant for shop
 * staff). Any other voucher keeps every field but {@code code}, which is null:
 * the support view still shows what the customer holds, its value and its
 * expiry. Who may CALL the reads is unchanged.
 *
 * <p>Only the caller's own PROVEN phone ({@link CallerDetails#currentProvenPhone()})
 * keeps every code on the by-phone list. A staff token's phone claim unlocks
 * nothing here: it is not a proof that the caller holds that phone (FC-77).
 */
@Component
public class VoucherCodeVisibility {

    private final MerchantAuthz merchantAuthz;

    public VoucherCodeVisibility(MerchantAuthz merchantAuthz) {
        this.merchantAuthz = merchantAuthz;
    }

    /**
     * The by-phone active list as this caller may see it. Called AFTER the
     * phone-ownership check, only when that check let the codes through: the
     * caller's own PROVEN phone keeps every code, by the same comparison the
     * ownership check makes; anyone else keeps only its merchants' codes.
     */
    public Page<Dtos.VoucherResponse> onPhoneList(UUID tenantId, String phoneNumber,
                                                  Page<Dtos.VoucherResponse> page) {
        if (isCallersOwnPhone(phoneNumber)) {
            return page;
        }
        Set<UUID> readable = merchantAuthz.readableMerchants(tenantId);
        return readable == null ? page : page.map(v -> limit(v, readable));
    }

    /**
     * The customer dashboard ({@code /reports/user/**}, staff only) with its
     * active vouchers narrowed the same way.
     */
    public Dtos.UserDashboard onDashboard(UUID tenantId, Dtos.UserDashboard dashboard) {
        if (dashboard == null || dashboard.activeVouchers() == null || dashboard.activeVouchers().isEmpty()) {
            return dashboard;
        }
        Set<UUID> readable = merchantAuthz.readableMerchants(tenantId);
        if (readable == null) {
            return dashboard;
        }
        List<Dtos.VoucherResponse> vouchers = dashboard.activeVouchers().stream()
                .map(v -> limit(v, readable))
                .toList();
        return new Dtos.UserDashboard(dashboard.userId(), dashboard.totalPoints(), dashboard.wallets(),
                vouchers, dashboard.recentTransactions());
    }

    /**
     * The phone is the caller's own only by {@link CallerDetails#currentProvenPhone()}
     * (null for anything but a plain customer, FC-77), compared exactly as
     * {@code VoucherController.requireCallerMayListPhoneVouchers} compares it.
     */
    static boolean isCallersOwnPhone(String phoneNumber) {
        String proven = CallerDetails.currentProvenPhone();
        return proven != null && proven.equals(phoneNumber);
    }

    /** One voucher as a caller who reads {@code readable} sees it: whole for a readable merchant, else codeless. */
    static Dtos.VoucherResponse limit(Dtos.VoucherResponse v, Set<UUID> readable) {
        if (v == null || v.code() == null) {
            return v;
        }
        return v.merchantId() != null && readable.contains(v.merchantId()) ? v : v.withoutCode();
    }
}

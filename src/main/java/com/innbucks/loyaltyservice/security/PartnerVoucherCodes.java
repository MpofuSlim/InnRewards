package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.util.PhoneSpellings;

import java.util.UUID;

/**
 * Who may read a PARTNER voucher's code (FC-79, owner decision 2026-12-08:
 * "hide them, show the last 4").
 *
 * <p>A partner voucher ({@code vouchers.partner_id} set, V62) is paid into
 * holding through the partner and goes to the customer from us; its code is
 * spent only through the partner. Nobody on our side needs the whole code
 * except the platform owner, and the holder, who reads it in their own app.
 * So every other caller gets {@code code: null}.
 *
 * <p>The code's last 4 characters go only to the ESCROW MERCHANT'S OWN STAFF
 * (FC-79 follow-up, owner decision 2026-12-08): a caller whose readable
 * merchants ({@link MerchantAuthz#readableMerchants}) include the voucher's
 * merchant, i.e. a MERCHANT_ADMIN or SHOP_ADMIN of it ({@link #last4Shown}).
 * Enough to tell the customer's vouchers apart on a support call, never enough
 * to spend one. Everyone else the code is withheld from (other merchants'
 * admins, read-only access, TENANT_ADMIN / PLATFORM_ADMIN, the till, the
 * unauthenticated staging surface) gets neither. The mappers set the last 4
 * wherever the code is withheld, because they cannot read the caller's
 * merchants; every read then keeps it only where {@link #last4Shown} says so.
 *
 * <p>Decided from the STORED voucher (its partner and its holder's phone), and
 * from the caller's token: SUPER_ADMIN, or a plain customer whose PROVEN phone
 * ({@link CallerDetails#currentProvenPhone()}, FC-77) is the holder's. A staff
 * token's phone claim proves nothing and unlocks nothing.
 *
 * <p>The partner's own surfaces (generate, inquire, redeem) read the code from
 * the entity and never come through here.
 */
public final class PartnerVoucherCodes {

    /** How many trailing characters of a withheld partner code are shown. */
    public static final int SHOWN = 4;

    /** Swagger sentence for a read that returns vouchers. */
    public static final String DOC = " A PARTNER voucher's `code` (a voucher sold through the InnBucks "
            + "middleware) is null for every caller but SUPER_ADMIN and the voucher's holder on their own "
            + "customer session. The partner merchant's own MERCHANT_ADMIN and SHOP_ADMIN get its last 4 "
            + "characters in `codeLast4` instead; nobody else gets the key.";

    /** Swagger sentence for a voucher report (rows, detail, CSV). */
    public static final String DOC_REPORT = " A PARTNER voucher's `code` (a voucher sold through the InnBucks "
            + "middleware) is null for every caller but SUPER_ADMIN, and the search (`q`) does not match it. "
            + "The partner merchant's own MERCHANT_ADMIN and SHOP_ADMIN get its last 4 characters in "
            + "`codeLast4`; nobody else gets them.";

    /** Swagger sentence for the fraud feed. */
    public static final String DOC_FRAUD = " A row whose code is a PARTNER voucher's shows `voucherCode` to "
            + "SUPER_ADMIN only. The partner merchant's own MERCHANT_ADMIN and SHOP_ADMIN get the code's last 4 "
            + "characters in `voucherCodeLast4`; every other caller gets neither.";

    private PartnerVoucherCodes() {
    }

    /**
     * True when this caller must not see the code of a voucher with this
     * {@code partnerId} held on {@code holderPhone}. Always false for an
     * ordinary voucher.
     */
    public static boolean withheld(UUID partnerId, String holderPhone) {
        return partnerId != null && !callerMaySee(holderPhone);
    }

    /** SUPER_ADMIN, or the holder on their proven phone. */
    static boolean callerMaySee(String holderPhone) {
        if (CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return true;
        }
        String proven = CallerDetails.currentProvenPhone();
        if (proven == null || holderPhone == null || holderPhone.isBlank()) {
            return false;
        }
        // The holder's phone is stored canonical (E.164); the spellings cover
        // a row written as typed. An unparseable proven phone matches exactly.
        return PhoneSpellings.of(proven).contains(holderPhone);
    }

    /**
     * Whether a withheld partner code's last 4 may go to a caller who reads
     * {@code readable} ({@link MerchantAuthz#readableMerchants}): only when the
     * voucher's merchant is one of them, i.e. the caller is that merchant's own
     * staff. {@code null} (every merchant: SUPER_ADMIN, who sees the whole code
     * anyway, TENANT_ADMIN, PLATFORM_ADMIN, read-only access) is no.
     */
    public static boolean last4Shown(java.util.Set<UUID> readable, UUID merchantId) {
        return readable != null && merchantId != null && readable.contains(merchantId);
    }

    /**
     * The last {@value #SHOWN} characters of a code, or {@code null} for a code
     * too short to show any of without showing all of it.
     */
    public static String last4(String code) {
        if (code == null || code.length() <= SHOWN) {
            return null;
        }
        return code.substring(code.length() - SHOWN);
    }
}

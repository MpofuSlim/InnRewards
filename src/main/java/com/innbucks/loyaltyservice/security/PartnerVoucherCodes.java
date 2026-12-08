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
 * So every other caller (the escrow merchant's own admins included, read-only
 * reports, the fraud feed and the CSV exports) gets {@code code: null} and the
 * code's last 4 characters, enough to tell the customer's vouchers apart on a
 * support call and never enough to spend one.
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
            + "customer session, with its last 4 characters in `codeLast4` instead.";

    /** Swagger sentence for a voucher report (rows, detail, CSV). */
    public static final String DOC_REPORT = " A PARTNER voucher's `code` (a voucher sold through the InnBucks "
            + "middleware) is null for every caller but SUPER_ADMIN, with its last 4 characters in `codeLast4` "
            + "instead, and the search (`q`) does not match it.";

    /** Swagger sentence for the fraud feed. */
    public static final String DOC_FRAUD = " A row whose code is a PARTNER voucher's shows `voucherCode` to "
            + "SUPER_ADMIN only; every other caller gets null and the code's last 4 characters in "
            + "`voucherCodeLast4`.";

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

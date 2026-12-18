package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code loyalty.voucher-actions.*}: how many vouchers one operator may REVOKE,
 * and how many customers' vouchers one operator may TRANSFER, in a FIXED window
 * (24 hours from the first one) (2026-12-18, "Staff voucher revokes and
 * transfers are capped" in CLAUDE.md). Without it a merchant or shop admin, or a
 * script holding their token, could revoke or re-point every customer voucher of
 * their merchant in one sitting.
 *
 * <p>Three kinds of operator, each with its own mode per action:
 * <ul>
 *   <li><b>POS key</b> (a till's API-key token): {@code watch}. A key's token is a
 *       SHOP_USER, which neither endpoint admits today; the mode is there so a
 *       later role change cannot make a till meet a refusal unannounced.</li>
 *   <li><b>Shop staff</b> (a SHOP_ADMIN or SHOP_USER token pinned to a shop: a
 *       till's supervisor signs in this way): revoke {@code watch}, because
 *       {@code POST /loyalty/vouchers/{id}/revoke} is in POS guide v2.6 §10.2 and
 *       nothing may change for a partner until a guide update; transfer
 *       {@code enforce} (no till transfers a voucher).</li>
 *   <li><b>Staff</b> (every other non-customer token: the Foundry portal's
 *       merchant admins and other staff): {@code enforce} for both.</li>
 * </ul>
 * SUPER_ADMIN is never counted (as for the adjustment caps), and a customer
 * transferring their own voucher is never counted (the single-hop rule bounds it).
 *
 * <p>Fields are BOXED with defaults applied here, so a missing key never binds
 * as 0 or OFF. A maximum of {@code 0} switches that action's cap off; a negative
 * one, or a window under a minute, fails the boot.
 */
@ConfigurationProperties("loyalty.voucher-actions")
public record VoucherActionLimitProperties(Duration window,
                                           Integer maxRevokesPerOperator,
                                           Integer maxTransfersPerOperator,
                                           LimitMode revokePosKeyMode,
                                           LimitMode revokeShopStaffMode,
                                           LimitMode revokeStaffMode,
                                           LimitMode transferPosKeyMode,
                                           LimitMode transferShopStaffMode,
                                           LimitMode transferStaffMode) {

    public static final int DEFAULT_MAX_PER_OPERATOR = 50;

    public VoucherActionLimitProperties {
        window = window == null ? Duration.ofHours(24) : window;
        maxRevokesPerOperator = maxRevokesPerOperator == null ? DEFAULT_MAX_PER_OPERATOR : maxRevokesPerOperator;
        maxTransfersPerOperator = maxTransfersPerOperator == null ? DEFAULT_MAX_PER_OPERATOR : maxTransfersPerOperator;
        revokePosKeyMode = revokePosKeyMode == null ? LimitMode.WATCH : revokePosKeyMode;
        revokeShopStaffMode = revokeShopStaffMode == null ? LimitMode.WATCH : revokeShopStaffMode;
        revokeStaffMode = revokeStaffMode == null ? LimitMode.ENFORCE : revokeStaffMode;
        transferPosKeyMode = transferPosKeyMode == null ? LimitMode.WATCH : transferPosKeyMode;
        transferShopStaffMode = transferShopStaffMode == null ? LimitMode.ENFORCE : transferShopStaffMode;
        transferStaffMode = transferStaffMode == null ? LimitMode.ENFORCE : transferStaffMode;
        if (maxRevokesPerOperator < 0 || maxTransfersPerOperator < 0) {
            throw new IllegalArgumentException(
                    "loyalty.voucher-actions.max-*-per-operator must be 0 (off) or more");
        }
        if (window.compareTo(Duration.ofMinutes(1)) < 0) {
            throw new IllegalArgumentException("loyalty.voucher-actions.window must be at least one minute");
        }
    }

    /** Every default. */
    public static VoucherActionLimitProperties defaults() {
        return new VoucherActionLimitProperties(null, null, null, null, null, null, null, null, null);
    }
}

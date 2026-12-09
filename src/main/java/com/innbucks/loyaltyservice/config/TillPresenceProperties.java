package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code loyalty.till.presence.*}: the customer presence code (security item
 * #14, 2026-12-09). A customer signed in to the Super app asks for a short-lived
 * code; a till presents it instead of typing the customer's phone, which proves
 * the customer is standing there.
 *
 * <p>Kept apart from {@link LoyaltyProperties}, whose record is built
 * positionally in many tests. Fields are BOXED with defaults applied here, so a
 * missing key never binds as 0 or false by accident.
 *
 * @param requirePresence     {@code LOYALTY_TILL_REQUIRE_PRESENCE}, default {@code false}.
 *                            The POS guide v3.0 cut-over: when true, the till's balance
 *                            lookup, its points burn and a checkout with a points part
 *                            refuse the phone-only form ({@code 400 PRESENCE_CODE_REQUIRED}).
 *                            Enabled nowhere today.
 * @param codeTtl             how long an issued code lives (default 2 minutes, at most 10)
 * @param guardEnabled        false turns the wrong-code lockout off (no checks, no counting)
 * @param guardWindow         sliding window wrong codes are counted over (default 15 minutes)
 * @param tillMaxFailures     wrong codes from ONE till (API key or cashier login) within the
 *                            window that lock that till out of presence codes (default 5)
 * @param outletMaxFailures   wrong codes at ONE shop (or, for a till with no shop, one
 *                            merchant) within the window that lock every till there out
 *                            (default 20)
 * @param guardLockDuration   how long a tripped lock lasts (default 30 minutes)
 * @param fallbackMaxEntries  bound on the in-memory lockout store used while Redis is down
 */
@ConfigurationProperties("loyalty.till.presence")
public record TillPresenceProperties(Boolean requirePresence,
                                     Duration codeTtl,
                                     Boolean guardEnabled,
                                     Duration guardWindow,
                                     Integer tillMaxFailures,
                                     Integer outletMaxFailures,
                                     Duration guardLockDuration,
                                     Integer fallbackMaxEntries) {

    /** The longest a code may live: it stands in for the customer being at the counter NOW. */
    static final Duration MAX_CODE_TTL = Duration.ofMinutes(10);

    public TillPresenceProperties {
        requirePresence = requirePresence != null && requirePresence;
        codeTtl = codeTtl == null ? Duration.ofMinutes(2) : codeTtl;
        guardEnabled = guardEnabled == null || guardEnabled;
        guardWindow = guardWindow == null ? Duration.ofMinutes(15) : guardWindow;
        tillMaxFailures = tillMaxFailures == null ? 5 : tillMaxFailures;
        outletMaxFailures = outletMaxFailures == null ? 20 : outletMaxFailures;
        guardLockDuration = guardLockDuration == null ? Duration.ofMinutes(30) : guardLockDuration;
        fallbackMaxEntries = fallbackMaxEntries == null ? 100_000 : fallbackMaxEntries;
        if (codeTtl.compareTo(Duration.ofSeconds(30)) < 0 || codeTtl.compareTo(MAX_CODE_TTL) > 0) {
            throw new IllegalArgumentException(
                    "loyalty.till.presence.code-ttl must be between 30 seconds and 10 minutes (was " + codeTtl + ")");
        }
        if (tillMaxFailures < 1 || outletMaxFailures < 1) {
            throw new IllegalArgumentException(
                    "loyalty.till.presence.till-max-failures and outlet-max-failures must be at least 1");
        }
        if (guardWindow.isNegative() || guardWindow.isZero()
                || guardLockDuration.isNegative() || guardLockDuration.isZero()) {
            throw new IllegalArgumentException(
                    "loyalty.till.presence.guard-window and guard-lock-duration must be positive");
        }
        if (fallbackMaxEntries < 1) {
            throw new IllegalArgumentException(
                    "loyalty.till.presence.fallback-max-entries must be at least 1");
        }
    }

    /** The defaults: switch off, 2-minute codes, 5 wrong per till / 20 per shop in 15 minutes, 30-minute lock. */
    public static TillPresenceProperties defaults() {
        return new TillPresenceProperties(null, null, null, null, null, null, null, null);
    }

    /** The lockout's settings for one kind of identity, in the voucher guard's shape. */
    VoucherGuardProperties guardFor(int maxFailures) {
        return new VoucherGuardProperties(guardEnabled, maxFailures, guardWindow, guardLockDuration,
                fallbackMaxEntries);
    }

    /** Settings for the per-till lockout. */
    public VoucherGuardProperties tillGuard() {
        return guardFor(tillMaxFailures);
    }

    /** Settings for the per-outlet lockout. */
    public VoucherGuardProperties outletGuard() {
        return guardFor(outletMaxFailures);
    }
}

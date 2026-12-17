package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code loyalty.lookups.*}: a per-CALLER budget on the reads that look a
 * customer up by phone number (2026-12-17, "Lookups, QR codes and guess locks
 * are bounded per caller" in CLAUDE.md). The gateway's per-token limiter
 * (50/s, burst 100) still let one till key or staff token test about 4.3
 * million numbers a day.
 *
 * <p>Three kinds of caller, each with its own mode and two FIXED windows (an
 * hour and a day, each from the first lookup in it). A window of {@code 0} is
 * off; a negative one fails the boot. Fields are BOXED with defaults applied
 * here, so a missing key never binds as 0 or OFF.
 *
 * <ul>
 *   <li><b>POS key</b> (a till's API-key token; partners such as GAAP):
 *       {@code watch} by default, because nothing may change for a partner until
 *       a host enforces it with a guide update. Budgets sized for a busy
 *       merchant-wide key: 3000 an hour (50 tills each looking up a customer a
 *       minute) and 30000 a day.</li>
 *   <li><b>Support</b> (the bank's support portal agents, {@code loyalty-support:read}):
 *       {@code watch} by default, for the same reason: every support token comes
 *       through the bank's portal, a partner surface. 300 an hour, 2000 a day.</li>
 *   <li><b>Staff</b> (every other non-customer token: the Foundry portal's
 *       merchant and shop admins, cashiers signed in as people, InnBucks staff):
 *       {@code enforce} by default. 300 an hour is one lookup every 12 seconds
 *       for a whole hour, and 2000 a day four a minute for a full working day:
 *       far above a person serving customers, far below a script.</li>
 * </ul>
 * A plain customer only ever reads their own phone, so is never counted.
 */
@ConfigurationProperties("loyalty.lookups")
public record LookupLimitProperties(LimitMode posKeyMode, Integer posKeyPerHour, Integer posKeyPerDay,
                                    LimitMode staffMode, Integer staffPerHour, Integer staffPerDay,
                                    LimitMode supportMode, Integer supportPerHour, Integer supportPerDay) {

    public LookupLimitProperties {
        posKeyMode = posKeyMode == null ? LimitMode.WATCH : posKeyMode;
        posKeyPerHour = posKeyPerHour == null ? 3000 : posKeyPerHour;
        posKeyPerDay = posKeyPerDay == null ? 30000 : posKeyPerDay;
        staffMode = staffMode == null ? LimitMode.ENFORCE : staffMode;
        staffPerHour = staffPerHour == null ? 300 : staffPerHour;
        staffPerDay = staffPerDay == null ? 2000 : staffPerDay;
        supportMode = supportMode == null ? LimitMode.WATCH : supportMode;
        supportPerHour = supportPerHour == null ? 300 : supportPerHour;
        supportPerDay = supportPerDay == null ? 2000 : supportPerDay;
        if (posKeyPerHour < 0 || posKeyPerDay < 0 || staffPerHour < 0 || staffPerDay < 0
                || supportPerHour < 0 || supportPerDay < 0) {
            throw new IllegalArgumentException(
                    "loyalty.lookups.*-per-hour and *-per-day must be 0 (off) or more");
        }
    }

    /** Every default. */
    public static LookupLimitProperties defaults() {
        return new LookupLimitProperties(null, null, null, null, null, null, null, null, null);
    }
}

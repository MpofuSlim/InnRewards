package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code loyalty.kill-switches.*} (2026-12-18, "Kill switches that act" in
 * CLAUDE.md): how the tenant suspension, an inactive merchant or shop, and the
 * runtime off-switches act. Fields are BOXED with defaults applied here, so the
 * record works with no yaml at all.
 *
 * @param partnerMode    {@code LOYALTY_KILL_SWITCH_PARTNER_MODE} (default {@code watch}):
 *                       how the NEW refusals of this change treat a partner caller (a POS
 *                       key's till token, the partner voucher API, the bank's support
 *                       portal): a suspended tenant, and a switched-off merchant or shop on
 *                       a points earn or burn. {@code watch} counts and warns and lets the
 *                       request go on, because a tenant, merchant or shop switched off
 *                       BEFORE this release (when switching it off did nothing to these
 *                       paths) must not start refusing a partner just because the image was
 *                       rolled. {@code enforce} refuses them like every other caller.
 *                       {@code off} is refused at boot: a partner is never exempt from a
 *                       switch, only watched. The runtime off-switches are NOT subject to
 *                       this: pulling one is always deliberate, so it refuses everyone.
 * @param tenantStatusTtl {@code LOYALTY_KILL_SWITCH_TENANT_STATUS_TTL} (default 10s, at most
 *                       60s): how long a tenant's status is cached per replica. A suspend
 *                       evicts it on the replica that made it; others see it within this.
 * @param switchTtl      {@code LOYALTY_KILL_SWITCH_SWITCH_TTL} (default 5s, at most 10s): how
 *                       long the runtime switches are cached per replica. A change reloads
 *                       them on the replica that made it; others see it within this.
 */
@ConfigurationProperties("loyalty.kill-switches")
public record KillSwitchProperties(LimitMode partnerMode, Duration tenantStatusTtl, Duration switchTtl) {

    static final Duration MAX_TENANT_STATUS_TTL = Duration.ofSeconds(60);
    static final Duration MAX_SWITCH_TTL = Duration.ofSeconds(10);

    public KillSwitchProperties {
        partnerMode = partnerMode == null ? LimitMode.WATCH : partnerMode;
        tenantStatusTtl = tenantStatusTtl == null ? Duration.ofSeconds(10) : tenantStatusTtl;
        switchTtl = switchTtl == null ? Duration.ofSeconds(5) : switchTtl;
        if (partnerMode == LimitMode.OFF) {
            throw new IllegalArgumentException("loyalty.kill-switches.partner-mode must be watch or enforce: "
                    + "a partner is never exempt from a kill switch, only watched");
        }
        if (tenantStatusTtl.isNegative() || tenantStatusTtl.compareTo(MAX_TENANT_STATUS_TTL) > 0) {
            throw new IllegalArgumentException("loyalty.kill-switches.tenant-status-ttl must be between 0 and 60s");
        }
        if (switchTtl.isNegative() || switchTtl.compareTo(MAX_SWITCH_TTL) > 0) {
            throw new IllegalArgumentException("loyalty.kill-switches.switch-ttl must be between 0 and 10s");
        }
    }

    /** Every default. */
    public static KillSwitchProperties defaults() {
        return new KillSwitchProperties(null, null, null);
    }
}

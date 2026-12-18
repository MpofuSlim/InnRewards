package com.innbucks.loyaltyservice.config;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Staging-only features cannot run on a production cell by accident (2026-12-18,
 * "Kill switches that act" in CLAUDE.md).
 *
 * <p>Loyalty could not tell production from staging: both run the same image
 * with the same {@code prod,json} profiles and the same committed
 * {@code cell.zw.env}, and differ only in each host's gitignored local file. So
 * three things meant for staging relied on nobody copying a line to production:
 * <ul>
 *   <li>{@code LOYALTY_VOUCHER_PARTNER_FUNDING=SIMULATED}: partner vouchers issued
 *       with NO money moved;</li>
 *   <li>{@code LOYALTY_PUBLIC_TEST_ENABLED=true}: {@code /loyalty/public/**}, which
 *       reads and spends any phone's points;</li>
 *   <li>partner registration in a RETIRED mode that still mints sessions
 *       ({@code innbucks}, {@code veengu}: anyone holding any customer's token
 *       registers any other customer's phone and spends it).</li>
 * </ul>
 *
 * <p>{@code LOYALTY_PRODUCTION=true} (property {@code loyalty.production}, default
 * {@code false}) now says "this cell is production", and with it set the service
 * REFUSES TO BOOT while any of the three is on, unless that feature's own opt-in
 * is also set ({@code LOYALTY_VOUCHER_PARTNER_SIMULATED_FUNDING_PRODUCTION_ALLOWED},
 * {@code LOYALTY_PUBLIC_TEST_PRODUCTION_ALLOWED},
 * {@code LOYALTY_PARTNER_REGISTRATION_RETIRED_MODE_PRODUCTION_ALLOWED}), the way
 * ticketing's {@code DEVICE_SECURITY_TEST_OTP_PRODUCTION_ALLOWED} works. An opt-in
 * in use logs a WARN at every boot and reads 1 on
 * {@code loyalty.production.test_feature{feature}}.
 *
 * <p><b>Why refuse the boot, and why that cannot take a healthy production down
 * by surprise:</b> the flag defaults to false, so nothing changes on any host
 * until an operator sets it, deliberately, in production's local file. If that
 * production happens to run one of the three, the new pod refuses to start with
 * an ERROR naming it, and a rolling update keeps the old pod serving: the
 * operator sees it at the moment they are looking. Each of the three is a
 * money or account-takeover hole, so an ERROR line alone on a live production
 * is not enough. Staging never sets the flag and boots exactly as before.
 */
@Configuration
@Slf4j
public class ProductionInterlocks {

    static final String METER = "loyalty.production.test_feature";
    static final Set<String> RETIRED_SESSION_MODES = Set.of("innbucks", "veengu");

    /** One staging-only feature: its tag, whether it is on, whether production allows it, and the words. */
    record Feature(String tag, boolean on, boolean allowed, String what, String optIn) {
    }

    private final Environment env;
    private final VoucherPartnerProperties partner;
    private final MeterRegistry meters;

    @Autowired
    public ProductionInterlocks(Environment env, VoucherPartnerProperties partner,
                                ObjectProvider<MeterRegistry> meters) {
        this(env, partner, meters.getIfAvailable());
    }

    ProductionInterlocks(Environment env, VoucherPartnerProperties partner, MeterRegistry meters) {
        this.env = env;
        this.partner = partner;
        this.meters = meters;
    }

    @PostConstruct
    void refuseStagingFeaturesOnProduction() {
        boolean production = flag("loyalty.production");
        List<Feature> features = features();
        Map<String, Integer> running = new LinkedHashMap<>();
        List<String> refused = new ArrayList<>();
        for (Feature f : features) {
            boolean onInProduction = production && f.on();
            if (onInProduction && !f.allowed()) {
                refused.add(f.what() + " (allow it only on purpose with " + f.optIn() + "=true)");
            }
            running.put(f.tag(), onInProduction && f.allowed() ? 1 : 0);
            if (onInProduction && f.allowed()) {
                log.warn("PRODUCTION cell running a staging-only feature by explicit opt-in ({}=true): {}. "
                        + "Clear it when it is no longer needed.", f.optIn(), f.what());
            }
        }
        if (meters != null) {
            running.forEach((tag, value) -> Gauge.builder(METER, () -> value)
                    .tag("feature", tag)
                    .description("1 while a staging-only feature runs on a production cell by explicit opt-in")
                    .register(meters));
        }
        if (!refused.isEmpty()) {
            String message = "Refusing to start: LOYALTY_PRODUCTION=true and " + String.join("; ", refused) + ".";
            log.error(message);
            throw new IllegalStateException(message);
        }
        if (production) {
            log.info("This cell is PRODUCTION (LOYALTY_PRODUCTION=true): no staging-only feature is on.");
        }
    }

    List<Feature> features() {
        boolean registration = flag("loyalty.registration.partner.enabled");
        String mode = env.getProperty("loyalty.registration.partner.auth-mode", "assertion")
                .strip().toLowerCase(Locale.ROOT);
        return List.of(
                new Feature("simulated_funding", partner != null && partner.simulatedFunding(),
                        flag("loyalty.production-allowed.simulated-funding"),
                        "partner voucher funding is SIMULATED (LOYALTY_VOUCHER_PARTNER_FUNDING=SIMULATED): "
                                + "vouchers would be issued with no money moved",
                        "LOYALTY_VOUCHER_PARTNER_SIMULATED_FUNDING_PRODUCTION_ALLOWED"),
                new Feature("public_test", flag("loyalty.public-test.enabled"),
                        flag("loyalty.production-allowed.public-test"),
                        "the public test surface is enabled (LOYALTY_PUBLIC_TEST_ENABLED=true): "
                                + "/loyalty/public/** reads and spends any phone's points",
                        "LOYALTY_PUBLIC_TEST_PRODUCTION_ALLOWED"),
                new Feature("retired_registration_mode", registration && RETIRED_SESSION_MODES.contains(mode),
                        flag("loyalty.production-allowed.retired-registration-mode"),
                        "partner registration runs in the RETIRED '" + mode + "' mode "
                                + "(LOYALTY_PARTNER_REGISTRATION_AUTH_MODE), which mints sessions on a proof "
                                + "that does not hold",
                        "LOYALTY_PARTNER_REGISTRATION_RETIRED_MODE_PRODUCTION_ALLOWED"));
    }

    private boolean flag(String key) {
        String raw = env.getProperty(key);
        return raw != null && "true".equalsIgnoreCase(raw.strip());
    }
}

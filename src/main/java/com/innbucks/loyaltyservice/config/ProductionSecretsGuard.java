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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Refuses to boot under a real DEPLOYMENT profile if any sensitive secret still
 * holds its {@code change-me-*} placeholder default from {@code application.yaml},
 * or if the HS256 signing key is too short. It's far too easy to deploy a
 * service with the JWT or HMAC secret unchanged; this fails fast at startup so
 * that mistake never reaches the wire.
 *
 * <p>"Deployment" = an active-profile set containing NO {@code dev/test/it/local}
 * profile (e.g. {@code prod}, {@code uat}, {@code staging}). A02-M3: this now
 * includes an EMPTY profile set — a container launched without
 * {@code SPRING_PROFILES_ACTIVE} is treated as a deployment and fails closed on
 * placeholder secrets instead of silently booting on them. Local dev / a stray
 * {@code java -jar} must opt out explicitly with a dev/test/local profile.
 * Stronger than gating on {@code prod} alone: a staging box, or a manifest that
 * sets some non-prod deployment profile, is covered too.
 */
@Configuration
@Slf4j
public class ProductionSecretsGuard {

    // Add to this list when new sensitive properties land. Keep it tight —
    // only secrets whose disclosure would compromise the service, not every
    // tunable.
    private static final List<String> SECRETS_TO_CHECK = List.of(
            "jwt.secret",
            "innbucks.internal-api-token",
            "loyalty.voucher.secret",
            "loyalty.qr.secret",
            "whatsapp.api-key",
            // Shared key for POST /loyalty/partner/registrations in key mode.
            // BLANK is legitimate and means the mode is unusable (503) — that is
            // the fail-safe state, and blank contains no placeholder marker, so
            // it passes here. What must never boot is a placeholder value, which
            // is non-blank and would make the endpoint believe itself
            // provisioned while accepting a secret that is in the repo.
            "loyalty.registration.partner.key"
    );

    private static final String PLACEHOLDER_MARKER = "change-me";

    // Placeholder secrets are tolerated only under these (local dev + test) profiles.
    private static final Set<String> NON_DEPLOYMENT_PROFILES = Set.of("dev", "test", "it", "local");

    // HS256 requires a >= 32-byte key (Keys.hmacShaKeyFor throws below that);
    // fail fast at boot rather than at the first token sign.
    private static final int MIN_JWT_SECRET_LENGTH = 32;

    // The partner registration key is a bearer credential for "register any
    // phone". 32 chars matches the JWT floor and what `openssl rand -base64 48`
    // produces comfortably.
    private static final int MIN_PARTNER_KEY_LENGTH = 32;

    /**
     * FC-81: the length below which a secret is WEAK, per key. Weak is logged
     * (an ERROR naming the key, never its value or length) and counted on the
     * gauge {@value #WEAK_SECRET_METER}{key}, never refused: a live cell may run
     * with a shorter value than these today, and refusing it would take the
     * service down at its next restart. What was refused before FC-81 is still
     * refused (a placeholder, a blank Redis password, a JWT secret under 32, a
     * partner key of 1 to 31 characters).
     *
     * <ul>
     *   <li>32 for every key WE generate: the HS256 JWT secret, the internal
     *       token, the voucher and QR HMAC keys, the partner registration key
     *       (32 characters of {@code openssl rand -base64 48} is far above the
     *       256 bits an HMAC-SHA256 key needs);</li>
     *   <li>16 for the two we do not choose the format of: the WhatsApp gateway's
     *       API key (issued by the gateway) and the Redis password.</li>
     * </ul>
     *
     * A value of at least that length is still weak when it uses fewer than
     * {@value #MIN_DISTINCT_CHARACTERS} distinct characters ({@code aaaa…},
     * {@code 0123012301230123…}). A blank value is weak only for keys that must
     * be set: blank turns the WhatsApp fallback and the partner key mode OFF.
     */
    static final Map<String, Integer> MIN_SECRET_LENGTHS = minLengths();

    static final int MIN_DISTINCT_CHARACTERS = 10;

    static final String WEAK_SECRET_METER = "loyalty.secrets.weak";

    /** Keys whose blank value means "feature off", not a weak secret. */
    private static final Set<String> BLANK_MEANS_OFF = Set.of("whatsapp.api-key", "loyalty.registration.partner.key");

    private static Map<String, Integer> minLengths() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("jwt.secret", 32);
        m.put("innbucks.internal-api-token", 32);
        m.put("loyalty.voucher.secret", 32);
        m.put("loyalty.qr.secret", 32);
        m.put("loyalty.registration.partner.key", 32);
        m.put("whatsapp.api-key", 16);
        m.put("spring.data.redis.password", 16);
        return java.util.Collections.unmodifiableMap(m);
    }

    private final Environment env;
    private final MeterRegistry meters;

    @Autowired
    public ProductionSecretsGuard(Environment env, ObjectProvider<MeterRegistry> meters) {
        this.env = env;
        this.meters = meters.getIfAvailable();
    }

    ProductionSecretsGuard(Environment env) {
        this(env, (MeterRegistry) null);
    }

    ProductionSecretsGuard(Environment env, MeterRegistry meters) {
        this.env = env;
        this.meters = meters;
    }

    @PostConstruct
    void verifyNoPlaceholderSecrets() {
        String[] active = env.getActiveProfiles();
        // A02-M3: fail-CLOSED. Deployment = the active-profile set contains NO
        // non-deployment (dev/test/it/local) profile — which now INCLUDES the
        // EMPTY set. A container launched without SPRING_PROFILES_ACTIVE is
        // treated as a deployment and must not boot on change-me placeholders;
        // local dev / a stray `java -jar` must opt out explicitly with a
        // dev/test/local profile. Every @SpringBootTest already sets an explicit
        // test/it profile, so the suite is unaffected.
        boolean deployment = Arrays.stream(active).noneMatch(NON_DEPLOYMENT_PROFILES::contains);
        if (!deployment) {
            log.info("Secrets guard skipped (non-deployment profile: {})", Arrays.toString(active));
            return;
        }

        List<String> offenders = new ArrayList<>();
        for (String key : SECRETS_TO_CHECK) {
            String value = env.getProperty(key);
            if (value != null && value.contains(PLACEHOLDER_MARKER)) {
                offenders.add(key);
            }
        }
        String jwt = env.getProperty("jwt.secret");
        if (jwt != null && jwt.length() < MIN_JWT_SECRET_LENGTH && !offenders.contains("jwt.secret")) {
            offenders.add("jwt.secret (too short: needs >= " + MIN_JWT_SECRET_LENGTH + " chars)");
        }
        // A02: Redis holds session-revocation + rate-limit state. If this service
        // is configured against Redis but the password is blank under a
        // deployment profile, refuse to boot — require Redis AUTH. compose/k8s
        // already provide REDIS_PASSWORD; this makes a forgotten one fail fast
        // instead of silently running an unauthenticated Redis that an
        // in-cluster attacker could use to tamper with revocation state.
        String redisPassword = env.getProperty("spring.data.redis.password");
        if (redisPassword != null && redisPassword.isBlank()) {
            offenders.add("spring.data.redis.password (blank — Redis AUTH required under deployment)");
        }
        // A short partner key is the whole security of key mode: hold it and you
        // can register any phone number on the platform. Blank stays allowed —
        // that is the feature switched off — but a token someone could guess
        // must not reach production.
        String partnerKey = env.getProperty("loyalty.registration.partner.key");
        if (partnerKey != null && !partnerKey.isBlank() && partnerKey.length() < MIN_PARTNER_KEY_LENGTH
                && !offenders.contains("loyalty.registration.partner.key")) {
            offenders.add("loyalty.registration.partner.key (too short: needs >= "
                    + MIN_PARTNER_KEY_LENGTH + " chars)");
        }
        if (!offenders.isEmpty()) {
            reportWeakSecrets();
            throw new IllegalStateException(
                    "Refusing to start under deployment profile " + Arrays.toString(active) +
                    ": these secrets still hold placeholder/weak values: " + offenders +
                    ". Override them via env vars (JWT_SECRET, INTERNAL_API_TOKEN, " +
                    "LOYALTY_VOUCHER_SECRET, LOYALTY_QR_SECRET) before deploying."
            );
        }
        reportWeakSecrets();
        log.info("Secrets guard passed for profile {} ({} keys verified)",
                Arrays.toString(active), SECRETS_TO_CHECK.size());
    }

    /**
     * FC-81: logs every weak secret by NAME and sets its gauge to 1 (0 for a
     * strong one), so an alert on {@code max(loyalty_secrets_weak) > 0} finds
     * the cell. Never throws, never prints a value or a length.
     *
     * @return the keys found weak, in {@link #MIN_SECRET_LENGTHS} order
     */
    List<String> reportWeakSecrets() {
        List<String> weak = new ArrayList<>();
        for (Map.Entry<String, Integer> e : MIN_SECRET_LENGTHS.entrySet()) {
            String key = e.getKey();
            String reason = weakness(key, env.getProperty(key), e.getValue());
            if (reason != null) {
                weak.add(key);
                log.error("SECRET WEAK: {} {}. Replace it with a value from `openssl rand -base64 48` "
                        + "(the service still starts).", key, reason);
            }
            if (meters != null) {
                int value = reason == null ? 0 : 1;
                Gauge.builder(WEAK_SECRET_METER, () -> value)
                        .description("1 when the named secret is shorter than its floor or has too few distinct "
                                + "characters (FC-81); 0 otherwise")
                        .tag("key", key)
                        .register(meters);
            }
        }
        return weak;
    }

    /** Why {@code value} is weak for {@code key}, or null when it is not. Never mentions the value. */
    static String weakness(String key, String value, int minLength) {
        if (value == null || value.isBlank()) {
            return BLANK_MEANS_OFF.contains(key) ? null : "is blank";
        }
        if (value.contains(PLACEHOLDER_MARKER)) {
            return "still holds its placeholder";
        }
        if (value.length() < minLength) {
            return "is shorter than " + minLength + " characters";
        }
        if (value.chars().distinct().count() < MIN_DISTINCT_CHARACTERS) {
            return "uses fewer than " + MIN_DISTINCT_CHARACTERS + " different characters";
        }
        return null;
    }
}

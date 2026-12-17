package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code loyalty.qr-limits.*}: bounds on QR codes (2026-12-17, "Lookups, QR
 * codes and guess locks are bounded per caller" in CLAUDE.md). A QR's TTL had
 * no upper bound ({@code max(30, ttlSeconds)}), one issuer could keep any number
 * of QR codes live, and every consume of an unknown token wrote a fraud row.
 *
 * <p>Kept apart from {@link LoyaltyProperties}'s {@code qr} record (built
 * positionally in many tests). Fields are BOXED with defaults applied here.
 *
 * @param tillMode            {@code LOYALTY_QR_TILL_LIMITS} (default watch): the TTL cap and the
 *                            live-QR cap for every issuer that is not a plain customer. A till's
 *                            supervisor issues merchant QRs (POS guide v2.6), so this is a partner
 *                            surface: counted only until a host enforces it with a guide update.
 * @param customerMode        {@code LOYALTY_QR_CUSTOMER_LIMITS} (default enforce): the same caps for
 *                            a plain customer's transfer QR (the Super app).
 * @param maxTtlSeconds       {@code LOYALTY_QR_MAX_TTL_SECONDS} (default 900): a requested
 *                            {@code ttlSeconds} above it is lowered to it (enforce) or counted
 *                            (watch). Never refused. At least 30. The configured default TTL
 *                            ({@code loyalty.qr.ttl-seconds}) is never lowered.
 * @param maxLivePerIssuer    {@code LOYALTY_QR_MAX_LIVE_PER_ISSUER} (default 50): the most QR codes
 *                            one issuer may have unused and unexpired; 0 = no cap.
 *                            {@code 429 QR_LIMIT_REACHED} when enforced.
 * @param missEvidencePerHour {@code LOYALTY_QR_MISS_EVIDENCE_PER_HOUR} (default 20): the most
 *                            QR_NOT_FOUND fraud rows one caller's unknown-token consumes write per
 *                            hour; past it the same 404 is answered and no row is written. 0 = no cap.
 */
@ConfigurationProperties("loyalty.qr-limits")
public record QrLimitProperties(LimitMode tillMode, LimitMode customerMode, Integer maxTtlSeconds,
                                Integer maxLivePerIssuer, Integer missEvidencePerHour) {

    public QrLimitProperties {
        tillMode = tillMode == null ? LimitMode.WATCH : tillMode;
        customerMode = customerMode == null ? LimitMode.ENFORCE : customerMode;
        maxTtlSeconds = maxTtlSeconds == null ? 900 : maxTtlSeconds;
        maxLivePerIssuer = maxLivePerIssuer == null ? 50 : maxLivePerIssuer;
        missEvidencePerHour = missEvidencePerHour == null ? 20 : missEvidencePerHour;
        if (maxTtlSeconds < 30) {
            throw new IllegalArgumentException("loyalty.qr-limits.max-ttl-seconds must be at least 30");
        }
        if (maxLivePerIssuer < 0 || missEvidencePerHour < 0) {
            throw new IllegalArgumentException(
                    "loyalty.qr-limits.max-live-per-issuer and miss-evidence-per-hour must be 0 (off) or more");
        }
    }

    /** Every default. */
    public static QrLimitProperties defaults() {
        return new QrLimitProperties(null, null, null, null, null);
    }
}

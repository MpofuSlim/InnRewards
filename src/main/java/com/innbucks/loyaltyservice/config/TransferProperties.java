package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * {@code loyalty.transfer.*} — the limits on a customer-to-customer points
 * transfer ({@code POST /loyalty/transfer} and the transfer QR), FC-84
 * (security review 2026-12-08).
 *
 * <p>A transfer is the one write a customer aims at ANY phone number: it creates
 * an account and a wallet for an unknown number and sends that number a
 * "you received points" message. Without a floor and a count, 0.00004 points
 * (stored as 0) bought a free message and a new account per call.
 *
 * <p>Kept apart from {@link LoyaltyProperties}, whose record is built
 * positionally in many tests. Fields are BOXED with defaults applied here, so a
 * missing key never binds as 0.
 *
 * @param minPoints   the smallest transfer, in whole points (default 1)
 * @param maxPerWindow transfers one sender's wallet may make within {@code window}
 *                    (default 20); non-positive turns the count off
 * @param window      the sliding window the count is taken over (default 24h)
 */
@ConfigurationProperties("loyalty.transfer")
public record TransferProperties(BigDecimal minPoints, Integer maxPerWindow, Duration window) {

    public TransferProperties {
        minPoints = minPoints == null ? BigDecimal.ONE : minPoints;
        maxPerWindow = maxPerWindow == null ? 20 : maxPerWindow;
        window = window == null ? Duration.ofHours(24) : window;
        if (minPoints.signum() <= 0 || minPoints.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException(
                    "loyalty.transfer.min-points must be a whole number of at least 1 (was " + minPoints + ")");
        }
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("loyalty.transfer.window must be positive");
        }
    }

    /** The defaults: at least 1 whole point, 20 transfers a sender per 24 hours. */
    public static TransferProperties defaults() {
        return new TransferProperties(null, null, null);
    }
}

package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * {@code loyalty.transfer.*} — the limits on a customer-to-customer points
 * transfer ({@code POST /loyalty/transfer} and the transfer QR), FC-84
 * (security review 2026-12-08), and the value limits (2026-12-16).
 *
 * <p>A transfer is the one write a customer aims at ANY phone number: it creates
 * an account and a wallet for an unknown number and sends that number a
 * "you received points" message. Without a floor and a count, 0.00004 points
 * (stored as 0) bought a free message and a new account per call. Without a
 * value limit, the count of 20 a day still let one sender move any amount.
 *
 * <p>Kept apart from {@link LoyaltyProperties}, whose record is built
 * positionally in many tests. Fields are BOXED with defaults applied here, so a
 * missing key never binds as 0.
 *
 * @param minPoints            the smallest transfer, in whole points (default 1)
 * @param maxPerWindow         transfers one sender's wallet may make within {@code window}
 *                             (default 20); non-positive turns the count off
 * @param window               the sliding window the count and the value window are taken over
 *                             (default 24h)
 * @param valueLimits          {@code LOYALTY_TRANSFER_VALUE_LIMITS}: how the two value limits below
 *                             run, {@code watch} by default (2026-12-16): counted and logged,
 *                             nothing refused until a host enforces them with a guide update
 * @param maxPointsPerTransfer {@code LOYALTY_TRANSFER_MAX_POINTS_PER_TRANSFER}: the most one
 *                             transfer may move, in whole points (default 50000)
 * @param maxPointsPerWindow   {@code LOYALTY_TRANSFER_MAX_POINTS_PER_WINDOW}: the most one sender's
 *                             wallet may send within {@code window}, in whole points (default 100000)
 */
@ConfigurationProperties("loyalty.transfer")
public record TransferProperties(BigDecimal minPoints, Integer maxPerWindow, Duration window,
                                 LimitMode valueLimits, BigDecimal maxPointsPerTransfer,
                                 BigDecimal maxPointsPerWindow) {

    // Bound explicitly: with a second constructor below, Spring Boot cannot pick
    // the record's own one by itself.
    @ConstructorBinding
    public TransferProperties {
        minPoints = minPoints == null ? BigDecimal.ONE : minPoints;
        maxPerWindow = maxPerWindow == null ? 20 : maxPerWindow;
        window = window == null ? Duration.ofHours(24) : window;
        valueLimits = valueLimits == null ? LimitMode.WATCH : valueLimits;
        maxPointsPerTransfer = maxPointsPerTransfer == null ? new BigDecimal("50000") : maxPointsPerTransfer;
        maxPointsPerWindow = maxPointsPerWindow == null ? new BigDecimal("100000") : maxPointsPerWindow;
        if (minPoints.signum() <= 0 || minPoints.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException(
                    "loyalty.transfer.min-points must be a whole number of at least 1 (was " + minPoints + ")");
        }
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("loyalty.transfer.window must be positive");
        }
        requireWholePositive("max-points-per-transfer", maxPointsPerTransfer);
        requireWholePositive("max-points-per-window", maxPointsPerWindow);
        if (maxPointsPerTransfer.compareTo(minPoints) < 0) {
            throw new IllegalArgumentException("loyalty.transfer.max-points-per-transfer ("
                    + maxPointsPerTransfer.toPlainString() + ") is below min-points ("
                    + minPoints.toPlainString() + "): no transfer could ever pass");
        }
    }

    /**
     * The FC-84 three alone; the value limits take their defaults. Kept for the
     * callers and tests written before the value limits existed.
     */
    public TransferProperties(BigDecimal minPoints, Integer maxPerWindow, Duration window) {
        this(minPoints, maxPerWindow, window, null, null, null);
    }

    private static void requireWholePositive(String key, BigDecimal value) {
        if (value.signum() <= 0 || value.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("loyalty.transfer." + key
                    + " must be a whole number of at least 1 (was " + value.toPlainString()
                    + "); switch the value limits off with value-limits: off");
        }
    }

    /** The defaults: at least 1 whole point, 20 transfers a sender per 24 hours, value limits in watch mode. */
    public static TransferProperties defaults() {
        return new TransferProperties(null, null, null, null, null, null);
    }
}

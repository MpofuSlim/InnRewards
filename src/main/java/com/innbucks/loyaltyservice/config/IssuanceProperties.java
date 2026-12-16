package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * {@code loyalty.issuance.*}: the ceilings and budgets on points ISSUANCE
 * (every earn through the rules engine), checked by {@code IssuanceGuard}
 * (2026-12-16). Bots were found abusing loyalty programmes, and an earn had no
 * value ceiling: its amount was unbounded (below 10^12), any type could be
 * posted, the rule and campaign multipliers stacked to about 10^7 points per
 * USD, and nothing bounded what one poster, shop or merchant issued in a day.
 *
 * <p>Every check has its own {@link LimitMode}, {@code watch} by default
 * (owner decision, 2026-12-16): partners integrating against a cell must see no
 * change until a host enforces a check with a guide update. The numbers are
 * placeholders the owner will set.
 *
 * <p>Kept apart from {@link LoyaltyProperties}, whose record is built
 * positionally in many tests. Fields are BOXED with defaults applied here, so a
 * missing key never binds as 0 or OFF by accident. A ceiling or budget must be
 * positive: switching a check off is {@code off}, never 0.
 *
 * @param typeCheck          {@code LOYALTY_EARN_TYPE_CHECK}: an earn whose type is TRANSFER,
 *                           REDEMPTION or ADJUSTMENT ({@code 400 EARN_TYPE_NOT_ALLOWED}); also
 *                           a merchant QR, rule or campaign set up for one of them
 * @param saleCeilingCheck   {@code LOYALTY_EARN_SALE_CEILING_CHECK}: a sale whose USD (base)
 *                           value is above {@code maxSaleBaseAmount} ({@code 400 SALE_AMOUNT_TOO_LARGE})
 * @param maxSaleBaseAmount  {@code LOYALTY_EARN_MAX_SALE_BASE_AMOUNT}, default 10000 (USD)
 * @param pointsCeilingCheck {@code LOYALTY_EARN_POINTS_CEILING_CHECK}: an earn of more than
 *                           {@code maxPointsPerEarn} points ({@code 400 EARN_TOO_LARGE})
 * @param maxPointsPerEarn   {@code LOYALTY_EARN_MAX_POINTS_PER_EARN}, default 1000000
 * @param rateCeilingCheck   {@code LOYALTY_EARN_RATE_CEILING_CHECK}: an earn whose effective
 *                           rate (points per USD: the rule's points per unit times its
 *                           multiplier times the campaign's) is above {@code maxEffectiveRate}
 *                           ({@code 400 EARN_RATE_TOO_HIGH})
 * @param maxEffectiveRate   {@code LOYALTY_EARN_MAX_EFFECTIVE_RATE}, default 1000
 * @param budgetCheck        {@code LOYALTY_ISSUANCE_BUDGET_CHECK}: points issued in {@code window}
 *                           by one poster, one shop or one merchant, plus this earn, above
 *                           its budget ({@code 429 ISSUANCE_LIMIT_REACHED})
 * @param window             {@code LOYALTY_ISSUANCE_WINDOW}, default PT24H: the rolling window
 *                           the budgets are summed over
 * @param posterBudget       {@code LOYALTY_ISSUANCE_POSTER_BUDGET}, default 2000000
 * @param shopBudget         {@code LOYALTY_ISSUANCE_SHOP_BUDGET}, default 2000000
 * @param merchantBudget     {@code LOYALTY_ISSUANCE_MERCHANT_BUDGET}, default 20000000
 */
@ConfigurationProperties("loyalty.issuance")
public record IssuanceProperties(LimitMode typeCheck,
                                 LimitMode saleCeilingCheck,
                                 BigDecimal maxSaleBaseAmount,
                                 LimitMode pointsCeilingCheck,
                                 BigDecimal maxPointsPerEarn,
                                 LimitMode rateCeilingCheck,
                                 BigDecimal maxEffectiveRate,
                                 LimitMode budgetCheck,
                                 Duration window,
                                 BigDecimal posterBudget,
                                 BigDecimal shopBudget,
                                 BigDecimal merchantBudget) {

    public IssuanceProperties {
        typeCheck = typeCheck == null ? LimitMode.WATCH : typeCheck;
        saleCeilingCheck = saleCeilingCheck == null ? LimitMode.WATCH : saleCeilingCheck;
        maxSaleBaseAmount = maxSaleBaseAmount == null ? new BigDecimal("10000") : maxSaleBaseAmount;
        pointsCeilingCheck = pointsCeilingCheck == null ? LimitMode.WATCH : pointsCeilingCheck;
        maxPointsPerEarn = maxPointsPerEarn == null ? new BigDecimal("1000000") : maxPointsPerEarn;
        rateCeilingCheck = rateCeilingCheck == null ? LimitMode.WATCH : rateCeilingCheck;
        maxEffectiveRate = maxEffectiveRate == null ? new BigDecimal("1000") : maxEffectiveRate;
        budgetCheck = budgetCheck == null ? LimitMode.WATCH : budgetCheck;
        window = window == null ? Duration.ofHours(24) : window;
        posterBudget = posterBudget == null ? new BigDecimal("2000000") : posterBudget;
        shopBudget = shopBudget == null ? new BigDecimal("2000000") : shopBudget;
        merchantBudget = merchantBudget == null ? new BigDecimal("20000000") : merchantBudget;
        requirePositive("max-sale-base-amount", maxSaleBaseAmount);
        requirePositive("max-points-per-earn", maxPointsPerEarn);
        requirePositive("max-effective-rate", maxEffectiveRate);
        requirePositive("poster-budget", posterBudget);
        requirePositive("shop-budget", shopBudget);
        requirePositive("merchant-budget", merchantBudget);
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("loyalty.issuance.window must be positive (was " + window + ")");
        }
    }

    private static void requirePositive(String key, BigDecimal value) {
        if (value.signum() <= 0) {
            throw new IllegalArgumentException("loyalty.issuance." + key
                    + " must be positive (was " + value.toPlainString() + "); switch a check off with off, not 0");
        }
    }

    /** The shipped defaults: every check in WATCH, the placeholder numbers. */
    public static IssuanceProperties defaults() {
        return new IssuanceProperties(null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** Every check OFF (the numbers at their defaults): what a service built by hand in a test gets. */
    public static IssuanceProperties allOff() {
        return new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.OFF, null,
                LimitMode.OFF, null, LimitMode.OFF, null, null, null, null);
    }
}

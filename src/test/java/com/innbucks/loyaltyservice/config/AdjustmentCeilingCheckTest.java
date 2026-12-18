package com.innbucks.loyaltyservice.config;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An adjustment ceiling of 0, below 0 or blank used to mean NO ceiling; it now
 * refuses the boot (2026-12-18). The shipped defaults are positive, so a host
 * that never set either key boots as before.
 */
class AdjustmentCeilingCheckTest {

    private static LoyaltyProperties.Adjustment adj(String per, String daily) {
        return new LoyaltyProperties.Adjustment(per == null ? null : new BigDecimal(per),
                daily == null ? null : new BigDecimal(daily));
    }

    @Test
    void theShippedDefaults_andAnyPositiveValues_boot() {
        assertThat(AdjustmentCeilingCheck.problems(adj("5000", "20000"))).isEmpty();
        assertThat(AdjustmentCeilingCheck.problems(adj("1", "1000000000"))).isEmpty();
    }

    @Test
    void zeroNegativeOrBlank_isRefused_namingTheKey() {
        assertThat(AdjustmentCeilingCheck.problems(adj("0", "20000")))
                .singleElement().asString()
                .contains("LOYALTY_MAX_PER_ADJUSTMENT").contains("is 0").contains("'adjustments' runtime switch");
        assertThat(AdjustmentCeilingCheck.problems(adj("5000", "-1")))
                .singleElement().asString().contains("LOYALTY_MAX_DAILY_ADJUSTMENT_PER_OPERATOR");
        assertThat(AdjustmentCeilingCheck.problems(adj(null, null))).hasSize(2)
                .allSatisfy(p -> assertThat(p).contains("is blank"));
        assertThat(AdjustmentCeilingCheck.problems(null)).hasSize(2);
    }
}

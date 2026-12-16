package com.innbucks.loyaltyservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The 2026-12-16 message keys bind through Spring Boot's own
 * {@code @ConfigurationProperties} binding, as the shipped {@code application.yaml}
 * writes them, and a missing key takes its default, never 0 (which would switch
 * a cap or budget off).
 *
 * <p>Through the real binder on purpose: a nested record with more than one
 * public constructor is NOT bound by Spring Boot unless its canonical one carries
 * {@code @ConstructorBinding}; it silently keeps its defaults instead.
 */
class MessageLimitsBindingTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LoyaltyConfig.class);

    @Test
    void theMessageKeys_bind_andMissingOnesDefault() {
        runner.withPropertyValues("loyalty.messages.local-mobile-only=false",
                        "loyalty.messages.recipient-budget=7", "loyalty.messages.window=12h")
                .run(ctx -> {
                    MessageProperties p = ctx.getBean(MessageProperties.class);
                    assertThat(p.localMobileOnly()).isFalse();
                    assertThat(p.recipientBudget()).isEqualTo(7);
                    assertThat(p.merchantBudget()).isEqualTo(10000);
                    assertThat(p.window()).isEqualTo(Duration.ofHours(12));
                });
    }

    @Test
    void theAdjustmentKeys_bind_theCeilingsAndTheCountCaps() {
        runner.withPropertyValues("loyalty.adjustment.max-per-adjustment=700",
                        "loyalty.adjustment.max-daily-per-operator=9000",
                        "loyalty.adjustment.max-count-per-operator=3")
                .run(ctx -> {
                    LoyaltyProperties.Adjustment a = ctx.getBean(LoyaltyProperties.class).adjustment();
                    assertThat(a.maxPerAdjustment()).isEqualByComparingTo("700");
                    assertThat(a.maxDailyPerOperator()).isEqualByComparingTo("9000");
                    assertThat(a.maxCountPerOperator()).isEqualTo(3);
                    assertThat(a.maxCountPerCustomer()).isEqualTo(10);
                });
    }
}

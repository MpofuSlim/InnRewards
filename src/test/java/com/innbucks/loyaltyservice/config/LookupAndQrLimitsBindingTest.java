package com.innbucks.loyaltyservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The 2026-12-17 keys ({@code loyalty.lookups.*}, {@code loyalty.qr-limits.*})
 * bind through Spring Boot's real binder, modes in any letter case, a missing
 * key takes its default (never 0 or OFF), a bad value fails the boot, and the
 * shipped {@code application.yaml} names every key with its env variable and the
 * default this record applies.
 */
class LookupAndQrLimitsBindingTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LoyaltyConfig.class);

    @Test
    void theLookupKeys_bind_andMissingOnesDefault() {
        runner.withPropertyValues("loyalty.lookups.pos-key-mode=ENFORCE",
                        "loyalty.lookups.pos-key-per-hour=10",
                        "loyalty.lookups.staff-mode=off",
                        "loyalty.lookups.support-per-day=0")
                .run(ctx -> {
                    LookupLimitProperties p = ctx.getBean(LookupLimitProperties.class);
                    assertThat(p.posKeyMode()).isEqualTo(LimitMode.ENFORCE);
                    assertThat(p.posKeyPerHour()).isEqualTo(10);
                    assertThat(p.posKeyPerDay()).isEqualTo(30000);
                    assertThat(p.staffMode()).isEqualTo(LimitMode.OFF);
                    assertThat(p.staffPerHour()).isEqualTo(300);
                    assertThat(p.staffPerDay()).isEqualTo(2000);
                    assertThat(p.supportMode()).isEqualTo(LimitMode.WATCH);
                    assertThat(p.supportPerHour()).isEqualTo(300);
                    assertThat(p.supportPerDay()).isZero();
                });
    }

    @Test
    void theLookupDefaults_watchPartners_andEnforceStaff() {
        runner.run(ctx -> {
            LookupLimitProperties p = ctx.getBean(LookupLimitProperties.class);
            assertThat(p).isEqualTo(LookupLimitProperties.defaults());
            assertThat(p.posKeyMode()).isEqualTo(LimitMode.WATCH);
            assertThat(p.supportMode()).isEqualTo(LimitMode.WATCH);
            assertThat(p.staffMode()).isEqualTo(LimitMode.ENFORCE);
        });
    }

    @Test
    void theQrKeys_bind_andMissingOnesDefault() {
        runner.withPropertyValues("loyalty.qr-limits.till-mode=enforce",
                        "loyalty.qr-limits.max-ttl-seconds=600",
                        "loyalty.qr-limits.miss-evidence-per-hour=0")
                .run(ctx -> {
                    QrLimitProperties p = ctx.getBean(QrLimitProperties.class);
                    assertThat(p.tillMode()).isEqualTo(LimitMode.ENFORCE);
                    assertThat(p.customerMode()).isEqualTo(LimitMode.ENFORCE);
                    assertThat(p.maxTtlSeconds()).isEqualTo(600);
                    assertThat(p.maxLivePerIssuer()).isEqualTo(50);
                    assertThat(p.missEvidencePerHour()).isZero();
                });
    }

    @Test
    void theQrDefaults_watchTills_andEnforceCustomers() {
        runner.run(ctx -> {
            QrLimitProperties p = ctx.getBean(QrLimitProperties.class);
            assertThat(p).isEqualTo(QrLimitProperties.defaults());
            assertThat(p.tillMode()).isEqualTo(LimitMode.WATCH);
            assertThat(p.customerMode()).isEqualTo(LimitMode.ENFORCE);
            assertThat(p.maxTtlSeconds()).isEqualTo(900);
        });
    }

    @Test
    void badValues_failTheBoot() {
        runner.withPropertyValues("loyalty.lookups.staff-per-hour=-1")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("loyalty.qr-limits.max-ttl-seconds=10")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("loyalty.qr-limits.max-live-per-issuer=-5")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void theShippedYaml_namesEveryKey_withItsEnvVariableAndDefault() throws Exception {
        String yaml;
        try (InputStream in = getClass().getResourceAsStream("/application.yaml")) {
            assertThat(in).isNotNull();
            yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(yaml).contains(
                "pos-key-mode: ${LOYALTY_LOOKUPS_POS_KEY_MODE:watch}",
                "pos-key-per-hour: ${LOYALTY_LOOKUPS_POS_KEY_PER_HOUR:3000}",
                "pos-key-per-day: ${LOYALTY_LOOKUPS_POS_KEY_PER_DAY:30000}",
                "staff-mode: ${LOYALTY_LOOKUPS_STAFF_MODE:enforce}",
                "staff-per-hour: ${LOYALTY_LOOKUPS_STAFF_PER_HOUR:300}",
                "staff-per-day: ${LOYALTY_LOOKUPS_STAFF_PER_DAY:2000}",
                "support-mode: ${LOYALTY_LOOKUPS_SUPPORT_MODE:watch}",
                "support-per-hour: ${LOYALTY_LOOKUPS_SUPPORT_PER_HOUR:300}",
                "support-per-day: ${LOYALTY_LOOKUPS_SUPPORT_PER_DAY:2000}",
                "till-mode: ${LOYALTY_QR_TILL_LIMITS:watch}",
                "customer-mode: ${LOYALTY_QR_CUSTOMER_LIMITS:enforce}",
                "max-ttl-seconds: ${LOYALTY_QR_MAX_TTL_SECONDS:900}",
                "max-live-per-issuer: ${LOYALTY_QR_MAX_LIVE_PER_ISSUER:50}",
                "miss-evidence-per-hour: ${LOYALTY_QR_MISS_EVIDENCE_PER_HOUR:20}");
    }
}

package com.innbucks.loyaltyservice.config;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Staging-only features never run on a production cell by accident (2026-12-18):
 * with {@code loyalty.production=true} the boot is refused while one is on,
 * unless its own opt-in is set. Without the flag nothing changes, which is how
 * staging boots.
 */
class ProductionInterlocksTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private static VoucherPartnerProperties funding(String mode) {
        MockEnvironment env = new MockEnvironment().withProperty("loyalty.voucher-partner.funding", mode);
        return org.springframework.boot.context.properties.bind.Binder.get(env)
                .bindOrCreate("loyalty.voucher-partner", VoucherPartnerProperties.class);
    }

    private static MockEnvironment stagingEverythingOn() {
        return new MockEnvironment()
                .withProperty("loyalty.public-test.enabled", "true")
                .withProperty("loyalty.registration.partner.enabled", "true")
                .withProperty("loyalty.registration.partner.auth-mode", "innbucks");
    }

    private void boot(MockEnvironment env, String funding) {
        new ProductionInterlocks(env, funding(funding), registry).refuseStagingFeaturesOnProduction();
    }

    private double gauge(String feature) {
        return registry.find(ProductionInterlocks.METER).tag("feature", feature).gauge().value();
    }

    @Test
    void withoutTheFlag_stagingBootsWithEveryTestFeatureOn() {
        assertThat(funding("SIMULATED").simulatedFunding()).isTrue();
        assertThatCode(() -> boot(stagingEverythingOn(), "SIMULATED")).doesNotThrowAnyException();
        assertThat(gauge("simulated_funding")).isZero();
        assertThat(gauge("public_test")).isZero();
        assertThat(gauge("retired_registration_mode")).isZero();
    }

    @Test
    void aCleanProduction_boots() {
        MockEnvironment env = new MockEnvironment().withProperty("loyalty.production", "true")
                .withProperty("loyalty.registration.partner.enabled", "true")
                .withProperty("loyalty.registration.partner.auth-mode", "innbucks_validate");
        assertThatCode(() -> boot(env, "NONE")).doesNotThrowAnyException();
    }

    @Test
    void production_refusesEachStagingFeature_namingItsOptIn() {
        MockEnvironment env = stagingEverythingOn().withProperty("loyalty.production", "TRUE");
        assertThatThrownBy(() -> boot(env, "SIMULATED"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("LOYALTY_VOUCHER_PARTNER_SIMULATED_FUNDING_PRODUCTION_ALLOWED=true")
                .hasMessageContaining("LOYALTY_PUBLIC_TEST_PRODUCTION_ALLOWED=true")
                .hasMessageContaining("LOYALTY_PARTNER_REGISTRATION_RETIRED_MODE_PRODUCTION_ALLOWED=true")
                .hasMessageContaining("'innbucks'");
    }

    @Test
    void eachRetiredSessionMode_isRefused_aRegistrationSwitchedOffIsNot() {
        for (String mode : new String[]{"innbucks", "veengu", " VEENGU "}) {
            MockEnvironment env = new MockEnvironment().withProperty("loyalty.production", "true")
                    .withProperty("loyalty.registration.partner.enabled", "true")
                    .withProperty("loyalty.registration.partner.auth-mode", mode);
            assertThatThrownBy(() -> boot(env, "NONE")).as(mode).isInstanceOf(IllegalStateException.class);
        }
        MockEnvironment off = new MockEnvironment().withProperty("loyalty.production", "true")
                .withProperty("loyalty.registration.partner.auth-mode", "innbucks");
        assertThatCode(() -> boot(off, "NONE")).doesNotThrowAnyException();
    }

    @Test
    void anOptIn_letsThatOneFeatureRun_andReadsOneOnTheGauge() {
        MockEnvironment env = new MockEnvironment().withProperty("loyalty.production", "true")
                .withProperty("loyalty.public-test.enabled", "true")
                .withProperty("loyalty.production-allowed.public-test", "true");
        assertThatCode(() -> boot(env, "NONE")).doesNotThrowAnyException();
        assertThat(gauge("public_test")).isEqualTo(1);
        assertThat(gauge("simulated_funding")).isZero();

        MockEnvironment otherOn = env.withProperty("loyalty.production-allowed.public-test", "true");
        assertThatThrownBy(() -> new ProductionInterlocks(otherOn, funding("SIMULATED"), new SimpleMeterRegistry())
                .refuseStagingFeaturesOnProduction())
                .as("an opt-in covers its own feature only").isInstanceOf(IllegalStateException.class);
    }
}

package com.innbucks.loyaltyservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code loyalty.voucher.*} binds. Until 2026-12-16 it did not: the Voucher
 * record's back-compat constructors left Spring Boot no constructor to bind, so
 * every host's LOYALTY_VOUCHER_* values were ignored and vouchers were signed
 * with the public placeholder secret. Fails without {@code @ConstructorBinding}.
 */
class VoucherPropertiesBindingTest {

    private static LoyaltyProperties bind(Map<String, String> props) {
        return new Binder(new MapConfigurationPropertySource(props))
                .bind("loyalty", LoyaltyProperties.class)
                .orElseGet(() -> new LoyaltyProperties(null, null, null, null, null, null, null));
    }

    @Test
    void everyVoucherSetting_reachesTheBoundProperties() {
        LoyaltyProperties p = bind(Map.of(
                "loyalty.voucher.secret", "a-real-host-secret-a-real-host-secret-0001",
                "loyalty.voucher.default-validity-days", "90",
                "loyalty.voucher.fraud-velocity-threshold", "7",
                "loyalty.voucher.fraud-window-seconds", "120",
                "loyalty.voucher.purchase-order-ttl", "PT45M",
                "loyalty.voucher.card-pos-currencies", "USD",
                "loyalty.voucher.bulk-max-quantity", "250"));

        LoyaltyProperties.Voucher v = p.voucher();
        assertThat(v.secret()).isEqualTo("a-real-host-secret-a-real-host-secret-0001");
        assertThat(v.defaultValidityDays()).isEqualTo(90);
        assertThat(v.fraudVelocityThreshold()).isEqualTo(7);
        assertThat(v.fraudWindowSeconds()).isEqualTo(120);
        assertThat(v.purchaseOrderTtl()).isEqualTo(Duration.ofMinutes(45));
        assertThat(v.cardPosCurrencies()).isEqualTo("USD");
        assertThat(v.bulkMaxQuantity()).isEqualTo(250);
    }

    @Test
    void theNestedVoucherKeysOtherClassesOwn_doNotStopTheBinding() {
        LoyaltyProperties p = bind(Map.of(
                "loyalty.voucher.secret", "a-real-host-secret-a-real-host-secret-0002",
                "loyalty.voucher.redeem-guard.enabled", "true",
                "loyalty.voucher.list-delivery.batch-size", "20",
                "loyalty.voucher.accept-legacy-signature", "true",
                "loyalty.voucher.rekey.enabled", "true"));

        assertThat(p.voucher().secret()).isEqualTo("a-real-host-secret-a-real-host-secret-0002");
    }
}

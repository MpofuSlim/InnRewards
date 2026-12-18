package com.innbucks.loyaltyservice.config;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The counters the ticketing repo alerts on exist at 0 from startup
 * (2026-12-18): {@code increase()} cannot see a series' first sample, so a lock
 * or a refresh-token reuse that created its series on first use never fired an
 * alert for that first event.
 */
class AlertSeriesAtZeroTest {

    @Test
    void voucherGuardLocks_andSessionReuse_existBeforeTheFirstOne() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new LoyaltyMetrics(registry);
        for (String outcome : List.of("failures", "locked", "refused")) {
            for (String kind : List.of("phone", "staff", "user")) {
                assertThat(registry.find("loyalty.voucher.guard." + outcome).tag("kind", kind).counter().count())
                        .isZero();
            }
        }
        for (String reason : List.of("unknown", "expired", "revoked", "registration_revoked", "reuse_detected")) {
            assertThat(registry.find("loyalty.session.rejected").tag("reason", reason).counter().count()).isZero();
        }
        assertThat(registry.find("loyalty.presence.code").tag("outcome", "locked").counter().count()).isZero();
    }

    @Test
    void incrementingStillCountsOnTheSameSeries() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LoyaltyMetrics metrics = new LoyaltyMetrics(registry);
        metrics.incVoucherGuard("locked", "staff");
        metrics.incLoyaltySessionRejected("reuse_detected");
        assertThat(registry.find("loyalty.voucher.guard.locked").tag("kind", "staff").counter().count()).isEqualTo(1);
        assertThat(registry.find("loyalty.session.rejected").tag("reason", "reuse_detected").counter().count())
                .isEqualTo(1);
    }
}

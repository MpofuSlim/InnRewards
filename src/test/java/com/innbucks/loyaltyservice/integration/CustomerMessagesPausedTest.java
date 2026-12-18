package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.config.MessageProperties;
import com.innbucks.loyaltyservice.service.KillSwitches;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The customerMessages runtime off-switch (2026-12-18, "Kill switches that
 * act"): while OFF every customer message is skipped and counted
 * ({@code reason=paused}), before any budget is spent; the action itself is
 * never refused. ON, the guard behaves exactly as before.
 */
class CustomerMessagesPausedTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    private CustomerMessageGuard guard(KillSwitches switches) {
        ObjectProvider<StringRedisTemplate> redisProvider =
                new StaticListableBeanFactory(Map.of("redis", redis)).getBeanProvider(StringRedisTemplate.class);
        ObjectProvider<MeterRegistry> meters =
                new StaticListableBeanFactory(Map.of("meters", registry)).getBeanProvider(MeterRegistry.class);
        CustomerMessageGuard g = new CustomerMessageGuard(MessageProperties.defaults(), redisProvider, meters, "ZW");
        g.setKillSwitches(switches);
        return g;
    }

    @Test
    void paused_skipsEveryKind_beforeTheBudgets_andCountsIt() {
        KillSwitches switches = mock(KillSwitches.class);
        when(switches.isOn(KillSwitches.Feature.CUSTOMER_MESSAGES)).thenReturn(false);
        CustomerMessageGuard g = guard(switches);
        for (CustomerMessageGuard.Kind kind : CustomerMessageGuard.Kind.values()) {
            assertThat(g.check("+263771234567", kind, UUID.randomUUID()))
                    .isEqualTo(CustomerMessageGuard.Verdict.PAUSED);
            assertThat(registry.find("loyalty.message.suppressed").tag("reason", "paused")
                    .tag("kind", kind.tag()).counter().count()).isEqualTo(1);
        }
        verifyNoInteractions(redis);
        assertThat(NotificationGateway.notSentBecause(CustomerMessageGuard.Verdict.PAUSED))
                .isEqualTo("Not sent: customer messages are paused for now.");
    }

    @Test
    void theSeries_isRegisteredAtZero_andAnUnwiredGuardIsNeverPaused() {
        CustomerMessageGuard g = guard(null);
        for (CustomerMessageGuard.Kind kind : CustomerMessageGuard.Kind.values()) {
            assertThat(registry.find("loyalty.message.suppressed").tag("reason", "paused")
                    .tag("kind", kind.tag()).counter().count()).isZero();
        }
        assertThat(g.check("+447700900123", CustomerMessageGuard.Kind.POINTS, null))
                .as("the local-mobile rule still answers").isEqualTo(CustomerMessageGuard.Verdict.NOT_LOCAL_MOBILE);
    }
}

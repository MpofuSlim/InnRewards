package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.config.MessageProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link CustomerMessageGuard#TAKE} against a real Redis (2026-12-16): a budget
 * holds exactly its limit, even under a burst; every key carries a TTL set by
 * the same call (the {@code noeviction} rule); a stray key without one is given
 * one; and a message refused by one budget is counted against neither.
 */
@EnabledIf("redisAvailable")
class CustomerMessageGuardRedisIT {

    private static final String PHONE = "+263771234567";

    private static GenericContainer<?> container;
    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;

    static boolean redisAvailable() {
        return System.getenv("LOYALTY_TEST_REDIS_PORT") != null
                || DockerClientFactory.instance().isDockerAvailable();
    }

    @BeforeAll
    static void startRedis() {
        String host = "localhost";
        int port;
        String override = System.getenv("LOYALTY_TEST_REDIS_PORT");
        if (override != null) {
            port = Integer.parseInt(override);
        } else {
            container = new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
            container.start();
            host = container.getHost();
            port = container.getMappedPort(6379);
        }
        connections = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port));
        connections.afterPropertiesSet();
        connections.start();
        redis = new StringRedisTemplate(connections);
    }

    @AfterAll
    static void stopRedis() {
        if (connections != null) {
            connections.destroy();
        }
        if (container != null) {
            container.stop();
        }
    }

    private UUID merchant;

    @BeforeEach
    void setUp() {
        merchant = UUID.randomUUID();
        redis.delete(phoneKey());
    }

    private static String phoneKey() {
        return CustomerMessageGuard.PHONE_PREFIX + CustomerMessageGuard.sha256(PHONE);
    }

    private String merchantKey() {
        return CustomerMessageGuard.MERCHANT_PREFIX + merchant;
    }

    @SuppressWarnings("unchecked")
    private static CustomerMessageGuard guard(int recipientBudget, int merchantBudget) {
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        ObjectProvider<MeterRegistry> meters = mock(ObjectProvider.class);
        when(meters.getIfAvailable()).thenReturn(new SimpleMeterRegistry());
        return new CustomerMessageGuard(new MessageProperties(true, recipientBudget, merchantBudget,
                Duration.ofHours(24)), provider, meters, "ZW");
    }

    @Test
    void theRecipientBudget_holdsExactlyItsLimit_andEveryKeyCarriesItsTtl() {
        CustomerMessageGuard g = guard(3, 100);
        for (int i = 0; i < 3; i++) {
            assertThat(g.check(PHONE, CustomerMessageGuard.Kind.POINTS, merchant))
                    .isEqualTo(CustomerMessageGuard.Verdict.SEND);
        }
        assertThat(g.check(PHONE, CustomerMessageGuard.Kind.POINTS, merchant))
                .isEqualTo(CustomerMessageGuard.Verdict.RECIPIENT_BUDGET);

        assertThat(redis.opsForValue().get(phoneKey())).isEqualTo("3");
        assertThat(redis.opsForValue().get(merchantKey()))
                .as("the refused message is counted against neither budget").isEqualTo("3");
        assertThat(redis.getExpire(phoneKey())).as("TTL set in the same call").isBetween(86_000L, 86_400L);
        assertThat(redis.getExpire(merchantKey())).isBetween(86_000L, 86_400L);
    }

    @Test
    void theMerchantBudget_stopsOnlyThatMerchantsMessages() {
        CustomerMessageGuard g = guard(100, 2);
        assertThat(g.permits(PHONE, CustomerMessageGuard.Kind.POINTS, merchant)).isTrue();
        assertThat(g.permits(PHONE, CustomerMessageGuard.Kind.POINTS, merchant)).isTrue();
        assertThat(g.check(PHONE, CustomerMessageGuard.Kind.POINTS, merchant))
                .isEqualTo(CustomerMessageGuard.Verdict.MERCHANT_BUDGET);
        assertThat(redis.opsForValue().get(phoneKey())).isEqualTo("2");
        assertThat(g.permits(PHONE, CustomerMessageGuard.Kind.POINTS, UUID.randomUUID())).isTrue();
    }

    @Test
    void aStrayKeyWithNoTtl_isGivenOne() {
        redis.opsForValue().set(phoneKey(), "1");
        assertThat(redis.getExpire(phoneKey())).isEqualTo(-1L);

        guard(5, 0).check(PHONE, CustomerMessageGuard.Kind.POINTS, null);

        assertThat(redis.opsForValue().get(phoneKey())).isEqualTo("2");
        assertThat(redis.getExpire(phoneKey())).isPositive();
    }

    @Test
    void aBurst_isHeldToTheLimit() throws Exception {
        CustomerMessageGuard g = guard(10, 0);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Callable<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                calls.add(() -> g.permits(PHONE, CustomerMessageGuard.Kind.VOUCHER, null));
            }
            int sent = 0;
            for (Future<Boolean> f : pool.invokeAll(calls)) {
                if (f.get()) {
                    sent++;
                }
            }
            assertThat(sent).isEqualTo(10);
            assertThat(redis.opsForValue().get(phoneKey())).isEqualTo("10");
        } finally {
            pool.shutdownNow();
        }
    }
}

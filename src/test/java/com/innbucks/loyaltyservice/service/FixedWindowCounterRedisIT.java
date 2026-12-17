package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LookupLimitProperties;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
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
 * {@link FixedWindowCounter#COUNT} against a real Redis (2026-12-17): every
 * key gets its TTL in the same call (the {@code noeviction} rule), a stray key
 * with none is healed, the TTL is not extended by later counts (a FIXED window),
 * and a burst through {@link LookupBudget} refuses exactly what is over the
 * budget.
 */
@EnabledIf("redisAvailable")
class FixedWindowCounterRedisIT {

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

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @SuppressWarnings("unchecked")
    private static FixedWindowCounter counter() {
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        return new FixedWindowCounter(provider);
    }

    @Test
    void everyKey_carriesItsTtl_fromTheFirstCount_andLaterCountsDoNotExtendIt() throws Exception {
        String hour = "test:fwc:" + UUID.randomUUID() + ":h";
        String day = "test:fwc:" + UUID.randomUUID() + ":d";
        List<FixedWindowCounter.Window> first = counter().count(List.of(hour, day),
                List.of(Duration.ofHours(1), Duration.ofDays(1)));
        assertThat(first).extracting(FixedWindowCounter.Window::count).containsExactly(1L, 1L);
        assertThat(redis.getExpire(hour)).isBetween(3590L, 3600L);
        assertThat(redis.getExpire(day)).isBetween(86_390L, 86_400L);

        redis.expire(hour, Duration.ofSeconds(100));
        List<FixedWindowCounter.Window> second = counter().count(List.of(hour, day),
                List.of(Duration.ofHours(1), Duration.ofDays(1)));
        assertThat(second.get(0).count()).isEqualTo(2);
        assertThat(second.get(0).ttlMillis()).isLessThanOrEqualTo(100_000);
        assertThat(redis.getExpire(hour)).isLessThanOrEqualTo(100L);
    }

    @Test
    void aStrayKeyWithNoTtl_isGivenOne() {
        String key = "test:fwc:stray:" + UUID.randomUUID();
        redis.opsForValue().set(key, "5");
        assertThat(redis.getExpire(key)).isEqualTo(-1L);
        List<FixedWindowCounter.Window> w = counter().count(List.of(key), List.of(Duration.ofHours(1)));
        assertThat(w.get(0).count()).isEqualTo(6);
        assertThat(redis.getExpire(key)).isBetween(3590L, 3600L);
    }

    @Test
    void aBurstOfFiftyLookups_isRefusedExactlyPastTheBudget() throws Exception {
        UUID staff = UUID.randomUUID();
        LookupBudget budget = new LookupBudget(
                new LookupLimitProperties(null, null, null, LimitMode.ENFORCE, 20, 1000, null, null, null),
                counter(), new SimpleMeterRegistry(), false);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Callable<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                calls.add(() -> {
                    var auth = new UsernamePasswordAuthenticationToken("admin@shop.co.zw", null,
                            List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
                    auth.setDetails(new CallerDetails(null, null, null, staff, null, false));
                    SecurityContextHolder.getContext().setAuthentication(auth);
                    try {
                        budget.spend(LookupBudget.Lookup.USER_BY_PHONE);
                        return true;
                    } catch (TooManyRequestsException refused) {
                        return false;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });
            }
            int allowed = 0;
            for (Future<Boolean> f : pool.invokeAll(calls)) {
                if (f.get()) {
                    allowed++;
                }
            }
            assertThat(allowed).isEqualTo(20);
        } finally {
            pool.shutdownNow();
        }
        String base = LookupBudget.KEY_PREFIX + "staff:" + FixedWindowCounter.ref("staff:" + staff);
        assertThat(redis.opsForValue().get(base + ":h")).isEqualTo("50");
        assertThat(redis.getExpire(base + ":h")).isPositive();
        assertThat(redis.getExpire(base + ":d")).isPositive();
    }
}

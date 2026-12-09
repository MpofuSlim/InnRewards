package com.innbucks.loyaltyservice.security;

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

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link PhoneSessionRevocations#RAISE} against a real Redis (security hardening
 * batch, 2026-12-09): the key always carries a TTL set by the same call (the
 * {@code noeviction} rule), and a cutoff never moves backwards.
 */
@EnabledIf("redisAvailable")
class PhoneSessionRevocationsRedisIT {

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

    private PhoneSessionRevocations revocations;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis.delete(PhoneSessionRevocations.key(PHONE));
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        ObjectProvider<MeterRegistry> meters = mock(ObjectProvider.class);
        when(meters.getIfAvailable()).thenReturn(new SimpleMeterRegistry());
        revocations = new PhoneSessionRevocations(provider, meters, 43200, 86400);
    }

    @Test
    void aRevocationSetsTheCutoffWithItsTtl_andTheCutoffNeverMovesBack() {
        Instant now = Instant.now();
        revocations.revokeNow(PHONE, now);
        String key = PhoneSessionRevocations.key(PHONE);

        assertThat(redis.opsForValue().get(key)).isEqualTo(Long.toString(now.getEpochSecond() + 1));
        Long ttl = redis.getExpire(key);
        assertThat(ttl).as("a TTL in the same call (noeviction)").isBetween(86_000L, 86_400L);

        revocations.revokeNow(PHONE, now.minusSeconds(600));
        assertThat(redis.opsForValue().get(key)).isEqualTo(Long.toString(now.getEpochSecond() + 1));
        assertThat(redis.getExpire(key)).isPositive();

        revocations.revokeNow(PHONE, now.plusSeconds(10));
        assertThat(redis.opsForValue().get(key)).isEqualTo(Long.toString(now.getEpochSecond() + 11));
    }

    @Test
    void theCutoffRefusesWhatWasIssuedBefore_andAdmitsWhatCameAfter() {
        Instant now = Instant.now();
        revocations.revokeNow(PHONE, now);

        assertThat(revocations.isRevoked(PHONE, now.minusSeconds(5))).isTrue();
        assertThat(revocations.isRevoked(PHONE, now.plusSeconds(2))).isFalse();
        assertThat(revocations.isRevoked("+263779876543", now.minusSeconds(5))).isFalse();
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.TillPresenceProperties;
import com.innbucks.loyaltyservice.exception.PresenceAttemptsLockedException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The presence-code Lua scripts against a REAL Redis (Mockito cannot run Lua):
 * every key carries the code's TTL from the same script, nothing in the keyspace
 * names a phone or a code, a new code replaces the old, a lookup binds the code
 * to its till, a spend is single-use under concurrency, a replay needs the same
 * till and reference, a failed spend gives the code back, and the wrong-code
 * lockout's keys carry TTLs too.
 *
 * <p>Runs a {@code redis:7-alpine} container, or an already-running Redis on
 * localhost when {@code LOYALTY_TEST_REDIS_PORT} is set. Skipped when neither is
 * available.
 */
@EnabledIf("redisAvailable")
class PresenceCodeRedisIT {

    private static final String SECRET = "presence-it-qr-secret-presence-it-qr-secret-0123";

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

    private static ObjectProvider<StringRedisTemplate> provider() {
        @SuppressWarnings("unchecked")
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        return provider;
    }

    private static PresenceCodeService service() {
        return new PresenceCodeService(TillPresenceProperties.defaults(), provider(), SECRET, Clock.systemUTC());
    }

    private static String somePhone() {
        return "+26377" + String.format("%07d", ThreadLocalRandom.current().nextInt(10_000_000));
    }

    private static String till() {
        return service().tillRef(UUID.randomUUID().toString());
    }

    private static long pttl(String key) {
        return redis.getExpire(key, TimeUnit.MILLISECONDS);
    }

    @Test
    void anIssuedCode_writesThreeKeys_eachWithTheCodesTtl_andNoPhoneOrCodeAnywhereInTheKeyspace() {
        PresenceCodeService s = service();
        String phone = somePhone();
        PresenceCodeService.Issued issued = s.issue(phone, null);

        String record = PresenceCodeService.RECORD_PREFIX + s.phoneRef(phone);
        String number = PresenceCodeService.NUMBER_PREFIX + s.numberHash(issued.code());
        String qr = PresenceCodeService.QR_PREFIX + s.qrHash(issued.qrPayload());
        for (String key : List.of(record, number, qr)) {
            assertThat(pttl(key)).as("TTL of %s", key).isBetween(115_000L, 120_000L);
        }
        assertThat(issued.ttlSeconds()).isEqualTo(120);
        assertThat(issued.code()).matches("\\d{6}");
        assertThat(issued.qrPayload()).matches("IBPC1\\.[A-Za-z0-9_-]{22}");

        // The record holds the phone (it is what a code resolves to); nothing else
        // in the keyspace names the phone or the code, not even a bare hash of it.
        String digits = phone.substring(1);
        for (String key : List.of(record, number, qr)) {
            assertThat(key).doesNotContain(digits).doesNotContain(issued.code())
                    .doesNotContain(issued.qrPayload().substring(6));
        }
        assertThat(redis.opsForValue().get(number)).isEqualTo(s.phoneRef(phone)).doesNotContain(digits);
        assertThat(redis.opsForHash().values(record)).doesNotContain(issued.code(), issued.qrPayload());
    }

    @Test
    void theNumber_andTheQrPayload_resolveToTheSamePhone_andALookupDoesNotUseTheCodeUp() {
        PresenceCodeService s = service();
        String phone = somePhone();
        PresenceCodeService.Issued issued = s.issue(phone, null);
        String till = till();
        UUID tenant = UUID.randomUUID();

        var byNumber = s.resolve(issued.code().substring(0, 3) + " " + issued.code().substring(3), tenant, till,
                PresenceCodeService.Mode.LOOKUP, null, null);
        var byQr = s.resolve(issued.qrPayload(), tenant, till, PresenceCodeService.Mode.LOOKUP, null, null);

        assertThat(byNumber.outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
        assertThat(byNumber.phone()).isEqualTo(phone);
        assertThat(byNumber.newlyBound()).isTrue();
        assertThat(byQr.outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
        assertThat(byQr.phone()).isEqualTo(phone);
        assertThat(byQr.newlyBound()).isFalse();
    }

    @Test
    void onceATillHasUsedTheCode_noOtherTillCan() {
        PresenceCodeService s = service();
        PresenceCodeService.Issued issued = s.issue(somePhone(), null);
        UUID tenant = UUID.randomUUID();
        String first = till();

        assertThat(s.resolve(issued.code(), tenant, first, PresenceCodeService.Mode.LOOKUP, null, null).outcome())
                .isEqualTo(PresenceCodeService.Outcome.OK);
        assertThat(s.resolve(issued.code(), tenant, till(), PresenceCodeService.Mode.LOOKUP, null, null).outcome())
                .isEqualTo(PresenceCodeService.Outcome.MISS);
        assertThat(s.resolve(issued.qrPayload(), tenant, till(), PresenceCodeService.Mode.SPEND, "R1", "t")
                .outcome()).isEqualTo(PresenceCodeService.Outcome.MISS);
    }

    @Test
    void aCodeForOneBrand_isRefusedAtAnother_andACodeForAnyBrandWorksAnywhere() {
        PresenceCodeService s = service();
        UUID brand = UUID.randomUUID();
        PresenceCodeService.Issued scoped = s.issue(somePhone(), brand);
        PresenceCodeService.Issued any = s.issue(somePhone(), null);

        assertThat(s.resolve(scoped.code(), UUID.randomUUID(), till(), PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.MISS);
        assertThat(s.resolve(scoped.code(), brand, till(), PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
        assertThat(s.resolve(any.code(), UUID.randomUUID(), till(), PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
    }

    @Test
    void aNewCode_replacesTheOld_andTheOldOnesIndexesAreGone() {
        PresenceCodeService s = service();
        String phone = somePhone();
        PresenceCodeService.Issued old = s.issue(phone, null);
        PresenceCodeService.Issued fresh = s.issue(phone, null);
        UUID tenant = UUID.randomUUID();

        assertThat(redis.hasKey(PresenceCodeService.NUMBER_PREFIX + s.numberHash(old.code()))).isFalse();
        assertThat(redis.hasKey(PresenceCodeService.QR_PREFIX + s.qrHash(old.qrPayload()))).isFalse();
        assertThat(s.resolve(old.qrPayload(), tenant, till(), PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.MISS);
        assertThat(s.resolve(fresh.qrPayload(), tenant, till(), PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
    }

    @Test
    void aSpentCode_isUsedUp_exceptForTheSameTillRetryingTheSameReference() {
        PresenceCodeService s = service();
        String phone = somePhone();
        PresenceCodeService.Issued issued = s.issue(phone, null);
        UUID tenant = UUID.randomUUID();
        String till = till();

        var claim = s.resolve(issued.code(), tenant, till, PresenceCodeService.Mode.SPEND, "POS-1", "tok-1");
        assertThat(claim.outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
        s.finish(claim.recordKey(), till, "tok-1", claim.newlyBound(), true);

        assertThat(s.resolve(issued.code(), tenant, till, PresenceCodeService.Mode.SPEND, "POS-2", "tok-2")
                .outcome()).as("a second sale").isEqualTo(PresenceCodeService.Outcome.MISS);
        assertThat(s.resolve(issued.code(), tenant, till, PresenceCodeService.Mode.SPEND, null, "tok-3")
                .outcome()).as("no reference").isEqualTo(PresenceCodeService.Outcome.MISS);
        assertThat(s.resolve(issued.code(), tenant, till, PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).as("a lookup after the spend").isEqualTo(PresenceCodeService.Outcome.MISS);
        assertThat(s.resolve(issued.code(), tenant, till(), PresenceCodeService.Mode.SPEND, "POS-1", "tok-4")
                .outcome()).as("another till, same reference").isEqualTo(PresenceCodeService.Outcome.MISS);
        var replay = s.resolve(issued.qrPayload(), tenant, till, PresenceCodeService.Mode.SPEND, "POS-1", "tok-5");
        assertThat(replay.outcome()).isEqualTo(PresenceCodeService.Outcome.REPLAY);
        assertThat(replay.phone()).isEqualTo(phone);
        assertThat(pttl(claim.recordKey())).as("the TTL survives every write").isBetween(1L, 120_000L);
    }

    @Test
    void aFailedSpend_givesTheCodeBack_andUnbindsItWhenThatSpendBoundIt() {
        PresenceCodeService s = service();
        PresenceCodeService.Issued issued = s.issue(somePhone(), null);
        UUID tenant = UUID.randomUUID();
        String refusedTill = till();

        var claim = s.resolve(issued.code(), tenant, refusedTill, PresenceCodeService.Mode.SPEND, "R", "tok");
        assertThat(claim.newlyBound()).isTrue();
        s.finish(claim.recordKey(), refusedTill, "tok", claim.newlyBound(), false);

        // Unbound again: the till the customer is really at can use it.
        String realTill = till();
        assertThat(s.resolve(issued.code(), tenant, realTill, PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
        var spend = s.resolve(issued.code(), tenant, realTill, PresenceCodeService.Mode.SPEND, "R2", "tok2");
        assertThat(spend.outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
        assertThat(spend.newlyBound()).as("the lookup bound it").isFalse();
        s.finish(spend.recordKey(), realTill, "tok2", spend.newlyBound(), false);
        // Released, still bound to the till that looked it up.
        assertThat(s.resolve(issued.code(), tenant, refusedTill, PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.MISS);
        assertThat(s.resolve(issued.code(), tenant, realTill, PresenceCodeService.Mode.SPEND, "R3", "tok3")
                .outcome()).isEqualTo(PresenceCodeService.Outcome.OK);
    }

    @Test
    void onlyOneOfManyConcurrentSpends_getsTheCode() throws Exception {
        PresenceCodeService s = service();
        PresenceCodeService.Issued issued = s.issue(somePhone(), null);
        UUID tenant = UUID.randomUUID();
        String till = till();
        int n = 24;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PresenceCodeService.Outcome>> results = new ArrayList<>();
        try {
            for (int i = 0; i < n; i++) {
                String ref = "SALE-" + i;
                results.add(pool.submit(() -> {
                    start.await();
                    return s.resolve(issued.code(), tenant, till, PresenceCodeService.Mode.SPEND, ref,
                            UUID.randomUUID().toString()).outcome();
                }));
            }
            start.countDown();
            int ok = 0;
            for (Future<PresenceCodeService.Outcome> f : results) {
                if (f.get(10, TimeUnit.SECONDS) == PresenceCodeService.Outcome.OK) {
                    ok++;
                }
            }
            assertThat(ok).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void finishingASpendWhoseCodeHasExpired_createsNoKey() {
        PresenceCodeService s = service();
        String phone = somePhone();
        PresenceCodeService.Issued issued = s.issue(phone, null);
        String till = till();
        var claim = s.resolve(issued.code(), UUID.randomUUID(), till, PresenceCodeService.Mode.SPEND, "R", "t");
        redis.delete(claim.recordKey());

        s.finish(claim.recordKey(), till, "t", claim.newlyBound(), true);
        s.finish(claim.recordKey(), till, "t", claim.newlyBound(), false);

        assertThat(redis.hasKey(claim.recordKey())).isFalse();
    }

    @Test
    void anExpiredCode_isAMiss() throws Exception {
        PresenceCodeService s = service();
        String phone = somePhone();
        PresenceCodeService.Issued issued = s.issue(phone, null);
        for (String key : List.of(PresenceCodeService.RECORD_PREFIX + s.phoneRef(phone),
                PresenceCodeService.NUMBER_PREFIX + s.numberHash(issued.code()),
                PresenceCodeService.QR_PREFIX + s.qrHash(issued.qrPayload()))) {
            redis.expire(key, Duration.ofMillis(1));
        }
        Thread.sleep(20);
        assertThat(s.resolve(issued.code(), UUID.randomUUID(), till(), PresenceCodeService.Mode.LOOKUP, null, null)
                .outcome()).isEqualTo(PresenceCodeService.Outcome.MISS);
    }

    @Test
    void theWrongCodeLockout_locksTheTillAfterFiveMisses_andEveryGuardKeyHasATtl() {
        PresenceCodeGuard guard = new PresenceCodeGuard(TillPresenceProperties.defaults(), provider(),
                Clock.systemUTC());
        var till = new PresenceCodeGuard.Identity("till", UUID.randomUUID().toString());
        var shop = new PresenceCodeGuard.Identity("shop", UUID.randomUUID().toString());
        for (int i = 0; i < 5; i++) {
            guard.miss(guard.admit(till, shop));
        }
        assertThatThrownBy(() -> guard.admit(till, shop))
                .isInstanceOfSatisfying(PresenceAttemptsLockedException.class,
                        e -> assertThat(e.getRetryAfterSeconds()).isBetween(1795L, 1800L));
        // Another till at the same shop is still served (5 of the shop's 20 used).
        var other = new PresenceCodeGuard.Identity("till", UUID.randomUUID().toString());
        guard.release(guard.admit(other, shop));

        Set<String> keys = Set.of(PresenceCodeGuard.lockKey(till), PresenceCodeGuard.failuresKey(shop));
        for (String key : keys) {
            assertThat(pttl(key)).as("TTL of %s", key).isPositive();
        }
        assertThat(redis.opsForZSet().zCard(PresenceCodeGuard.failuresKey(shop))).isEqualTo(5);
    }
}

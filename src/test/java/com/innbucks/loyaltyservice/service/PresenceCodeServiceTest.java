package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.TillPresenceProperties;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The presence code service's own rules, with Redis mocked: the keys are keyed
 * HMACs (never a bare hash a million guesses reverse), the TTL is handed to the
 * issuing script, a clashing number is drawn again, a malformed code never
 * reaches Redis, and a Redis that cannot answer is a 503, never a guess. What
 * the scripts do is {@code PresenceCodeRedisIT}'s.
 */
class PresenceCodeServiceTest {

    private static final String SECRET = "unit-test-qr-secret-unit-test-qr-secret-0123456";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    private PresenceCodeService service(StringRedisTemplate template) {
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(template);
        return new PresenceCodeService(TillPresenceProperties.defaults(), provider, SECRET, CLOCK);
    }

    @Test
    void aCodeIsReadWithSpacesOrHyphens_andAnythingElseIsNoCode() {
        assertThat(PresenceCodeService.normalize("482913")).isEqualTo("482913");
        assertThat(PresenceCodeService.normalize(" 482 913 ")).isEqualTo("482913");
        assertThat(PresenceCodeService.normalize("482-913")).isEqualTo("482913");
        assertThat(PresenceCodeService.normalize("IBPC1.q2Vx0bT7kH4mN9pR1sW3yA")).isEqualTo("IBPC1.q2Vx0bT7kH4mN9pR1sW3yA");
        assertThat(PresenceCodeService.normalize("48291")).isNull();
        assertThat(PresenceCodeService.normalize("4829134")).isNull();
        assertThat(PresenceCodeService.normalize("abcdef")).isNull();
        assertThat(PresenceCodeService.normalize("+263771234567")).as("a phone is not a code").isNull();
        assertThat(PresenceCodeService.normalize("IBPC1.short")).isNull();
        assertThat(PresenceCodeService.normalize("IBPC2.q2Vx0bT7kH4mN9pR1sW3yA")).isNull();
        assertThat(PresenceCodeService.normalize(null)).isNull();
        assertThat(PresenceCodeService.normalize("   ")).isNull();
    }

    @Test
    void everyKeyIsAKeyedHmac_neverABareHashOfTheCodeOrThePhone() throws Exception {
        PresenceCodeService s = service(redis);
        String bare = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest("n:482913".getBytes(StandardCharsets.UTF_8)));

        assertThat(s.numberHash("482913")).hasSize(64).isNotEqualTo(bare)
                .isEqualTo(s.numberHash("482913"))
                .isNotEqualTo(s.numberHash("482914"));
        // Another secret, another keyspace: a dump of Redis is useless without the key.
        PresenceCodeService other = new PresenceCodeService(TillPresenceProperties.defaults(), mock(ObjectProvider.class),
                SECRET + "x", CLOCK);
        assertThat(other.numberHash("482913")).isNotEqualTo(s.numberHash("482913"));
        assertThat(s.phoneRef("+263771234567")).doesNotContain("263771234567");
        // The three families never share a value for the same input.
        assertThat(s.numberHash("482913")).isNotEqualTo(s.qrHash("482913"));
        assertThat(s.tillRef("abc")).isNotEqualTo(s.phoneRef("abc"));
    }

    @Test
    void issue_handsTheTtlToTheScript_withTheRecordAndBothIndexes() {
        List<Object[]> calls = new ArrayList<>();
        List<List<String>> keys = new ArrayList<>();
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenAnswer(inv -> {
            keys.add(inv.getArgument(1));
            Object[] args = new Object[inv.getArguments().length - 2];
            System.arraycopy(inv.getArguments(), 2, args, 0, args.length);
            calls.add(args);
            return 1L;
        });
        PresenceCodeService s = service(redis);
        UUID tenant = UUID.randomUUID();

        PresenceCodeService.Issued issued = s.issue("+263771234567", tenant);

        assertThat(issued.expiresAt()).isEqualTo(Instant.parse("2026-12-09T10:02:00Z"));
        assertThat(issued.ttlSeconds()).isEqualTo(120);
        assertThat(keys.get(0)).containsExactly(
                PresenceCodeService.RECORD_PREFIX + s.phoneRef("+263771234567"),
                PresenceCodeService.NUMBER_PREFIX + s.numberHash(issued.code()),
                PresenceCodeService.QR_PREFIX + s.qrHash(issued.qrPayload()));
        assertThat(calls.get(0)).contains("+263771234567", tenant.toString(), "120000");
        assertThat(issued.toString()).doesNotContain(issued.code()).doesNotContain(issued.qrPayload());
    }

    @Test
    void aClashingNumberIsDrawnAgain_andFiveClashesAre503_neverAReusedNumber() {
        List<String> numberKeys = new ArrayList<>();
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenAnswer(inv -> {
            List<String> k = inv.getArgument(1);
            numberKeys.add(k.get(1));
            return numberKeys.size() < 3 ? 0L : 1L;
        });
        service(redis).issue("+263771234567", null);
        assertThat(numberKeys).hasSize(3);

        StringRedisTemplate crowded = mock(StringRedisTemplate.class);
        when(crowded.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(0L);
        assertUnavailable(() -> service(crowded).issue("+263771234567", null));
    }

    @Test
    void noRedis_orARedisThatThrows_is503_onIssueAndOnResolve() {
        PresenceCodeService none = service(null);
        assertUnavailable(() -> none.issue("+263771234567", null));
        assertUnavailable(() -> none.resolve("482913", UUID.randomUUID(), "till",
                PresenceCodeService.Mode.LOOKUP, null, null));

        StringRedisTemplate broken = mock(StringRedisTemplate.class);
        when(broken.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("connection refused"));
        assertUnavailable(() -> service(broken).issue("+263771234567", null));
        assertUnavailable(() -> service(broken).resolve("482913", null, "till",
                PresenceCodeService.Mode.SPEND, "R", "t"));
    }

    @Test
    void aMalformedCode_isAMiss_withoutAskingRedis() {
        PresenceCodeService.Resolution r = service(redis).resolve("not-a-code", UUID.randomUUID(), "till",
                PresenceCodeService.Mode.LOOKUP, null, null);
        assertThat(r.outcome()).isEqualTo(PresenceCodeService.Outcome.MISS);
        verifyNoInteractions(redis);
    }

    @Test
    void finishNeverThrows_whateverRedisDoes() {
        StringRedisTemplate broken = mock(StringRedisTemplate.class);
        when(broken.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("down"));
        service(broken).finish("loyalty:presence:c:x", "till", "t", true, true);
        service(null).finish("loyalty:presence:c:x", "till", "t", true, false);
    }

    @Test
    void theTtlIsBounded_soACodeCanNeverOutliveTheVisit() {
        assertThatThrownBy(() -> new TillPresenceProperties(null, Duration.ofMinutes(11), null, null, null, null,
                null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TillPresenceProperties(null, Duration.ofSeconds(10), null, null, null, null,
                null, null)).isInstanceOf(IllegalArgumentException.class);
        TillPresenceProperties d = TillPresenceProperties.defaults();
        assertThat(d.requirePresence()).as("the switch is OFF by default").isFalse();
        assertThat(d.codeTtl()).isEqualTo(Duration.ofMinutes(2));
        assertThat(d.tillMaxFailures()).isEqualTo(5);
        assertThat(d.outletMaxFailures()).isEqualTo(20);
    }

    private static void assertUnavailable(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LoyaltyException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.getCode()).isEqualTo("PRESENCE_UNAVAILABLE");
        });
    }
}

package com.innbucks.loyaltyservice.security;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Security hardening batch (2026-12-09): signing a phone out everywhere (logout,
 * the support sign-out) ends its phone-scoped ACCESS tokens at once, both the
 * {@code loyalty-session} tokens loyalty mints and user-service's
 * {@code loyalty-otp} tokens, instead of letting them live out 12 hours.
 *
 * <p>The real {@link JwtFilter} and {@link JwtUtil} over real tokens, and the
 * real {@link PhoneSessionRevocations} over an in-memory Redis that behaves like
 * its script (keeps the later cutoff, records the TTL).
 */
class PhoneSessionRevocationTest {

    private static final String SECRET = "test-secret-test-secret-test-secret-1234";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
    private static final String PHONE = "+263771234567";
    private static final String OTHER_PHONE = "+263779876543";

    private final Map<String, String> redisValues = new HashMap<>();
    private final Map<String, Long> redisTtls = new HashMap<>();
    private StringRedisTemplate redis;
    private boolean redisPresent = true;
    private PhoneSessionRevocations revocations;
    private JwtUtil jwtUtil;
    private JwtFilter filter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenAnswer(inv -> redisValues.get(inv.<String>getArgument(0)));
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenAnswer(inv -> {
            String key = inv.<List<String>>getArgument(1).get(0);
            long value = Long.parseLong(inv.getArgument(2));
            long ttl = Long.parseLong(inv.getArgument(3));
            long cur = redisValues.containsKey(key) ? Long.parseLong(redisValues.get(key)) : 0;
            long kept = Math.max(cur, value);
            redisValues.put(key, Long.toString(kept));
            redisTtls.put(key, ttl);
            return kept;
        });
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenAnswer(inv -> redisPresent ? redis : null);
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters = mock(ObjectProvider.class);
        when(meters.getIfAvailable()).thenReturn(new SimpleMeterRegistry());
        revocations = new PhoneSessionRevocations(provider, meters, 43200, 86400);

        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secret", SECRET);
        filter = new JwtFilter(jwtUtil, mock(RevokedTokenDenylist.class), mock(TokenVersionStore.class),
                mock(ShopPinOrganizationCheck.class), revocations);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** user-service's LoyaltySessionTokenIssuer shape, or a fleet token, issued at {@code iat}. */
    private static String mint(List<String> roles, List<String> services, String phone, Instant iat) {
        JwtBuilder b = Jwts.builder()
                .subject(phone)
                .issuer(JwtUtil.TOKEN_ISSUER)
                .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                .expiration(new Date(System.currentTimeMillis() + 3_600_000))
                .claim("roles", roles)
                .claim("services", services)
                .claim("phoneNumber", phone);
        if (iat != null) {
            b.issuedAt(Date.from(iat));
        }
        return b.signWith(KEY, Jwts.SIG.HS256).compact();
    }

    private static String otpSession(String phone, Instant iat) {
        return mint(List.of(), List.of("loyalty-otp"), phone, iat);
    }

    private MockHttpServletResponse call(String token) throws Exception {
        SecurityContextHolder.clearContext();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/loyalty/users/me");
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res;
    }

    private static void assertRevoked(MockHttpServletResponse res) throws Exception {
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getContentAsString()).contains("\"code\":\"TOKEN_REVOKED\"")
                .contains("\"message\":\"Token has been revoked\"");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private static void assertAdmitted(MockHttpServletResponse res) {
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void anOtpSessionIssuedBeforeTheSignOut_isRefusedAtOnce() throws Exception {
        Instant now = Instant.now();
        String before = otpSession(PHONE, now.minusSeconds(60));
        assertAdmitted(call(before));

        revocations.revokeNow(PHONE, now);

        assertRevoked(call(before));
    }

    @Test
    void loyaltysOwnSessionToken_isRefusedToo() throws Exception {
        String session = jwtUtil.generateLoyaltySessionToken(PHONE, LoyaltySessionIssuer.LOYALTY_SESSION_SCOPE,
                3_600_000, true);
        assertAdmitted(call(session));

        revocations.revokeNow(PHONE, Instant.now());

        assertRevoked(call(session));
    }

    @Test
    void aSessionIssuedAfterTheSignOut_isAdmitted() throws Exception {
        Instant revokedAt = Instant.now().minusSeconds(30);
        revocations.revokeNow(PHONE, revokedAt);

        assertAdmitted(call(otpSession(PHONE, revokedAt.plusSeconds(2))));
    }

    @Test
    void aSessionIssuedInTheSameSecondAsTheSignOut_isRefused_neverTheOtherWayRound() throws Exception {
        Instant revokedAt = Instant.ofEpochSecond(Instant.now().getEpochSecond() - 30, 500_000_000);
        revocations.revokeNow(PHONE, revokedAt);

        assertRevoked(call(otpSession(PHONE, Instant.ofEpochSecond(revokedAt.getEpochSecond()))));
    }

    @Test
    void anotherPhonesSessions_areUntouched() throws Exception {
        revocations.revokeNow(PHONE, Instant.now());

        assertAdmitted(call(otpSession(OTHER_PHONE, Instant.now().minusSeconds(60))));
    }

    @Test
    void fleetAndStaffTokens_areNotPhoneScopedSessions_andAreLeftToTheirOwnRevocation() throws Exception {
        revocations.revokeNow(PHONE, Instant.now());

        assertAdmitted(call(mint(List.of("CUSTOMER"), List.of("loyalty"), PHONE, Instant.now().minusSeconds(60))));
        assertAdmitted(call(mint(List.of("SHOP_USER"), List.of("loyalty"), PHONE, Instant.now().minusSeconds(60))));
    }

    @Test
    void aPhoneScopedTokenWithNoIssuedAt_cannotBeDated_andIsRefusedUnderACutoff() throws Exception {
        String undated = otpSession(PHONE, null);
        assertAdmitted(call(undated));

        revocations.revokeNow(PHONE, Instant.now());

        assertRevoked(call(undated));
    }

    @Test
    void withoutRedis_tokensAreAdmitted_theTtlIsTheBound() throws Exception {
        revocations.revokeNow(PHONE, Instant.now());
        redisPresent = false;

        assertAdmitted(call(otpSession(PHONE, Instant.now().minusSeconds(60))));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRedisErrorOnRead_admitsTheToken() throws Exception {
        revocations.revokeNow(PHONE, Instant.now());
        when(redis.opsForValue().get(anyString())).thenThrow(new IllegalStateException("redis down"));

        assertAdmitted(call(otpSession(PHONE, Instant.now().minusSeconds(60))));
    }

    @Test
    void aRedisErrorOnWrite_neverThrows() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("redis down"));

        revocations.revokeNow(PHONE, Instant.now());
    }

    @Test
    void theKeyNamesAHashNotThePhone_carriesATtl_andKeepsTheLaterCutoff() {
        Instant later = Instant.now();
        revocations.revokeNow(PHONE, later);
        revocations.revokeNow(PHONE, later.minusSeconds(3600));

        String key = PhoneSessionRevocations.key(PHONE);
        assertThat(redisValues).containsOnlyKeys(key);
        assertThat(key).startsWith(PhoneSessionRevocations.PREFIX).doesNotContain("263771234567");
        assertThat(redisValues.get(key)).isEqualTo(Long.toString(later.getEpochSecond() + 1));
        assertThat(redisTtls.get(key)).isEqualTo(86_400_000L);
    }

    @Test
    void theRetentionNeverFallsBelowTheLongestTokenLifetime() {
        @SuppressWarnings("unchecked")
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters = mock(ObjectProvider.class);
        PhoneSessionRevocations tooShort = new PhoneSessionRevocations(provider, meters, 43200, 60);
        assertThat(tooShort.retentionMillis()).isGreaterThanOrEqualTo(43_200_000L + 3_600_000L);
    }

    @Test
    void theRevocationIsWrittenOnlyAfterTheCallersTransactionCommits() {
        TransactionSynchronizationManager.initSynchronization();
        revocations.revokeAfterCommit(PHONE);
        assertThat(redisValues).as("nothing before the commit").isEmpty();

        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(TransactionSynchronization::afterCommit);

        assertThat(redisValues).containsKey(PhoneSessionRevocations.key(PHONE));
    }

    @Test
    void aRolledBackRevocation_revokesNothing() {
        TransactionSynchronizationManager.initSynchronization();
        revocations.revokeAfterCommit(PHONE);
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertThat(redisValues).isEmpty();
    }
}

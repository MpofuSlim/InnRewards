package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.util.AfterCommit;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Makes "sign this phone out" end its phone-scoped ACCESS tokens at once
 * (security hardening batch, 2026-12-09), not only its refresh chains.
 *
 * <h2>The gap</h2>
 * The {@code loyalty-session} tokens this service mints and the
 * {@code loyalty-otp} tokens user-service mints live 12 hours and carry no
 * {@code userUuid}, so the fleet's {@code tokenVersion} store cannot reach them.
 * Logout ({@code POST /loyalty/session/logout}) and the support sign-out
 * ({@code revokeAllForPhone}) revoked every refresh chain, and any access token
 * already issued kept working for up to 12 hours.
 *
 * <h2>The shape: a per-phone "revoked before" instant, compared with {@code iat}</h2>
 * A revocation stores, for the phone, the second after which a phone-scoped token
 * must have been issued to be honoured; {@link JwtFilter} refuses a phone-scoped
 * token whose {@code iat} is earlier ({@code 401 TOKEN_REVOKED}, the denylist's
 * answer). Chosen over a version number stamped into tokens because:
 * <ul>
 *   <li><b>it reaches user-service's tokens too.</b> A {@code loyalty-otp} token
 *       carries no loyalty claim, but it carries an {@code iat} (every token of
 *       both mints does: {@code generateScopedPhoneToken},
 *       {@code generateLoyaltySessionToken}). A version would have to treat its
 *       absence as 0, a token-side change in another repo to do better;</li>
 *   <li><b>the key can expire safely.</b> Redis runs {@code noeviction} and every
 *       key needs a TTL. Once a cutoff is older than the longest phone-scoped
 *       token lifetime, no token it refuses can still be alive, so forgetting it
 *       changes nothing. A version counter that expired would restart at 1, below
 *       the versions of live tokens, and stop refusing them;</li>
 *   <li><b>nothing is added to a token</b>, so the token shape the app sees is
 *       unchanged.</li>
 * </ul>
 * The cutoff is the revocation's second PLUS ONE: {@code iat} has one-second
 * resolution, and a token issued in the same second as the revocation may have
 * been issued before it. So a fresh sign-in completed in that same second is
 * refused too (the customer verifies again); never the other way round.
 *
 * <h2>Redis, and when it cannot answer</h2>
 * Key {@code loyalty:session:revoked-before:<sha256(phone)>} (never the phone
 * itself, like {@code VoucherGuessGuard}), value the cutoff in epoch seconds,
 * written by ONE script that keeps the later of the stored and new cutoff and
 * sets the TTL in the same call ({@link #RAISE}). <b>Reads fail OPEN</b>, as the
 * fleet's {@code TokenVersionStore} does: no Redis, an error or no key = no
 * cutoff, and the access token's own TTL is the bound. A failed WRITE is logged
 * and counted ({@code loyalty.session.access_revocation{outcome=failed}}); the
 * refresh chains are revoked in the database either way.
 *
 * <h2>Where it is written</h2>
 * After the revocation's transaction commits ({@link AfterCommit}), from
 * {@code LoyaltySessionService.signOut} (logout everywhere) and
 * {@code revokeAllForPhone} (the support sign-out). A rolled-back revocation
 * revokes nothing.
 */
@Component
@Slf4j
public class PhoneSessionRevocations {

    static final String PREFIX = "loyalty:session:revoked-before:";

    /** Keeps the LATER cutoff, sets the TTL in the same call. KEYS[1]; ARGV[1] cutoff, ARGV[2] ttl ms. */
    static final RedisScript<Long> RAISE = new DefaultRedisScript<>("""
            local cur = tonumber(redis.call('GET', KEYS[1]) or '0') or 0
            local v = tonumber(ARGV[1])
            if v > cur then cur = v end
            redis.call('SET', KEYS[1], tostring(cur), 'PX', ARGV[2])
            return cur
            """, Long.class);

    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final long retentionMillis;
    private final Map<String, Counter> outcomes = new ConcurrentHashMap<>();
    private final MeterRegistry meters;

    @Autowired
    public PhoneSessionRevocations(ObjectProvider<StringRedisTemplate> redisProvider,
                                   ObjectProvider<MeterRegistry> meters,
                                   @Value("${loyalty.session.ttl-seconds:43200}") long loyaltySessionTtlSeconds,
                                   @Value("${loyalty.session.access-revocation-retention-seconds:86400}")
                                   long retentionSeconds) {
        this.redisProvider = redisProvider;
        this.meters = meters.getIfAvailable();
        // The key must outlive every token it can refuse: this service's own
        // sessions, and user-service's loyalty-otp (12 h by default there too).
        long floor = Math.max(loyaltySessionTtlSeconds, 43200L) + 3600L;
        long retention = retentionSeconds;
        if (retention < floor) {
            log.warn("loyalty.session.access-revocation-retention-seconds={} is shorter than the longest "
                    + "phone-scoped token lifetime; using {} so a revocation outlives every token it refuses",
                    retention, floor);
            retention = floor;
        }
        this.retentionMillis = retention * 1000L;
        if (this.meters != null) {
            for (String outcome : List.of("recorded", "failed", "unavailable")) {
                counter(outcome);
            }
        }
    }

    /**
     * Ends every phone-scoped access token of {@code e164Phone} issued up to now,
     * once the caller's transaction commits (now, with none open). Never throws.
     */
    public void revokeAfterCommit(String e164Phone) {
        if (e164Phone == null || e164Phone.isBlank()) {
            return;
        }
        AfterCommit.run(() -> revokeNow(e164Phone, Instant.now()));
    }

    /** Records the cutoff for {@code at}. Never throws. */
    void revokeNow(String e164Phone, Instant at) {
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            inc("unavailable");
            log.warn("No Redis: access tokens of phone {} live out their TTL (refresh chains are revoked)",
                    MsisdnMasking.mask(e164Phone));
            return;
        }
        long cutoff = at.getEpochSecond() + 1;
        try {
            redis.execute(RAISE, List.of(key(e164Phone)), Long.toString(cutoff), Long.toString(retentionMillis));
            inc("recorded");
        } catch (RuntimeException e) {
            inc("failed");
            log.warn("Could not record the access-token revocation of phone {}; its access tokens live out "
                    + "their TTL (refresh chains are revoked): {}", MsisdnMasking.mask(e164Phone), e.toString());
        }
    }

    /**
     * True when a phone-scoped token of {@code e164Phone} issued at
     * {@code issuedAt} was revoked. A token with no {@code iat} cannot be dated,
     * so under a cutoff it is refused. Fails OPEN (false) when Redis cannot
     * answer. Never throws.
     */
    public boolean isRevoked(String e164Phone, Instant issuedAt) {
        if (e164Phone == null || e164Phone.isBlank()) {
            return false;
        }
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            return false;
        }
        String raw;
        try {
            raw = redis.opsForValue().get(key(e164Phone));
        } catch (RuntimeException e) {
            log.warn("Access-token revocation lookup failed; allowing the token through: {}", e.toString());
            return false;
        }
        if (raw == null || raw.isBlank()) {
            return false;
        }
        long cutoff;
        try {
            cutoff = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        return issuedAt == null || issuedAt.getEpochSecond() < cutoff;
    }

    static String key(String e164Phone) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(e164Phone.trim().getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    long retentionMillis() {
        return retentionMillis;
    }

    private void inc(String outcome) {
        if (meters != null) {
            counter(outcome).increment();
        }
    }

    private Counter counter(String outcome) {
        return outcomes.computeIfAbsent(outcome, o -> Counter.builder("loyalty.session.access_revocation")
                .description("Phone-scoped access-token revocations, by outcome")
                .tag("outcome", o)
                .register(meters));
    }
}

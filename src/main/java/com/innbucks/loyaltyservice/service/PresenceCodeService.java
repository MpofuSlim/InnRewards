package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.TillPresenceProperties;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Customer presence codes, in Redis (2026-12-09, security item #14).
 *
 * <p>A customer signed in to the Super app asks for a code ({@link #issue}); the
 * till presents it in place of the phone. One live code per customer: a new one
 * replaces the old. A code has two spellings, both resolving to the same record:
 * <ul>
 *   <li>the QR payload, {@code IBPC1.} + 128 random bits (base64url), what the
 *   till scans;</li>
 *   <li>a 6-digit number the customer reads out when the till cannot scan.</li>
 * </ul>
 *
 * <h2>Nothing in Redis can be turned back into a code or a phone's key</h2>
 * Every key is an HMAC-SHA256 under a SUB-KEY of {@code loyalty.qr.secret}
 * ({@code HMAC(qrSecret, "innbucks-loyalty:presence-code:v1")}), never a bare
 * hash: a bare hash of a 6-digit number is reversed by trying a million values.
 * The record holds the phone (it is what a code resolves to) and the HMAC of the
 * till that first presented it, never the code.
 * <pre>
 *   loyalty:presence:c:&lt;hmac(phone)&gt;  hash  phone, tenant, num, qr, state, till, ref, token
 *   loyalty:presence:n:&lt;hmac(number)&gt; string → hmac(phone)
 *   loyalty:presence:q:&lt;hmac(qr)&gt;     string → hmac(phone)
 * </pre>
 * All three are written by ONE script with the same {@code PX} TTL (Redis runs
 * {@code noeviction}: every key carries a TTL set in the same call). Later writes
 * are {@code HSET}s on the existing record, which keep its TTL, and every script
 * that writes checks the record exists first, so none can create a key without one.
 *
 * <h2>A code's life</h2>
 * <ul>
 *   <li>{@code LIVE}: issued. The first till that presents it (a lookup or a
 *   spend) BINDS it: no other till can use it afterwards.</li>
 *   <li>{@code SPENDING}: a till's burn or checkout is running on it. A second,
 *   concurrent spend of the code is refused, unless it carries the same
 *   reference (a retry of the same sale, which the reference itself dedups).</li>
 *   <li>{@code SPENT}: the spend succeeded. The code is used up; only the SAME
 *   till retrying the SAME reference still resolves it (a replay), so a till that
 *   lost the response can retry exactly as with a phone. A spend that FAILED
 *   puts the code back to {@code LIVE} for that till.</li>
 * </ul>
 * A balance lookup does not use the code up: it answers only a LIVE code, for the
 * till it is bound to, so the till can look up and then charge on one scan.
 *
 * <p>Redis unavailable: {@code 503 PRESENCE_UNAVAILABLE}, never a guess. There is
 * no in-memory fallback on purpose: a code is a credential, and one replica's
 * memory cannot answer for another's.
 */
public class PresenceCodeService {

    private static final Logger log = LoggerFactory.getLogger(PresenceCodeService.class);

    static final String PREFIX = "loyalty:presence:";
    static final String RECORD_PREFIX = PREFIX + "c:";
    static final String NUMBER_PREFIX = PREFIX + "n:";
    static final String QR_PREFIX = PREFIX + "q:";

    /** The QR payload's prefix: versioned, so a later format can live beside it. */
    public static final String QR_SCHEME = "IBPC1.";

    private static final Pattern SIX_DIGITS = Pattern.compile("\\d{6}");
    private static final Pattern QR_SHAPE = Pattern.compile("IBPC1\\.[A-Za-z0-9_-]{22}");
    private static final String SUB_KEY_LABEL = "innbucks-loyalty:presence-code:v1";
    private static final int ISSUE_ATTEMPTS = 5;

    public static final String UNAVAILABLE_CODE = "PRESENCE_UNAVAILABLE";
    public static final String UNAVAILABLE_MESSAGE =
            "Presence codes are unavailable right now. Please try again shortly.";

    /**
     * Issue. KEYS: record, number index, qr index. ARGV: phone, tenant ("" =
     * any), number hmac, qr hmac, ttl ms, phone hmac, number prefix, qr prefix.
     * Returns 0 when the number or qr index is taken (pick another), else 1. The
     * old record's indexes are deleted only while they still point at this phone.
     */
    static final RedisScript<Long> ISSUE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[2]) == 1 or redis.call('EXISTS', KEYS[3]) == 1 then
              return 0
            end
            local old = redis.call('HMGET', KEYS[1], 'num', 'qr')
            if old[1] then
              local k = ARGV[7] .. old[1]
              if redis.call('GET', k) == ARGV[6] then redis.call('DEL', k) end
            end
            if old[2] then
              local k = ARGV[8] .. old[2]
              if redis.call('GET', k) == ARGV[6] then redis.call('DEL', k) end
            end
            redis.call('DEL', KEYS[1])
            redis.call('HSET', KEYS[1], 'phone', ARGV[1], 'tenant', ARGV[2], 'num', ARGV[3], 'qr', ARGV[4],
                       'state', 'LIVE', 'till', '', 'ref', '', 'token', '')
            redis.call('PEXPIRE', KEYS[1], ARGV[5])
            redis.call('SET', KEYS[2], ARGV[6], 'PX', ARGV[5])
            redis.call('SET', KEYS[3], ARGV[6], 'PX', ARGV[5])
            return 1
            """, Long.class);

    /**
     * Resolve. KEYS: the number or qr index. ARGV: that index's hmac, its field
     * ('num' | 'qr'), tenant, till hmac, mode ('LOOKUP' | 'SPEND'), reference
     * ("" = none), spend token, record prefix. Returns {'MISS'} or
     * {'OK' | 'REPLAY', phone, phone hmac, newly bound '1' | '0'}.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static final RedisScript<List> RESOLVE_SCRIPT = new DefaultRedisScript<>("""
            local cust = redis.call('GET', KEYS[1])
            if not cust then return {'MISS'} end
            local rec = ARGV[8] .. cust
            local f = redis.call('HMGET', rec, 'phone', 'tenant', ARGV[2], 'state', 'till', 'ref')
            local phone, tenant, idx, state, till, ref = f[1], f[2], f[3], f[4], f[5], f[6]
            if not phone or idx ~= ARGV[1] then return {'MISS'} end
            if tenant ~= '' and tenant ~= ARGV[3] then return {'MISS'} end
            if till ~= '' and till ~= ARGV[4] then return {'MISS'} end
            local bound = '0'
            if till == '' then bound = '1' end
            if ARGV[5] == 'LOOKUP' then
              if state ~= 'LIVE' then return {'MISS'} end
              redis.call('HSET', rec, 'till', ARGV[4])
              return {'OK', phone, cust, bound}
            end
            if state == 'LIVE' then
              redis.call('HSET', rec, 'till', ARGV[4], 'state', 'SPENDING', 'ref', ARGV[6], 'token', ARGV[7])
              return {'OK', phone, cust, bound}
            end
            if ARGV[6] ~= '' and ref == ARGV[6] then
              if state == 'SPENT' then return {'REPLAY', phone, cust, '0'} end
              if state == 'SPENDING' then return {'OK', phone, cust, '0'} end
            end
            return {'MISS'}
            """, List.class);

    /**
     * Finish a spend. KEYS: the record. ARGV: till hmac, spend token, outcome
     * ('SPENT' | 'RELEASE'), unbind ('1' when this spend bound the code).
     * SPENT: the code is used up. RELEASE (the spend failed): back to LIVE, but
     * only by the spend that took it; a code this spend bound is unbound again, so
     * a till that was then refused (another merchant's, say) cannot hold it.
     */
    static final RedisScript<Long> FINISH_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
            local f = redis.call('HMGET', KEYS[1], 'till', 'state', 'token')
            if f[1] ~= ARGV[1] then return 0 end
            if ARGV[3] == 'SPENT' then
              if f[2] == 'SPENDING' or f[2] == 'LIVE' then
                redis.call('HSET', KEYS[1], 'state', 'SPENT', 'token', '')
                return 1
              end
              return 0
            end
            if f[2] == 'SPENDING' and f[3] == ARGV[2] then
              local till = ARGV[1]
              if ARGV[4] == '1' then till = '' end
              redis.call('HSET', KEYS[1], 'state', 'LIVE', 'token', '', 'ref', '', 'till', till)
              return 1
            end
            return 0
            """, Long.class);

    /** A code handed to the customer. Never logged. */
    public record Issued(String qrPayload, String code, Instant expiresAt, long ttlSeconds) {
        @Override
        public String toString() {
            return "Issued[expiresAt=" + expiresAt + "]";
        }
    }

    /** How a till uses a code. */
    public enum Mode { LOOKUP, SPEND }

    public enum Outcome { OK, REPLAY, MISS }

    /**
     * What a code resolved to. {@code recordKey} and {@code newlyBound} let the
     * caller finish a spend; {@code phone} is null on a MISS.
     */
    public record Resolution(Outcome outcome, String phone, String recordKey, boolean newlyBound) {
        static final Resolution MISS = new Resolution(Outcome.MISS, null, null, false);

        @Override
        public String toString() {
            return "Resolution[" + outcome + "]";
        }
    }

    private final TillPresenceProperties props;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final byte[] subKey;

    public PresenceCodeService(TillPresenceProperties props, ObjectProvider<StringRedisTemplate> redisProvider,
                               String qrSecret, Clock clock) {
        this.props = props;
        this.redisProvider = redisProvider;
        this.clock = clock;
        this.subKey = hmac(qrSecret.getBytes(StandardCharsets.UTF_8), SUB_KEY_LABEL);
    }

    /**
     * A new code for {@code e164Phone}, replacing any live one. {@code tenantId}
     * null = usable at a till of any tenant.
     *
     * @throws LoyaltyException 503 PRESENCE_UNAVAILABLE when Redis cannot answer
     */
    public Issued issue(String e164Phone, UUID tenantId) {
        StringRedisTemplate redis = requireRedis();
        long ttlMs = props.codeTtl().toMillis();
        String phoneRef = hex(hmac(subKey, "p:" + e164Phone));
        for (int attempt = 0; attempt < ISSUE_ATTEMPTS; attempt++) {
            String number = String.format("%06d", random.nextInt(1_000_000));
            byte[] qrBytes = new byte[16];
            random.nextBytes(qrBytes);
            String qr = QR_SCHEME + Base64.getUrlEncoder().withoutPadding().encodeToString(qrBytes);
            String numHash = numberHash(number);
            String qrHash = qrHash(qr);
            Instant now = clock.instant();
            Long ok;
            try {
                ok = redis.execute(ISSUE_SCRIPT,
                        List.of(RECORD_PREFIX + phoneRef, NUMBER_PREFIX + numHash, QR_PREFIX + qrHash),
                        e164Phone, tenantId == null ? "" : tenantId.toString(), numHash, qrHash,
                        Long.toString(ttlMs), phoneRef, NUMBER_PREFIX, QR_PREFIX);
            } catch (RuntimeException e) {
                log.warn("Presence code: Redis unavailable to issue a code ({})", e.toString());
                throw unavailable();
            }
            if (ok != null && ok == 1L) {
                return new Issued(qr, number, now.plusMillis(ttlMs), props.codeTtl().toSeconds());
            }
        }
        // Five clashes in a row means the number space is crowded: refuse, never reuse.
        log.warn("Presence code: no free number after {} attempts", ISSUE_ATTEMPTS);
        throw unavailable();
    }

    /**
     * Resolves a code a till presents. Anything that is not a code the till may use
     * (malformed, unknown, expired, another tenant's, another till's, used) is a MISS.
     *
     * @param tillRef   the presenting till's identity (see {@link #tillRef})
     * @param reference the spend's reference, or null; only a SPEND reads it
     * @param token     a fresh value per spend attempt; only a SPEND reads it
     * @throws LoyaltyException 503 PRESENCE_UNAVAILABLE when Redis cannot answer
     */
    public Resolution resolve(String rawCode, UUID tenantId, String tillRef, Mode mode,
                              String reference, String token) {
        String code = normalize(rawCode);
        if (code == null) {
            return Resolution.MISS;
        }
        StringRedisTemplate redis = requireRedis();
        boolean number = SIX_DIGITS.matcher(code).matches();
        String hash = number ? numberHash(code) : qrHash(code);
        List<?> r;
        try {
            r = redis.execute(RESOLVE_SCRIPT, List.of((number ? NUMBER_PREFIX : QR_PREFIX) + hash),
                    hash, number ? "num" : "qr", tenantId == null ? "" : tenantId.toString(), tillRef,
                    mode.name(), reference == null ? "" : reference, token == null ? "" : token,
                    RECORD_PREFIX);
        } catch (RuntimeException e) {
            log.warn("Presence code: Redis unavailable to resolve a code ({})", e.toString());
            throw unavailable();
        }
        if (r == null || r.isEmpty() || "MISS".equals(String.valueOf(r.get(0))) || r.size() < 4) {
            return Resolution.MISS;
        }
        Outcome outcome = "REPLAY".equals(String.valueOf(r.get(0))) ? Outcome.REPLAY : Outcome.OK;
        return new Resolution(outcome, String.valueOf(r.get(1)), RECORD_PREFIX + r.get(2),
                "1".equals(String.valueOf(r.get(3))));
    }

    /**
     * Ends a spend: {@code spent} uses the code up; otherwise it goes back to
     * LIVE (and is unbound when this spend bound it). Never throws: the sale's
     * own outcome is already decided. A SPENT that cannot be written leaves the
     * code usable by the same till until its TTL, which is logged.
     */
    public void finish(String recordKey, String tillRef, String token, boolean newlyBound, boolean spent) {
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            log.warn("Presence code: no Redis to finish a spend; the code ends with its TTL");
            return;
        }
        try {
            redis.execute(FINISH_SCRIPT, List.of(recordKey), tillRef, token == null ? "" : token,
                    spent ? "SPENT" : "RELEASE", newlyBound ? "1" : "0");
        } catch (RuntimeException e) {
            log.warn("Presence code: Redis unavailable to finish a spend ({}); the code ends with its TTL",
                    e.toString());
        }
    }

    /** The till identity as stored on a record: an HMAC, never the account id itself. */
    public String tillRef(String tillIdentity) {
        return hex(hmac(subKey, "t:" + tillIdentity));
    }

    /**
     * A presented code in canonical form, or null when it cannot be one: 6 digits
     * (spaces and hyphens dropped, "482 913"), or the QR payload as scanned.
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (QR_SHAPE.matcher(trimmed).matches()) {
            return trimmed;
        }
        String digits = trimmed.replace(" ", "").replace("-", "");
        return SIX_DIGITS.matcher(digits).matches() ? digits : null;
    }

    String numberHash(String sixDigits) {
        return hex(hmac(subKey, "n:" + sixDigits));
    }

    String qrHash(String payload) {
        return hex(hmac(subKey, "q:" + payload));
    }

    String phoneRef(String e164Phone) {
        return hex(hmac(subKey, "p:" + e164Phone));
    }

    private StringRedisTemplate requireRedis() {
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            throw unavailable();
        }
        return redis;
    }

    static LoyaltyException unavailable() {
        return new LoyaltyException(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE_CODE, UNAVAILABLE_MESSAGE);
    }

    private static byte[] hmac(byte[] key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is always available", e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}

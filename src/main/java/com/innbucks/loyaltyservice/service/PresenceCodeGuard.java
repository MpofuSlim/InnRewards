package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.TillPresenceProperties;
import com.innbucks.loyaltyservice.config.VoucherGuardProperties;
import com.innbucks.loyaltyservice.exception.PresenceAttemptsLockedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * The wrong-presence-code lockout (2026-12-09): the voucher-guess lockout's
 * rules ({@link VoucherGuessGuard}), counted for TWO identities at once:
 * <ul>
 *   <li>the TILL, i.e. the caller's account (a POS key's id, a cashier's login):
 *   {@code tillMaxFailures} (5) wrong codes in {@code guardWindow} (15 minutes)
 *   lock that till out of presence codes for {@code guardLockDuration} (30);</li>
 *   <li>the OUTLET, the shop the code is presented at (or, for a till whose call
 *   names no shop, the merchant): {@code outletMaxFailures} (20) lock every till
 *   there. A shop with many logins cannot multiply the budget by its logins.</li>
 * </ul>
 * A 6-digit code has a million values, so without this a till could work through
 * live codes; with it, an outlet guesses at most 20 in 15 minutes.
 *
 * <p>The same machinery as the voucher guard, reused rather than copied: its two
 * Lua scripts (a sliding log of misses, a sliding set of in-flight reservations,
 * and the lock, every key with a TTL in the same script) and its in-memory
 * {@code FallbackStore}, under this guard's own key prefix
 * ({@code loyalty:presence-guard:{<ref>}:...}, the ref a SHA-256 prefix of the
 * identity). An attempt is RESERVED before the code is looked up and settled
 * after, so a burst of parallel guesses cannot all pass the check first.
 * Redis absent or failing: the in-memory store applies the same rules (never
 * fail open, never 503). Nothing escapes except {@link PresenceAttemptsLockedException}.
 *
 * <p>Not a Spring bean on its own: {@link TillPresence} builds it.
 */
public class PresenceCodeGuard {

    private static final Logger log = LoggerFactory.getLogger(PresenceCodeGuard.class);

    static final String KEY_PREFIX = "loyalty:presence-guard:";

    /** One identity the guard counts under: {@code kind} is till | shop | merchant. */
    public record Identity(String kind, String value) {
        String id() {
            return kind + ":" + value;
        }
    }

    /** The reservations taken for one attempt, settled together. */
    public static final class Attempt {
        private final List<Identity> who = new ArrayList<>();
        private final List<String> reservations = new ArrayList<>();
        private final List<VoucherGuessGuard.FallbackStore> stores = new ArrayList<>();
        private final List<VoucherGuardProperties> settings = new ArrayList<>();
        private boolean settled;
    }

    private final TillPresenceProperties props;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final Clock clock;
    private final VoucherGuardProperties tillSettings;
    private final VoucherGuardProperties outletSettings;
    private final VoucherGuessGuard.FallbackStore tillFallback;
    private final VoucherGuessGuard.FallbackStore outletFallback;

    public PresenceCodeGuard(TillPresenceProperties props, ObjectProvider<StringRedisTemplate> redisProvider,
                             Clock clock) {
        this.props = props;
        this.redisProvider = redisProvider;
        this.clock = clock;
        this.tillSettings = props.tillGuard();
        this.outletSettings = props.outletGuard();
        this.tillFallback = new VoucherGuessGuard.FallbackStore(tillSettings);
        this.outletFallback = new VoucherGuessGuard.FallbackStore(outletSettings);
    }

    /**
     * Reserves one attempt for the till and the outlet (either may be null).
     *
     * @throws PresenceAttemptsLockedException when either is locked or out of budget;
     *         nothing stays reserved then
     */
    public Attempt admit(Identity till, Identity outlet) {
        Attempt a = new Attempt();
        if (!props.guardEnabled()) {
            return a;
        }
        try {
            reserve(a, till, tillSettings, tillFallback);
            reserve(a, outlet, outletSettings, outletFallback);
        } catch (PresenceAttemptsLockedException locked) {
            release(a);
            throw locked;
        }
        return a;
    }

    /** The attempt was a wrong code: count it for every identity. Never throws. */
    public void miss(Attempt a) {
        if (a.settled) {
            return;
        }
        a.settled = true;
        for (int i = 0; i < a.who.size(); i++) {
            try {
                if (missInStore(a.who.get(i), a.reservations.get(i), a.settings.get(i), a.stores.get(i))) {
                    log.warn("Presence codes locked for {} ref {} after {} wrong codes within {}; lock lasts {}",
                            a.who.get(i).kind(), ref(a.who.get(i)), a.settings.get(i).maxFailures(),
                            a.settings.get(i).window(), a.settings.get(i).lockDuration());
                }
            } catch (RuntimeException unexpected) {
                log.warn("Presence guard could not record a miss", unexpected);
            }
        }
    }

    /** The attempt was not a wrong code: give every reservation back. Never throws. */
    public void release(Attempt a) {
        if (a.settled) {
            return;
        }
        a.settled = true;
        for (int i = 0; i < a.who.size(); i++) {
            Identity who = a.who.get(i);
            String reservation = a.reservations.get(i);
            a.stores.get(i).release(who.id(), reservation);
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis == null) {
                continue;
            }
            try {
                redis.opsForZSet().remove(inFlightKey(who), reservation);
            } catch (RuntimeException e) {
                // The reservation ages out of the window on its own.
                log.warn("Presence guard: Redis unavailable to release a reservation ({})", e.toString());
            }
        }
    }

    // ------------------------------------------------------------------ internals

    private void reserve(Attempt a, Identity who, VoucherGuardProperties s,
                         VoucherGuessGuard.FallbackStore store) {
        if (who == null) {
            return;
        }
        String reservation = UUID.randomUUID().toString();
        long[] verdict;
        try {
            verdict = admitInStore(who, reservation, s, store);
        } catch (RuntimeException unexpected) {
            log.warn("Presence guard admit failed unexpectedly; allowing the attempt", unexpected);
            return;
        }
        if (verdict[0] != VoucherGuessGuard.ADMITTED) {
            throw new PresenceAttemptsLockedException((verdict[1] + 999) / 1000);
        }
        a.who.add(who);
        a.reservations.add(reservation);
        a.stores.add(store);
        a.settings.add(s);
    }

    private long[] admitInStore(Identity who, String reservation, VoucherGuardProperties s,
                                VoucherGuessGuard.FallbackStore store) {
        String id = who.id();
        long now = clock.millis();
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            return store.admit(id, reservation, now);
        }
        long ownLock = store.lockRemaining(id, now, false);
        if (ownLock > 0) {
            return new long[]{VoucherGuessGuard.LOCKED, ownLock};
        }
        try {
            List<?> r = redis.execute(VoucherGuessGuard.ADMIT_SCRIPT, keys(who),
                    Long.toString(s.window().toMillis()),
                    Long.toString(s.lockDuration().toMillis()),
                    Integer.toString(s.maxFailures()),
                    reservation);
            long state = asLong(r, 0);
            long ms = asLong(r, 1);
            if (state == VoucherGuessGuard.LOCKED && ms > 0) {
                store.mirror(id, now + ms);
            }
            return new long[]{state, ms};
        } catch (RuntimeException e) {
            log.warn("Presence guard: Redis unavailable to admit an attempt ({}); using the in-memory store",
                    e.toString());
            return store.admit(id, reservation, now);
        }
    }

    private boolean missInStore(Identity who, String reservation, VoucherGuardProperties s,
                                VoucherGuessGuard.FallbackStore store) {
        String id = who.id();
        long now = clock.millis();
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            return store.miss(id, reservation, now);
        }
        try {
            List<?> r = redis.execute(VoucherGuessGuard.MISS_SCRIPT, keys(who),
                    Long.toString(s.window().toMillis()),
                    Long.toString(s.lockDuration().toMillis()),
                    Integer.toString(s.maxFailures()),
                    reservation);
            long remaining = asLong(r, 1);
            if (remaining > 0) {
                store.mirror(id, now + remaining);
            }
            return asLong(r, 0) == 1;
        } catch (RuntimeException e) {
            log.warn("Presence guard: Redis unavailable to record a miss ({}); using the in-memory store",
                    e.toString());
            return store.miss(id, reservation, now);
        }
    }

    private static List<String> keys(Identity who) {
        return List.of(failuresKey(who), inFlightKey(who), lockKey(who));
    }

    static String failuresKey(Identity who) {
        return KEY_PREFIX + "{" + ref(who) + "}:fails";
    }

    static String inFlightKey(Identity who) {
        return KEY_PREFIX + "{" + ref(who) + "}:inflight";
    }

    static String lockKey(Identity who) {
        return KEY_PREFIX + "{" + ref(who) + "}:lock";
    }

    /**
     * The identity's reference in Redis keys and logs: the first 32 hex chars of
     * SHA-256 over {@code kind:value}. An operator lifts a lock by hand with
     * {@code printf 'shop:<uuid>' | sha256sum | cut -c1-32}, then {@code DEL}s the
     * {@code :lock} and {@code :fails} keys.
     */
    static String ref(Identity who) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(who.id().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    private static long asLong(List<?> reply, int index) {
        if (reply == null || reply.size() <= index) {
            return 0;
        }
        Object o = reply.get(index);
        return o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o));
    }
}

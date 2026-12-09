package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.TillPresenceProperties;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.PresenceAttemptsLockedException;
import com.innbucks.loyaltyservice.security.AccessPolicy;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.UUID;

/**
 * The till's side of the customer presence code (2026-12-09, security item #14):
 * who may present a code, the wrong-code lockout, the {@code LOYALTY_TILL_REQUIRE_PRESENCE}
 * switch and the metrics, around {@link PresenceCodeService}.
 *
 * <p>Why it exists: a till (a POS key's token, a cashier) looked up any phone's
 * points and spent them by TYPING a number, so anyone with a till could read and
 * burn any customer's balance without the customer there. A code only the
 * customer's own phone can show proves they are at the counter.
 *
 * <p>Additive: a till that keeps sending the phone is served exactly as before
 * until the switch is turned on (the POS guide v3.0 cut-over), and every such
 * request is counted on {@code loyalty.till.phone_form} so the cut-over can be
 * timed by the numbers.
 */
@Component
public class TillPresence {

    public static final String INVALID_CODE = "PRESENCE_CODE_INVALID";
    public static final String INVALID_MESSAGE =
            "This presence code is not valid. Ask the customer to show a new one.";
    public static final String REQUIRED_CODE = "PRESENCE_CODE_REQUIRED";
    public static final String REQUIRED_MESSAGE =
            "Ask the customer to show the presence code from their InnBucks app, and send it as presenceCode.";
    public static final String TILL_ONLY_CODE = "PRESENCE_CODE_TILL_ONLY";
    public static final String TILL_ONLY_MESSAGE =
            "A presence code is presented at a till, not by the customer.";

    /** A spend's hold on a code, to be finished with {@link #spent} or {@link #release}. */
    public record Claim(String phone, boolean replay, String recordKey, String tillRef, String token,
                        boolean newlyBound) {
        @Override
        public String toString() {
            return "Claim[replay=" + replay + "]";
        }
    }

    private final TillPresenceProperties props;
    private final PresenceCodeService codes;
    private final PresenceCodeGuard guard;
    private final LoyaltyMetrics metrics;

    @Autowired
    public TillPresence(TillPresenceProperties props, LoyaltyProperties loyalty,
                        ObjectProvider<StringRedisTemplate> redisProvider, LoyaltyMetrics metrics) {
        this(props, new PresenceCodeService(props, redisProvider, loyalty.qr().secret(), Clock.systemUTC()),
                new PresenceCodeGuard(props, redisProvider, Clock.systemUTC()), metrics);
    }

    public TillPresence(TillPresenceProperties props, PresenceCodeService codes, PresenceCodeGuard guard,
                        LoyaltyMetrics metrics) {
        this.props = props;
        this.codes = codes;
        this.guard = guard;
        this.metrics = metrics;
    }

    /**
     * Presence switched off and no Redis: for code that builds a controller by
     * hand. The phone form is served as before; a presented code is 503.
     */
    public static TillPresence disabled() {
        TillPresenceProperties defaults = TillPresenceProperties.defaults();
        ObjectProvider<StringRedisTemplate> none = new NoRedis();
        return new TillPresence(defaults,
                new PresenceCodeService(defaults, none, "presence-disabled", Clock.systemUTC()),
                new PresenceCodeGuard(defaults, none, Clock.systemUTC()),
                new LoyaltyMetrics(new SimpleMeterRegistry()));
    }

    /** True once {@code LOYALTY_TILL_REQUIRE_PRESENCE} is on. */
    public boolean required() {
        return props.requirePresence();
    }

    /** The codes service, for the Super app's issue endpoint. */
    public PresenceCodeService codes() {
        return codes;
    }

    public void issued() {
        metrics.incPresenceCode(LoyaltyMetrics.PRESENCE_ISSUED);
    }

    /**
     * A till named the customer without a code. Counted; refused with
     * {@code 400 PRESENCE_CODE_REQUIRED} once the switch is on.
     */
    public void phoneForm(String endpoint) {
        if (props.requirePresence()) {
            metrics.incTillPhoneForm(endpoint, LoyaltyMetrics.PHONE_FORM_REFUSED);
            throw LoyaltyException.badRequest(REQUIRED_CODE, REQUIRED_MESSAGE);
        }
        metrics.incTillPhoneForm(endpoint, LoyaltyMetrics.PHONE_FORM_ALLOWED);
    }

    /**
     * The phone behind a code presented for a balance lookup. The code is bound
     * to this till and stays usable for its spend.
     */
    public String lookup(UUID tenantId, String code, PresenceCodeGuard.Identity outlet) {
        String till = requireTill();
        PresenceCodeService.Resolution r = resolve(tenantId, code, till, outlet,
                PresenceCodeService.Mode.LOOKUP, null, null);
        metrics.incPresenceCode(LoyaltyMetrics.PRESENCE_LOOKED_UP);
        return r.phone();
    }

    /**
     * Holds a code for a spend (a burn, or a checkout). Finish it with
     * {@link #spent} when the spend succeeded, {@link #release} when it did not.
     *
     * @param reference the spend's own reference; the same till resending it
     *                  after the code was spent gets the phone again (a replay)
     */
    public Claim claimForSpend(UUID tenantId, String code, PresenceCodeGuard.Identity outlet, String reference) {
        String till = requireTill();
        String token = UUID.randomUUID().toString();
        String ref = reference == null || reference.isBlank() ? null : reference;
        PresenceCodeService.Resolution r = resolve(tenantId, code, till, outlet,
                PresenceCodeService.Mode.SPEND, ref, token);
        boolean replay = r.outcome() == PresenceCodeService.Outcome.REPLAY;
        if (replay) {
            metrics.incPresenceCode(LoyaltyMetrics.PRESENCE_REPLAYED);
        }
        return new Claim(r.phone(), replay, r.recordKey(), codes.tillRef(till), token, r.newlyBound());
    }

    /** The spend succeeded: the code is used up. Null-safe, never throws. */
    public void spent(Claim claim) {
        if (claim == null || claim.replay()) {
            return;
        }
        codes.finish(claim.recordKey(), claim.tillRef(), claim.token(), claim.newlyBound(), true);
        metrics.incPresenceCode(LoyaltyMetrics.PRESENCE_SPENT);
    }

    /** The spend failed: the code goes back to the till for a retry. Null-safe, never throws. */
    public void release(Claim claim) {
        if (claim == null || claim.replay()) {
            return;
        }
        codes.finish(claim.recordKey(), claim.tillRef(), claim.token(), claim.newlyBound(), false);
    }

    /** The outlet identity of a shop. */
    public static PresenceCodeGuard.Identity shop(UUID shopId) {
        return shopId == null ? null : new PresenceCodeGuard.Identity("shop", shopId.toString());
    }

    /**
     * The outlet of a call that names no shop in its path: the caller's shop,
     * else the merchant the call acts at, else none.
     */
    public static PresenceCodeGuard.Identity outletOf(UUID merchantId) {
        UUID shopId = CallerDetails.currentShopId();
        if (shopId != null) {
            return shop(shopId);
        }
        return merchantId == null ? null : new PresenceCodeGuard.Identity("merchant", merchantId.toString());
    }

    // ------------------------------------------------------------------ internals

    private PresenceCodeService.Resolution resolve(UUID tenantId, String code, String till,
                                                   PresenceCodeGuard.Identity outlet,
                                                   PresenceCodeService.Mode mode, String reference,
                                                   String token) {
        PresenceCodeGuard.Attempt attempt;
        try {
            attempt = guard.admit(new PresenceCodeGuard.Identity("till", till), outlet);
        } catch (PresenceAttemptsLockedException locked) {
            metrics.incPresenceCode(LoyaltyMetrics.PRESENCE_LOCKED);
            throw locked;
        }
        PresenceCodeService.Resolution r;
        try {
            r = codes.resolve(code, tenantId, codes.tillRef(till), mode, reference, token);
        } catch (RuntimeException unavailable) {
            guard.release(attempt);
            metrics.incPresenceCode(LoyaltyMetrics.PRESENCE_UNAVAILABLE);
            throw unavailable;
        }
        if (r.outcome() == PresenceCodeService.Outcome.MISS) {
            guard.miss(attempt);
            metrics.incPresenceCode(LoyaltyMetrics.PRESENCE_REFUSED);
            throw LoyaltyException.forbidden(INVALID_CODE, INVALID_MESSAGE);
        }
        guard.release(attempt);
        return r;
    }

    /**
     * The presenting till's identity, after the policy says the caller may present
     * a code at all: the account (a POS key's id, a cashier's login), else the
     * token subject. A caller with neither cannot be bound to, so it is refused.
     */
    private static String requireTill() {
        if (!AccessPolicy.mayPresentPresenceCode()) {
            throw LoyaltyException.forbidden(TILL_ONLY_CODE, TILL_ONLY_MESSAGE);
        }
        UUID account = CallerDetails.currentUserId();
        if (account != null) {
            return account.toString();
        }
        String subject = CallerDetails.currentEmail();
        if (subject != null && !subject.isBlank()) {
            return "sub:" + subject.strip();
        }
        throw LoyaltyException.forbidden(INVALID_CODE, INVALID_MESSAGE);
    }

    /** An ObjectProvider with no Redis, for {@link #disabled()}. */
    private static final class NoRedis implements ObjectProvider<StringRedisTemplate> {
        @Override
        public StringRedisTemplate getObject(Object... args) {
            throw new IllegalStateException("no Redis");
        }

        @Override
        public StringRedisTemplate getObject() {
            throw new IllegalStateException("no Redis");
        }

        @Override
        public StringRedisTemplate getIfAvailable() {
            return null;
        }

        @Override
        public StringRedisTemplate getIfUnique() {
            return null;
        }
    }
}

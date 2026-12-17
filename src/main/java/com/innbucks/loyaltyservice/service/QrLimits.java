package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.QrLimitProperties;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.repository.QrTokenRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounds on QR codes (2026-12-17, "Lookups, QR codes and guess locks are
 * bounded per caller" in CLAUDE.md), used by {@link QrService}:
 *
 * <ol>
 *   <li><b>The TTL cap</b> ({@link #ttl}): a requested {@code ttlSeconds} above
 *       {@code max-ttl-seconds} (900) is lowered to it when the caller's kind is
 *       enforced, and only counted ({@code would_clamp}) when watched. Never
 *       refused: the answer's shape is the same, only {@code expiresAt} is
 *       earlier. The configured default TTL is never lowered.</li>
 *   <li><b>The live-QR cap</b> ({@link #requireRoomForLive}): at most
 *       {@code max-live-per-issuer} (50) unused, unexpired QR codes per issuer
 *       ({@code qr_tokens.issued_by}, V83). Enforced: counted under the issuer's
 *       advisory lock, so a burst cannot each see room, and refused
 *       {@code 429 QR_LIMIT_REACHED} with {@code Retry-After} = when the first of
 *       them expires. Watched: counted without the lock ({@code would_refuse}),
 *       allowed.</li>
 *   <li><b>The consume-miss evidence budget</b> ({@link #recordMissEvidence}): a
 *       consume of an unknown token is a QR_NOT_FOUND fraud row; past
 *       {@code miss-evidence-per-hour} (20) for one caller in an hour the same
 *       404 is answered and no row is written. Redis unavailable: the row is
 *       written, as before.</li>
 * </ol>
 *
 * <p><b>Who is watched and who is enforced.</b> A merchant QR is issued by a
 * till's supervisor (POS guide v2.6), so every issuer that is not a plain
 * customer is the TILL kind, {@code watch} by default: nothing a partner sees
 * changes until a host enforces it with a guide update. A plain customer's
 * transfer QR (the Super app) is the CUSTOMER kind, {@code enforce} by default.
 */
@Component
public class QrLimits {

    private static final Logger log = LoggerFactory.getLogger(QrLimits.class);

    static final String LIMIT_METRIC = "loyalty.qr.limit";
    static final String MISS_METRIC = "loyalty.qr.consume_miss";
    static final String MISS_KEY_PREFIX = "loyalty:qr:miss:";

    static final String CHECK_TTL = "ttl";
    static final String CHECK_LIVE = "live";
    static final String CALLER_TILL = "till";
    static final String CALLER_CUSTOMER = "customer";
    static final String WOULD_CLAMP = "would_clamp";
    static final String CLAMPED = "clamped";
    static final String WOULD_REFUSE = "would_refuse";
    static final String REFUSED = "refused";
    static final String MISS_RECORDED = "recorded";
    static final String MISS_NOT_RECORDED = "not_recorded";
    static final String MISS_UNCHECKED = "unchecked";

    private final QrLimitProperties props;
    private final QrTokenRepository qrs;
    private final FixedWindowCounter counter;
    private final MeterRegistry meters;
    private final Clock clock;
    private final boolean off;
    private final LimitBreaches breaches;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    @Autowired
    public QrLimits(QrLimitProperties props, QrTokenRepository qrs, FixedWindowCounter counter,
                    ObjectProvider<MeterRegistry> meters) {
        this(props, qrs, counter, meters.getIfAvailable(), Clock.systemUTC(), false);
    }

    QrLimits(QrLimitProperties props, QrTokenRepository qrs, FixedWindowCounter counter,
             MeterRegistry meters, Clock clock, boolean off) {
        this.props = props;
        this.qrs = qrs;
        this.counter = counter;
        this.meters = meters;
        this.clock = clock;
        this.off = off;
        this.breaches = new LimitBreaches(log, "QR limit", null, clock);
        if (meters != null) {
            // Registered at 0 at startup: increase() cannot see a series' first sample.
            for (String caller : List.of(CALLER_TILL, CALLER_CUSTOMER)) {
                limitCounter(CHECK_TTL, caller, WOULD_CLAMP);
                limitCounter(CHECK_TTL, caller, CLAMPED);
                limitCounter(CHECK_LIVE, caller, WOULD_REFUSE);
                limitCounter(CHECK_LIVE, caller, REFUSED);
            }
            for (String outcome : List.of(MISS_RECORDED, MISS_NOT_RECORDED, MISS_UNCHECKED)) {
                missCounter(outcome);
            }
        }
    }

    /**
     * Limits that check nothing and count nothing: what a QrService built by
     * hand in a unit test uses. Never wired in the application.
     */
    public static QrLimits off() {
        return new QrLimits(QrLimitProperties.defaults(), null, null, null, Clock.systemUTC(), true);
    }

    /**
     * The TTL a QR is issued with, for a {@code requested} TTL already raised to
     * the 30-second floor. Lowered to {@code max-ttl-seconds} only when the
     * caller's kind is enforced; counted either way.
     */
    public int ttl(int requested) {
        if (off || requested <= props.maxTtlSeconds()) {
            return requested;
        }
        String caller = callerKind();
        LimitMode mode = modeOf(caller);
        if (!mode.checks()) {
            return requested;
        }
        boolean clamp = mode == LimitMode.ENFORCE;
        inc(limitCounter(CHECK_TTL, caller, clamp ? CLAMPED : WOULD_CLAMP));
        breaches.breached(mode, CHECK_TTL, caller + ":" + CallerDetails.currentUserId(),
                () -> "caller=" + caller + " userId=" + CallerDetails.currentUserId() + " ttl=" + requested
                        + " max=" + props.maxTtlSeconds());
        return clamp ? props.maxTtlSeconds() : requested;
    }

    /**
     * Refuses a new QR when {@code issuer} already has {@code max-live-per-issuer}
     * live ones and its kind is enforced (taking the issuer's advisory lock
     * first, so it must run inside the issue's transaction); counts it when
     * watched. A null issuer is not capped.
     *
     * @throws TooManyRequestsException {@code 429 QR_LIMIT_REACHED}
     */
    public void requireRoomForLive(UUID issuer) {
        if (off || issuer == null || props.maxLivePerIssuer() <= 0) {
            return;
        }
        String caller = callerKind();
        LimitMode mode = modeOf(caller);
        if (!mode.checks()) {
            return;
        }
        boolean enforce = mode == LimitMode.ENFORCE;
        if (enforce) {
            qrs.lockIssuer(issuer.toString());
        }
        Instant now = clock.instant();
        long live = qrs.countLiveIssuedBy(issuer, now);
        if (live < props.maxLivePerIssuer()) {
            return;
        }
        inc(limitCounter(CHECK_LIVE, caller, enforce ? REFUSED : WOULD_REFUSE));
        breaches.breached(mode, CHECK_LIVE, caller + ":" + issuer,
                () -> "caller=" + caller + " issuer=" + issuer + " live=" + live
                        + " max=" + props.maxLivePerIssuer());
        if (enforce) {
            Instant first = qrs.firstLiveExpiryIssuedBy(issuer, now);
            long seconds = first == null ? 1 : Math.max(1, Duration.between(now, first).toSeconds() + 1);
            throw new TooManyRequestsException(TooManyRequestsException.QR_LIMIT_REACHED,
                    TooManyRequestsException.QR_LIMIT_MESSAGE, seconds);
        }
    }

    /**
     * Whether a consume of an unknown token by the authenticated caller may
     * write its QR_NOT_FOUND evidence row: true while the caller has written
     * fewer than {@code miss-evidence-per-hour} this hour, and whenever the
     * budget cannot be checked. Never throws, and never changes the answer the
     * caller gets.
     */
    public boolean recordMissEvidence() {
        if (off) {
            return true;
        }
        try {
            if (props.missEvidencePerHour() <= 0) {
                inc(missCounter(MISS_RECORDED));
                return true;
            }
            String id = consumerIdentity();
            if (id == null) {
                inc(missCounter(MISS_UNCHECKED));
                return true;
            }
            List<FixedWindowCounter.Window> counted = counter == null ? null
                    : counter.count(List.of(MISS_KEY_PREFIX + FixedWindowCounter.ref(id)),
                    List.of(Duration.ofHours(1)));
            if (counted == null || counted.isEmpty()) {
                inc(missCounter(MISS_UNCHECKED));
                return true;
            }
            boolean record = counted.get(0).count() <= props.missEvidencePerHour();
            inc(missCounter(record ? MISS_RECORDED : MISS_NOT_RECORDED));
            return record;
        } catch (RuntimeException e) {
            inc(missCounter(MISS_UNCHECKED));
            return true;
        }
    }

    /** The consumer, for the miss budget: the token's account, else its proven phone, else its subject. */
    private static String consumerIdentity() {
        UUID userId = CallerDetails.currentUserId();
        if (userId != null) {
            return "user:" + userId;
        }
        String phone = CallerDetails.currentProvenPhone();
        if (phone != null) {
            return "phone:" + phone.strip();
        }
        String subject = CallerDetails.currentEmail();
        return subject == null || subject.isBlank() ? null : "sub:" + subject.strip();
    }

    private static String callerKind() {
        return CallerDetails.isPlainCustomer() ? CALLER_CUSTOMER : CALLER_TILL;
    }

    private LimitMode modeOf(String caller) {
        return CALLER_CUSTOMER.equals(caller) ? props.customerMode() : props.tillMode();
    }

    private Counter limitCounter(String check, String caller, String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(check + "|" + caller + "|" + outcome,
                k -> Counter.builder(LIMIT_METRIC)
                        .description("QR issues over the TTL or live-QR cap: counted in watch mode, "
                                + "lowered or refused in enforce mode")
                        .tag("check", check)
                        .tag("caller", caller)
                        .tag("outcome", outcome)
                        .register(meters));
    }

    private Counter missCounter(String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent("miss|" + outcome,
                k -> Counter.builder(MISS_METRIC)
                        .description("QR consumes of an unknown token: evidence recorded, not recorded "
                                + "(over the caller's hourly budget), or recorded unchecked")
                        .tag("outcome", outcome)
                        .register(meters));
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }
}

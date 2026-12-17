package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LookupLimitProperties;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.SupportAgent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A per-CALLER budget on the reads that look a customer up by phone number
 * (2026-12-17, "Lookups, QR codes and guess locks are bounded per caller" in
 * CLAUDE.md). The gateway limits each token to 50 requests a second, which
 * still lets one till key or staff token test about 4.3 million phone numbers a
 * day against the balance lookup, the by-phone voucher list, the reports by
 * phone and the support search.
 *
 * <p>The caller is read from the verified token only, never a request:
 * <ul>
 *   <li>{@link Caller#POS_KEY}: a POS API key ({@link CallerDetails#isPosApiKey()}),
 *       keyed by the KEY id (a merchant-wide key is one budget for its chain);</li>
 *   <li>{@link Caller#SUPPORT}: a support agent on the support search, keyed by
 *       the agent ({@link SupportAgent#uuid()});</li>
 *   <li>{@link Caller#STAFF}: every other non-customer token, keyed by its
 *       {@code userUuid} (else its subject);</li>
 *   <li>a plain customer is not counted: every endpoint here lets a customer
 *       read only their own phone.</li>
 * </ul>
 *
 * <p>Two FIXED windows per caller (an hour and a day, each from the first
 * lookup in it), counted by {@link FixedWindowCounter} in one Lua script that
 * sets every key's TTL in the same call. Over either: {@link LimitMode#WATCH}
 * counts {@code would_refuse} and lets the lookup through; {@link LimitMode#ENFORCE}
 * counts {@code refused} and answers {@code 429 LOOKUP_LIMIT_EXCEEDED} (support:
 * {@code lookup_limit_exceeded}) with {@code Retry-After}, before the lookup
 * runs. Redis unavailable: the lookup goes on (fail open) and
 * {@code loyalty.lookup.budget_unavailable{caller}} counts it. Keys:
 * {@code loyalty:lookup:budget:<caller>:<sha256(id)>:h|d}, never an id in clear.
 */
@Component
public class LookupBudget {

    private static final Logger log = LoggerFactory.getLogger(LookupBudget.class);

    /** Who is looking, for the mode, the budget and the metric's {@code caller} tag. */
    public enum Caller {
        POS_KEY("pos_key"), STAFF("staff"), SUPPORT("support");

        private final String tag;

        Caller(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    /** Which read, for the metric's {@code lookup} tag. A fixed set, so every series exists at 0. */
    public enum Lookup {
        /** {@code POST /loyalty/shops/{shopId}/balance-lookup}, the phone form (POS guide). */
        BALANCE_LOOKUP("balance_lookup", Set.of(Caller.POS_KEY, Caller.STAFF)),
        /** {@code GET /loyalty/vouchers/users/by-phone/{phoneNumber}/active} (POS guide). */
        VOUCHERS_BY_PHONE("vouchers_by_phone", Set.of(Caller.POS_KEY, Caller.STAFF)),
        /** {@code GET /loyalty/reports/user/phone/{phone}} (Foundry portal). */
        USER_BY_PHONE("report_user_by_phone", Set.of(Caller.STAFF)),
        /** {@code GET /loyalty/reports/points/user/phone/{phone}} (Foundry portal). */
        POINTS_BY_PHONE("report_points_by_phone", Set.of(Caller.STAFF)),
        /** {@code POST /loyalty/support/customers/lookup} (the bank's support portal). */
        SUPPORT_CUSTOMER("support_customer_lookup", Set.of(Caller.SUPPORT));

        private final String tag;
        private final Set<Caller> callers;

        Lookup(String tag, Set<Caller> callers) {
            this.tag = tag;
            this.callers = callers;
        }

        public String tag() {
            return tag;
        }

        /** The callers that can reach this read, for the series registered at 0. */
        Set<Caller> callers() {
            return callers;
        }
    }

    static final String METRIC = "loyalty.lookup.limit";
    static final String UNAVAILABLE_METRIC = "loyalty.lookup.budget_unavailable";
    static final String KEY_PREFIX = "loyalty:lookup:budget:";
    static final String WOULD_REFUSE = "would_refuse";
    static final String REFUSED = "refused";
    private static final long LOG_INTERVAL_NANOS = 60_000_000_000L;

    private final LookupLimitProperties props;
    private final FixedWindowCounter counter;
    private final MeterRegistry meters;
    private final boolean off;
    private final LimitBreaches breaches;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final AtomicLong lastUnavailableWarn = new AtomicLong(System.nanoTime() - LOG_INTERVAL_NANOS);

    @Autowired
    public LookupBudget(LookupLimitProperties props, FixedWindowCounter counter,
                        ObjectProvider<MeterRegistry> meters) {
        this(props, counter, meters.getIfAvailable(), false);
    }

    LookupBudget(LookupLimitProperties props, FixedWindowCounter counter, MeterRegistry meters, boolean off) {
        this.props = props;
        this.counter = counter;
        this.meters = meters;
        this.off = off;
        this.breaches = new LimitBreaches(log, "Lookup budget", null, Clock.systemUTC());
        if (meters != null) {
            // Registered at 0 at startup: increase() cannot see a series' first sample.
            for (Lookup lookup : Lookup.values()) {
                for (Caller caller : lookup.callers()) {
                    limitCounter(caller, lookup, WOULD_REFUSE);
                    limitCounter(caller, lookup, REFUSED);
                }
            }
            for (Caller caller : Caller.values()) {
                unavailableCounter(caller);
            }
        }
    }

    /**
     * A budget that counts nothing and refuses nothing: what a controller built
     * by hand in a unit test uses. Never wired in the application.
     */
    public static LookupBudget off() {
        return new LookupBudget(LookupLimitProperties.defaults(), null, null, true);
    }

    /**
     * Spends one lookup of the authenticated caller. A plain customer is not
     * counted. Call it after the endpoint's own access checks and before the
     * phone is looked up.
     *
     * @throws TooManyRequestsException when the caller's kind is enforced and
     *         over a budget
     */
    public void spend(Lookup lookup) {
        if (off || CallerDetails.isPlainCustomer()) {
            return;
        }
        if (CallerDetails.isPosApiKey()) {
            spend(Caller.POS_KEY, lookup, String.valueOf(CallerDetails.currentUserId()));
            return;
        }
        UUID userId = CallerDetails.currentUserId();
        String subject = CallerDetails.currentEmail();
        String id = userId != null ? userId.toString() : subject == null ? null : "sub:" + subject.strip();
        spend(Caller.STAFF, lookup, id);
    }

    /** {@link #spend(Lookup)} for a support agent on the support search. */
    public void spendSupport(SupportAgent agent) {
        if (off) {
            return;
        }
        spend(Caller.SUPPORT, Lookup.SUPPORT_CUSTOMER, agent == null ? null : agent.uuid());
    }

    private void spend(Caller caller, Lookup lookup, String id) {
        LimitMode mode = modeOf(caller);
        if (!mode.checks() || id == null || id.isBlank()) {
            return;
        }
        int perHour = perHourOf(caller);
        int perDay = perDayOf(caller);
        List<String> keys = new ArrayList<>(2);
        List<Duration> windows = new ArrayList<>(2);
        List<Integer> limits = new ArrayList<>(2);
        String base = KEY_PREFIX + caller.tag() + ":" + FixedWindowCounter.ref(caller.tag() + ":" + id);
        if (perHour > 0) {
            keys.add(base + ":h");
            windows.add(Duration.ofHours(1));
            limits.add(perHour);
        }
        if (perDay > 0) {
            keys.add(base + ":d");
            windows.add(Duration.ofDays(1));
            limits.add(perDay);
        }
        if (keys.isEmpty()) {
            return;
        }
        List<FixedWindowCounter.Window> counted = counter == null ? null : counter.count(keys, windows);
        if (counted == null) {
            unavailable(caller);
            return;
        }
        long retryAfterMillis = 0;
        String over = null;
        for (int i = 0; i < counted.size(); i++) {
            FixedWindowCounter.Window w = counted.get(i);
            if (w.count() > limits.get(i)) {
                retryAfterMillis = Math.max(retryAfterMillis, w.ttlMillis());
                over = (over == null ? "" : over + ", ") + (keys.get(i).endsWith(":h") ? "hour" : "day")
                        + " " + w.count() + "/" + limits.get(i);
            }
        }
        if (over == null) {
            return;
        }
        boolean refuse = mode == LimitMode.ENFORCE;
        inc(limitCounter(caller, lookup, refuse ? REFUSED : WOULD_REFUSE));
        String detail = "caller=" + caller.tag() + " ref=" + FixedWindowCounter.ref(caller.tag() + ":" + id)
                + " " + over;
        breaches.breached(mode, lookup.tag(), caller.tag() + ":" + id, () -> detail);
        if (refuse) {
            long seconds = (retryAfterMillis + 999) / 1000;
            throw new TooManyRequestsException(
                    caller == Caller.SUPPORT ? TooManyRequestsException.SUPPORT_LOOKUP_LIMIT_EXCEEDED
                            : TooManyRequestsException.LOOKUP_LIMIT_EXCEEDED,
                    TooManyRequestsException.LOOKUP_LIMIT_MESSAGE, seconds);
        }
    }

    private LimitMode modeOf(Caller caller) {
        return switch (caller) {
            case POS_KEY -> props.posKeyMode();
            case STAFF -> props.staffMode();
            case SUPPORT -> props.supportMode();
        };
    }

    private int perHourOf(Caller caller) {
        return switch (caller) {
            case POS_KEY -> props.posKeyPerHour();
            case STAFF -> props.staffPerHour();
            case SUPPORT -> props.supportPerHour();
        };
    }

    private int perDayOf(Caller caller) {
        return switch (caller) {
            case POS_KEY -> props.posKeyPerDay();
            case STAFF -> props.staffPerDay();
            case SUPPORT -> props.supportPerDay();
        };
    }

    private void unavailable(Caller caller) {
        inc(unavailableCounter(caller));
        long now = System.nanoTime();
        long last = lastUnavailableWarn.get();
        if (now - last >= LOG_INTERVAL_NANOS && lastUnavailableWarn.compareAndSet(last, now)) {
            log.warn("Lookup budgets could not be checked (caller={}); allowing the lookup", caller.tag());
        }
    }

    private Counter limitCounter(Caller caller, Lookup lookup, String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(caller.tag() + "|" + lookup.tag() + "|" + outcome,
                k -> Counter.builder(METRIC)
                        .description("Customer lookups over a per-caller budget: counted in watch mode, "
                                + "refused in enforce mode")
                        .tag("caller", caller.tag())
                        .tag("lookup", lookup.tag())
                        .tag("outcome", outcome)
                        .register(meters));
    }

    private Counter unavailableCounter(Caller caller) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent("unavailable|" + caller.tag(),
                k -> Counter.builder(UNAVAILABLE_METRIC)
                        .description("Customer lookups allowed without a budget check because Redis could not answer")
                        .tag("caller", caller.tag())
                        .register(meters));
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }
}

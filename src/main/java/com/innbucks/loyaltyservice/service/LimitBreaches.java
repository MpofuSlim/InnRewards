package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import org.slf4j.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What a watch-mode-first limit does when a request crosses it (2026-12-16):
 * count it, warn about it at most once an hour per (check, subject), and say
 * whether to refuse. The one place the three {@link LimitMode}s mean something,
 * shared by {@link IssuanceGuard} and the transfer value limits in
 * {@link TransferService}, so the two can never treat a mode differently.
 *
 * <p>The warning is throttled in memory, per replica: one line per check and
 * subject per {@link #WARN_EVERY}, the subjects remembered in a bounded
 * least-recently-used map ({@link #MAX_SUBJECTS}), so a burst from one bot is
 * one line, not one per request, and a flood of distinct subjects cannot grow
 * the map. The metric counts every crossing; the log is only the pointer to
 * where to look. Callers write the detail: ids, values and limits only, never a
 * phone number and never a reference.
 */
final class LimitBreaches {

    static final Duration WARN_EVERY = Duration.ofHours(1);
    static final int MAX_SUBJECTS = 10_000;

    /** Increments a limit metric: (check, outcome). */
    @FunctionalInterface
    interface Meter {
        void count(String check, String outcome);
    }

    private final Logger log;
    private final String what;
    private final Meter meter;
    private final Clock clock;
    private final Map<String, Instant> lastWarned = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Instant> eldest) {
            return size() > MAX_SUBJECTS;
        }
    };

    /**
     * @param log   the owner's logger, so the line names the service that checked
     * @param what  how the line starts, e.g. "Issuance limit"
     * @param meter the metric to count on; null counts nothing (a service built by hand)
     */
    LimitBreaches(Logger log, String what, Meter meter, Clock clock) {
        this.log = log;
        this.what = what;
        this.meter = meter == null ? (check, outcome) -> { } : meter;
        this.clock = clock;
    }

    /**
     * A request crossed a limit. Counts it ({@code refused} under ENFORCE,
     * {@code would_refuse} under WATCH), warns at most once an hour for this
     * check and subject, and answers whether the caller must refuse now.
     *
     * @return true only under {@link LimitMode#ENFORCE}; OFF is never counted
     */
    boolean breached(LimitMode mode, String check, String subject, Supplier<String> detail) {
        if (mode == null || !mode.checks()) {
            return false;
        }
        boolean refuse = mode == LimitMode.ENFORCE;
        meter.count(check, refuse ? LoyaltyMetrics.LIMIT_REFUSED : LoyaltyMetrics.LIMIT_WOULD_REFUSE);
        if (firstWarningThisHour(check + ' ' + subject)) {
            log.warn("{} {} {}: {}", what, check, refuse ? "REFUSED" : "would refuse (watch mode, allowed)",
                    detail.get());
        }
        return refuse;
    }

    /** True the first time a key is seen, and again once {@link #WARN_EVERY} has passed since its last warning. */
    synchronized boolean firstWarningThisHour(String key) {
        Instant now = clock.instant();
        Instant last = lastWarned.get(key);
        if (last != null && now.isBefore(last.plus(WARN_EVERY))) {
            return false;
        }
        lastWarned.put(key, now);
        return true;
    }

    /** How many subjects are remembered; for tests. */
    synchronized int remembered() {
        return lastWarned.size();
    }
}

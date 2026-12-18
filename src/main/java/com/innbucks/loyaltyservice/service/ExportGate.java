package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * How many CSV exports run at once (2026-12-17, "Outage risks are bounded" in
 * CLAUDE.md). An export reads a whole period a page at a time; fifteen at once
 * held the whole connection pool (15 on the cell) for as long as the slowest
 * download took.
 *
 * <p>At most {@code export-max-concurrent} exports per replica and
 * {@code export-max-per-caller} per account. Over either: {@code 429
 * EXPORT_BUSY} with {@code Retry-After}, before anything is read. Never waits:
 * a queued export would hold a request thread. The exports are the Foundry
 * portal's (merchant and shop admins, SUPER_ADMIN, read-only platform access):
 * no till, partner or support-portal token reaches one, so the gate is always
 * enforced.
 *
 * <p>Counted on {@code loyalty.export{export, outcome}}, every series registered
 * at 0: {@code completed}, {@code truncated} (stopped at the row cap),
 * {@code failed} (an error after the first row: the file the client got is
 * cut short), {@code busy}.
 */
@Component
public class ExportGate {

    private static final Logger log = LoggerFactory.getLogger(ExportGate.class);

    public static final String METRIC = "loyalty.export";
    public static final String EXPORT_TRANSACTIONS = "transactions";
    public static final String EXPORT_VOUCHERS = "vouchers";
    static final String COMPLETED = "completed";
    static final String TRUNCATED = "truncated";
    static final String FAILED = "failed";
    static final String BUSY = "busy";

    public static final String EXPORT_BUSY = "EXPORT_BUSY";
    public static final String EXPORT_BUSY_MESSAGE =
            "An export is already running. Please wait for it to finish, then try again.";

    private final CapacityProperties props;
    private final Semaphore cell;
    private final Map<String, Integer> perCaller = new ConcurrentHashMap<>();
    private final MeterRegistry meters;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    @Autowired
    public ExportGate(CapacityProperties props, ObjectProvider<MeterRegistry> meters) {
        this(props, meters.getIfAvailable());
    }

    ExportGate(CapacityProperties props, MeterRegistry meters) {
        this.props = props;
        this.cell = new Semaphore(props.exportMaxConcurrent());
        this.meters = meters;
        if (meters != null) {
            for (String export : List.of(EXPORT_TRANSACTIONS, EXPORT_VOUCHERS)) {
                for (String outcome : List.of(COMPLETED, TRUNCATED, FAILED, BUSY)) {
                    counter(export, outcome);
                }
            }
        }
    }

    /** A gate that lets every export through and counts nothing: for a controller built by hand. */
    public static ExportGate unlimited() {
        return new ExportGate(new CapacityProperties(Integer.MAX_VALUE, Integer.MAX_VALUE, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null), (MeterRegistry) null);
    }

    /**
     * Takes a place for one export by the current caller, or refuses.
     *
     * @throws TooManyRequestsException {@code 429 EXPORT_BUSY}
     */
    public Permit acquire(String export) {
        String caller = callerKey();
        if (!cell.tryAcquire()) {
            refuse(export, "cell", caller);
        }
        boolean[] taken = {false};
        perCaller.compute(caller, (k, running) -> {
            int now = running == null ? 0 : running;
            if (now >= props.exportMaxPerCaller()) {
                return running;
            }
            taken[0] = true;
            return now + 1;
        });
        if (!taken[0]) {
            cell.release();
            refuse(export, "caller", caller);
        }
        return new Permit(export, caller);
    }

    private void refuse(String export, String which, String caller) {
        inc(counter(export, BUSY));
        log.info("Export {} refused: {} limit reached (caller {})", export, which, caller);
        throw new TooManyRequestsException(EXPORT_BUSY, EXPORT_BUSY_MESSAGE, props.exportRetryAfterSeconds());
    }

    /** Exports running now on this replica; for tests. */
    int running() {
        return props.exportMaxConcurrent() - cell.availablePermits();
    }

    /** The account an export is counted against: the token's user, else its subject. */
    static String callerKey() {
        UUID userId = CallerDetails.currentUserId();
        if (userId != null) {
            return "user:" + userId;
        }
        String subject = CallerDetails.currentEmail();
        return subject == null || subject.isBlank() ? "anonymous" : "sub:" + subject.strip();
    }

    private Counter counter(String export, String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(export + "|" + outcome, k -> Counter.builder(METRIC)
                .description("CSV exports: completed, stopped at the row cap, cut short by an error, "
                        + "or refused because too many were running")
                .tag("export", export)
                .tag("outcome", outcome)
                .register(meters));
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }

    /** One running export. Close it in a finally (try-with-resources); closing twice is harmless. */
    public final class Permit implements AutoCloseable {
        private final String export;
        private final String caller;
        private boolean closed;
        // Null until the export says how it ended: a refusal before the first
        // row (a bad range, a scope the caller does not own) counts nothing.
        private String outcome;

        private Permit(String export, String caller) {
            this.export = export;
            this.caller = caller;
        }

        /** The export wrote every row it was asked for (stopping at the row cap when truncated). */
        public void completed(boolean truncated) {
            outcome = truncated ? TRUNCATED : COMPLETED;
        }

        /** The export failed after its first row: the client's file is cut short. */
        public void failed() {
            outcome = FAILED;
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            perCaller.computeIfPresent(caller, (k, running) -> running <= 1 ? null : running - 1);
            cell.release();
            if (outcome != null) {
                inc(counter(export, outcome));
            }
        }
    }
}

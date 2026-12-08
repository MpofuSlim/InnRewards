package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherListRow;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.VoucherListRowRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Sends the messages of voucher lists (V73, FC-64): a paced, retrying,
 * database-backed queue with an outcome on every line, instead of the
 * drop-and-count {@code notificationExecutor}, which loses a message when it is
 * busy and records nothing.
 *
 * <p>Each tick, under ShedLock, takes at most {@code batch-size} due lines,
 * oldest first, and for each:
 * <ol>
 *   <li><b>claim</b> it in a short transaction: count the attempt and move its
 *       next attempt to now + {@code lease}, so a pod that dies mid-send leaves
 *       the line to be tried again when the lease ends (at least once: the
 *       holder may then get the same message twice, never none);</li>
 *   <li>read the voucher in that transaction and refuse to send a code its
 *       line's person no longer holds: a voucher transferred, revoked, used up
 *       or expired since the list was issued FAILS its line
 *       ({@code VOUCHER_MOVED} / {@code VOUCHER_NOT_LIVE}) instead;</li>
 *   <li><b>send</b> with NO transaction open, WhatsApp first then SMS
 *       ({@link NotificationGateway#sendNow});</li>
 *   <li><b>record</b> the outcome in a short transaction: SENT with the
 *       channel; or, after a failure, QUEUED again with a growing wait, until
 *       {@code max-attempts}, then FAILED ({@code DELIVERY_FAILED}, which
 *       {@code POST .../resend} can queue again).</li>
 * </ol>
 * Every state change is one conditional UPDATE on the line's current status
 * ({@link VoucherListRowRepository}), so a resend or a second runner can never
 * overwrite this one. A tick stops starting new sends after {@code run-budget}.
 */
@Component
@Slf4j
public class VoucherListDeliveryJob {

    private final VoucherListRowRepository rows;
    private final VoucherRepository vouchers;
    private final NotificationGateway notifications;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final int batchSize;
    private final int maxAttempts;
    private final Duration firstRetry;
    private final Duration maxRetry;
    private final Duration lease;
    private final Duration runBudget;
    /** Lines whose handling threw (moved on, never blocking the rest). */
    private final io.micrometer.core.instrument.Counter lineErrors;
    /** Messages sent whose SENT could not be recorded (sent again after the lease). */
    private final io.micrometer.core.instrument.Counter recordErrors;

    public VoucherListDeliveryJob(VoucherListRowRepository rows,
                                  VoucherRepository vouchers,
                                  NotificationGateway notifications,
                                  PlatformTransactionManager transactionManager,
                                  io.micrometer.core.instrument.MeterRegistry meters,
                                  @Value("${loyalty.voucher.list-delivery.enabled:true}") boolean enabled,
                                  @Value("${loyalty.voucher.list-delivery.batch-size:20}") int batchSize,
                                  @Value("${loyalty.voucher.list-delivery.max-attempts:5}") int maxAttempts,
                                  @Value("${loyalty.voucher.list-delivery.first-retry:PT1M}") Duration firstRetry,
                                  @Value("${loyalty.voucher.list-delivery.max-retry:PT30M}") Duration maxRetry,
                                  @Value("${loyalty.voucher.list-delivery.lease:PT5M}") Duration lease,
                                  @Value("${loyalty.voucher.list-delivery.run-budget:PT2M}") Duration runBudget) {
        this.rows = rows;
        this.vouchers = vouchers;
        this.notifications = notifications;
        this.tx = new TransactionTemplate(transactionManager);
        this.enabled = enabled;
        this.batchSize = batchSize > 0 ? batchSize : 20;
        this.maxAttempts = maxAttempts > 0 ? maxAttempts : 5;
        this.firstRetry = positiveOr(firstRetry, Duration.ofMinutes(1));
        this.maxRetry = positiveOr(maxRetry, Duration.ofMinutes(30));
        this.lease = positiveOr(lease, Duration.ofMinutes(5));
        this.runBudget = positiveOr(runBudget, Duration.ofMinutes(2));
        // Registered at 0 so an increase() alert sees the first one.
        this.lineErrors = io.micrometer.core.instrument.Counter.builder("loyalty.voucher_list.delivery.errors")
                .tag("kind", "line").register(meters);
        this.recordErrors = io.micrometer.core.instrument.Counter.builder("loyalty.voucher_list.delivery.errors")
                .tag("kind", "record_sent").register(meters);
    }

    private static Duration positiveOr(Duration d, Duration fallback) {
        return d == null || d.isNegative() || d.isZero() ? fallback : d;
    }

    @Scheduled(fixedDelayString = "${loyalty.voucher.list-delivery.fixed-delay:PT15S}",
            initialDelayString = "${loyalty.voucher.list-delivery.initial-delay:PT30S}")
    @SchedulerLock(name = "voucherListDelivery", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    public void tick() {
        if (!enabled) {
            return;
        }
        try {
            sendDue();
        } catch (RuntimeException e) {
            log.warn("Voucher list delivery tick failed; the lines stay queued: {}", e.getMessage(), e);
        }
    }

    /** One pass over the due lines. Returns how many lines were attempted. */
    public int sendDue() {
        Instant started = Instant.now();
        List<UUID> due = tx.execute(s -> rows.findDueIds(started, PageRequest.of(0, batchSize)));
        int attempted = 0;
        for (UUID id : due == null ? List.<UUID>of() : due) {
            if (Duration.between(started, Instant.now()).compareTo(runBudget) > 0) {
                break;
            }
            // One line that cannot be handled must never stop the others: it
            // would stay the oldest due line and block every list behind it.
            try {
                if (deliver(id)) {
                    attempted++;
                }
            } catch (RuntimeException e) {
                lineErrors.increment();
                log.warn("Voucher list row={} could not be handled; moving it on: {}", id, e.getMessage(), e);
                moveOn(id, reason(e));
            }
        }
        if (attempted > 0) {
            log.info("Voucher list delivery attempted {} line(s)", attempted);
        }
        return attempted;
    }

    /** What a claimed line needs to be sent, read before the send. */
    private record Claimed(UUID rowId, int attempt, String phone, String message, String ref) {
    }

    /** Claims, sends and records one line. False when it was not due any more. */
    boolean deliver(UUID rowId) {
        Claimed claimed = tx.execute(s -> claim(rowId, Instant.now()));
        if (claimed == null) {
            return false;
        }
        NotificationGateway.SentVia via;
        try {
            via = notifications.sendNow(claimed.phone(), claimed.message(), claimed.ref());
        } catch (RuntimeException e) {
            recordFailure(claimed, reason(e));
            return true;
        }
        // The message is OUT. Failing to record that is not a failed send: it
        // must never reach recordFailure, which would send the code again on
        // every attempt left. The line keeps its lease; once the lease ends it
        // is tried again (at least once, as for a pod that dies here).
        try {
            Instant now = Instant.now();
            tx.executeWithoutResult(s -> rows.markSent(claimed.rowId(), VoucherListRow.Channel.valueOf(via.name()), now));
            log.info("Voucher list row={} sent via {} -> {}", claimed.rowId(), via, MsisdnMasking.mask(claimed.phone()));
        } catch (RuntimeException e) {
            recordErrors.increment();
            log.error("Voucher list row={} was SENT via {} but could not be recorded; it is retried when its "
                    + "lease ends: {}", claimed.rowId(), via, e.getMessage(), e);
        }
        return true;
    }

    private Claimed claim(UUID rowId, Instant now) {
        if (rows.claim(rowId, now, now.plus(lease)) == 0) {
            return null;
        }
        VoucherListRow row = rows.findById(rowId).orElse(null);
        if (row == null) {
            return null;
        }
        Voucher v = vouchers.findById(row.getVoucherId()).orElse(null);
        // Past its expiry is not live even while it still reads ISSUED: the
        // expiry sweep has simply not reached it yet.
        boolean expired = v != null && v.getExpiresAt() != null && !now.isBefore(v.getExpiresAt());
        if (v == null || expired || !Voucher.LIVE_STATUSES.contains(v.getStatus())) {
            String state = v == null ? "gone" : expired ? Voucher.Status.EXPIRED.name() : v.getStatus().name();
            rows.markFailed(rowId, VoucherListRow.VOUCHER_NOT_LIVE,
                    "The voucher is no longer usable (" + state + "), so its message was not sent.", now);
            return null;
        }
        if (!row.getPhone().equals(v.getAssigneePhone())) {
            rows.markFailed(rowId, VoucherListRow.VOUCHER_MOVED,
                    "The voucher was transferred to someone else, so its message was not sent to this number.",
                    now);
            return null;
        }
        vouchers.stampDeliveredIfUnset(v.getId(), now);
        return new Claimed(rowId, row.getAttempts(), row.getPhone(), notifications.issueMessage(v),
                "VOUCHER-LIST-" + v.getId());
    }

    /**
     * A line whose handling threw: counted as an attempt and moved on in its
     * own transaction, to the backoff's next try, or FAILED once over
     * max-attempts. Never throws: a database fault here leaves the line as it
     * was, and the next due lines are still tried.
     */
    private void moveOn(UUID rowId, String reason) {
        try {
            tx.executeWithoutResult(s -> {
                Integer attempts = rows.findAttempts(rowId);
                if (attempts == null) {
                    return;
                }
                int attempt = attempts + 1;
                Instant now = Instant.now();
                if (attempt >= maxAttempts) {
                    rows.failAfterError(rowId, VoucherListRow.DELIVERY_FAILED,
                            "Not delivered after " + attempt + " attempts. Last error: " + reason, now);
                } else {
                    rows.deferAfterError(rowId, reason, now.plus(backoff(attempt)), now);
                }
            });
        } catch (RuntimeException e) {
            log.error("Voucher list row={} could not be moved on: {}", rowId, e.getMessage(), e);
        }
    }

    private void recordFailure(Claimed claimed, String reason) {
        Instant now = Instant.now();
        if (claimed.attempt() >= maxAttempts) {
            tx.executeWithoutResult(s -> rows.markFailed(claimed.rowId(), VoucherListRow.DELIVERY_FAILED,
                    "Not delivered after " + claimed.attempt() + " attempts. Last error: " + reason, now));
            log.warn("Voucher list row={} FAILED after {} attempts -> {}", claimed.rowId(), claimed.attempt(),
                    MsisdnMasking.mask(claimed.phone()));
        } else {
            Instant next = now.plus(backoff(claimed.attempt()));
            tx.executeWithoutResult(s -> rows.retryLater(claimed.rowId(), reason, next, now));
            log.info("Voucher list row={} attempt {} failed; next try at {}", claimed.rowId(), claimed.attempt(), next);
        }
    }

    /** The wait after the n-th failed attempt: first-retry, doubling, capped at max-retry. */
    Duration backoff(int attempt) {
        Duration wait = firstRetry;
        for (int i = 1; i < attempt && wait.compareTo(maxRetry) < 0; i++) {
            wait = wait.multipliedBy(2);
        }
        return wait.compareTo(maxRetry) > 0 ? maxRetry : wait;
    }

    /**
     * The failure in words, kept short and free of phone numbers: the clients'
     * reasons carry an HTTP status or "unreachable", never the message, but a
     * host error could echo anything, so long digit runs are masked.
     */
    static String reason(RuntimeException e) {
        String raw = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        String masked = raw.replaceAll("\\d{7,}", "****").replaceAll("\\s+", " ").strip();
        return masked.length() <= 200 ? masked : masked.substring(0, 200);
    }
}

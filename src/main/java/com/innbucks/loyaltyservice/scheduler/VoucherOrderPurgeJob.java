package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Deletes voucher purchase orders nobody paid (2026-12-17, "Outage risks are
 * bounded" in CLAUDE.md). An order (V47) was never deleted: expiry is lazy, so
 * every abandoned checkout stayed a row for ever.
 *
 * <h2>What goes</h2>
 * An order whose deadline ({@code expires_at}, which extend-expiry only moves
 * later) and any electronic payment window ended more than
 * {@code loyalty.capacity.voucher-order-retention-days} (30, at least 7) ago,
 * and that never moved money or made a voucher.
 *
 * <h2>What never goes</h2>
 * A PAID order; one with a {@code paid_at}, {@code payment_ref} or
 * {@code voucher_id}; a partner order ({@code partner_id}, V62: its funding
 * has its own lifecycle and reconciler); a code paid at the redeem
 * ({@code pay_at_redeem} / {@code reserved_code}, V69: a customer holds that
 * code); one a redeem payment names. See
 * {@link VoucherPurchaseOrderRepository#purgeUnpaidBefore}.
 *
 * <p><b>Why the retention, not the deadline:</b> a LATE electronic
 * confirmation on an expired order is still honoured (V47: the customer's money
 * has moved); payment-service resolves an unconfirmed payment within minutes
 * to hours, so a month leaves a wide margin. A confirmation after the purge
 * answers 404 and parks on payment-service's operator queue.
 *
 * <h2>Shape</h2>
 * Like {@link TokenRetentionPurgeJob}: one ShedLock-guarded run per night,
 * batches of {@code voucher-order-purge-batch-size}, each its own short
 * transaction, at most {@code voucher-order-purge-max-batches} per run; the
 * rest drains on later runs. Idempotent: two replicas racing delete disjoint or
 * already-deleted rows. Counted on {@code loyalty.retention.purged{table=voucher_purchase_orders}}.
 */
@Component
public class VoucherOrderPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(VoucherOrderPurgeJob.class);

    /** What a run did. {@code complete} = drained, not stopped by the cap or an error. */
    record Outcome(long rows, int batches, boolean complete) {
    }

    private final VoucherPurchaseOrderRepository orders;
    private final LoyaltyMetrics metrics;
    private final TransactionOperations tx;
    private final boolean enabled;
    private final int retentionDays;
    private final int batchSize;
    private final int maxBatches;

    @Autowired
    public VoucherOrderPurgeJob(VoucherPurchaseOrderRepository orders, LoyaltyMetrics metrics,
                                PlatformTransactionManager transactionManager, CapacityProperties capacity) {
        this(orders, metrics, new TransactionTemplate(transactionManager), capacity.voucherOrderPurgeEnabled(),
                capacity.voucherOrderRetentionDays(), capacity.voucherOrderPurgeBatchSize(),
                capacity.voucherOrderPurgeMaxBatches());
    }

    /** Test seam: a transaction runner the test controls. */
    VoucherOrderPurgeJob(VoucherPurchaseOrderRepository orders, LoyaltyMetrics metrics, TransactionOperations tx,
                         boolean enabled, int retentionDays, int batchSize, int maxBatches) {
        this.orders = orders;
        this.metrics = metrics;
        this.tx = tx;
        this.enabled = enabled;
        this.retentionDays = Math.max(7, retentionDays);
        this.batchSize = Math.max(1, batchSize);
        this.maxBatches = Math.max(1, maxBatches);
    }

    @Scheduled(cron = "${loyalty.scheduler.voucher-order-purge-cron:0 55 3 * * *}")
    @SchedulerLock(name = "voucherOrderPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void purge() {
        if (!enabled) {
            return;
        }
        run(Instant.now());
    }

    /** One run, as of {@code now}. */
    Outcome run(Instant now) {
        Instant cutoff = now.minus(retentionDays, ChronoUnit.DAYS);
        long total = 0;
        int batches = 0;
        try {
            while (batches < maxBatches) {
                Integer deleted = tx.execute(status -> orders.purgeUnpaidBefore(cutoff, batchSize));
                int rows = deleted == null ? 0 : deleted;
                batches++;
                total += rows;
                metrics.incRetentionPurged(LoyaltyMetrics.TABLE_VOUCHER_PURCHASE_ORDERS, rows);
                if (rows < batchSize) {
                    log.info("Voucher order purge: deleted {} unpaid orders (deadline before {}, {} batches)",
                            total, cutoff, batches);
                    return new Outcome(total, batches, true);
                }
            }
            log.warn("Voucher order purge hit its {}-batch cap ({} rows); the rest drains on the next run",
                    maxBatches, total);
        } catch (RuntimeException e) {
            log.error("Voucher order purge failed after {} batches ({} rows deleted)", batches, total, e);
        }
        return new Outcome(total, batches, false);
    }
}

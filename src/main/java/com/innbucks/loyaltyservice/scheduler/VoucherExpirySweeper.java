package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

/**
 * Moves every live voucher past its {@code expiresAt} to EXPIRED, hourly.
 *
 * <p><b>Paged</b> (2026-12-17, "Outage risks are bounded" in CLAUDE.md): a
 * page of {@code loyalty.capacity.sweep-page-size} vouchers at a time, each
 * page its own short transaction ({@link PagedSweep}), at most
 * {@code sweep-max-pages} per run. It used to load every due voucher and write
 * them in ONE transaction: a backlog held a connection and every row lock (a
 * till's redeem of one of them waited behind it) for the whole run, and one
 * voucher changed under it (its {@code @Version}) rolled the whole run back.
 * The status is set through the entity, as before, so the version still guards
 * a concurrent write.
 */
@Component
public class VoucherExpirySweeper {

    private static final Logger log = LoggerFactory.getLogger(VoucherExpirySweeper.class);

    private final VoucherRepository vouchers;
    private final TransactionOperations tx;
    private final LoyaltyMetrics metrics;
    private final int pageSize;
    private final int maxPages;

    @Autowired
    public VoucherExpirySweeper(VoucherRepository vouchers, PlatformTransactionManager transactionManager,
                                LoyaltyMetrics metrics, CapacityProperties capacity) {
        this(vouchers, new TransactionTemplate(transactionManager), metrics,
                capacity.sweepPageSize(), capacity.sweepMaxPages());
    }

    /** Test seam: a transaction runner the test controls (null = run each page inline). */
    VoucherExpirySweeper(VoucherRepository vouchers, TransactionOperations tx, LoyaltyMetrics metrics,
                         int pageSize, int maxPages) {
        this.vouchers = vouchers;
        this.tx = tx;
        this.metrics = metrics;
        this.pageSize = pageSize;
        this.maxPages = maxPages;
    }

    @Scheduled(cron = "${loyalty.scheduler.expiry-cron:0 5 * * * *}")
    @SchedulerLock(name = "voucherExpirySweep", lockAtMostFor = "PT5M", lockAtLeastFor = "PT30S")
    public void sweep() {
        run(Instant.now());
    }

    PagedSweep.Outcome run(Instant now) {
        PagedSweep.Outcome outcome = PagedSweep.run(tx, pageSize, maxPages,
                after -> vouchers.findExpiredPage(now, after, PageRequest.of(0, pageSize)),
                Voucher::getId,
                page -> page.forEach(v -> v.setStatus(Voucher.Status.EXPIRED)),
                metrics, LoyaltyMetrics.SWEEP_VOUCHER_EXPIRY, log);
        if (outcome.rows() > 0) {
            log.info("VoucherExpirySweeper marked {} vouchers as EXPIRED ({} pages{})", outcome.rows(),
                    outcome.pages(), outcome.complete() ? "" : ", NOT finished: the rest goes next run");
        }
        return outcome;
    }
}

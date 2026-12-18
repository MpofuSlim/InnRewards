package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.innbucks.loyaltyservice.config.CapacityProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Keeps {@code loyalty_users.status} in line with the phone-level registration
 * fact, in both directions (V40).
 *
 * <p><b>Heal.</b> A PENDING projection whose phone IS registered has fallen
 * behind — minted under a new merchant just after the proof arrived, or already
 * sitting there when an older proof landed. The spend gate heals whichever row
 * the customer actually touches; this converges the rest, so a report or an
 * admin screen never shows a registered customer as pending.
 *
 * <p><b>Age out.</b> A PENDING projection older than
 * {@code loyalty.pending.ttl-days} whose phone is NOT registered flips to
 * INACTIVE, stamped {@code PENDING_EXPIRED} so a later proof can recover it.
 * The accumulated points / vouchers stay in the DB for forensic / reporting
 * purposes — they become unspendable, not erased.
 *
 * <p>The {@code NOT EXISTS} in the age-out query is load-bearing. Before V40
 * this swept on status and age alone, so a customer who had proven their number
 * but whose projection had not caught up could be aged into a state
 * {@code promoteByPhone} deliberately refuses to recover. A phone whose owner
 * has proven it now simply never expires.
 *
 * <p>The sweeper shares its cron with the voucher expiry sweeper because both
 * are housekeeping tasks; a separate cron property could be split off later
 * if their cadences ever diverge.
 */
@Component
public class PendingUserExpirySweeper {

    private static final Logger log = LoggerFactory.getLogger(PendingUserExpirySweeper.class);

    private final LoyaltyUserRepository users;
    private final LoyaltyMetrics metrics;
    private final int ttlDays;
    private final TransactionOperations tx;
    private final int pageSize;
    private final int maxPages;

    @Autowired
    public PendingUserExpirySweeper(LoyaltyUserRepository users,
                                    LoyaltyMetrics metrics,
                                    @Value("${loyalty.pending.ttl-days:90}") int ttlDays,
                                    PlatformTransactionManager transactionManager,
                                    CapacityProperties capacity) {
        this(users, metrics, ttlDays, new TransactionTemplate(transactionManager),
                capacity.sweepPageSize(), capacity.sweepMaxPages());
    }

    /** For a unit test: every page inline, with no transaction, at the default page size. */
    PendingUserExpirySweeper(LoyaltyUserRepository users, LoyaltyMetrics metrics, int ttlDays) {
        this(users, metrics, ttlDays, null, CapacityProperties.defaults().sweepPageSize(),
                CapacityProperties.defaults().sweepMaxPages());
    }

    PendingUserExpirySweeper(LoyaltyUserRepository users, LoyaltyMetrics metrics, int ttlDays,
                             TransactionOperations tx, int pageSize, int maxPages) {
        this.users = users;
        this.metrics = metrics;
        this.ttlDays = ttlDays;
        this.tx = tx;
        this.pageSize = pageSize;
        this.maxPages = maxPages;
    }

    /**
     * Both arms, each <b>paged</b> (2026-12-17, "Outage risks are bounded" in
     * CLAUDE.md): a page of rows at a time, each page its own short
     * transaction that re-reads the arm's predicate before writing
     * ({@link PagedSweep}). It used to load every row of both arms and write
     * them in ONE transaction.
     */
    @Scheduled(cron = "${loyalty.scheduler.expiry-cron:0 5 * * * *}")
    @SchedulerLock(name = "pendingUserExpirySweep", lockAtMostFor = "PT5M", lockAtLeastFor = "PT30S")
    public void sweep() {
        heal();
        ageOut();
    }

    private void heal() {
        PagedSweep.Outcome outcome = PagedSweep.run(tx, pageSize, maxPages,
                after -> users.findPendingButRegisteredPage(after, PageRequest.of(0, pageSize)),
                LoyaltyUser::getId,
                page -> {
                    for (LoyaltyUser u : page) {
                        u.setStatus(LoyaltyUser.Status.ACTIVE);
                        u.setStatusReason(null);
                    }
                    metrics.incPendingPromoted(page.size());
                },
                metrics, LoyaltyMetrics.SWEEP_PENDING_HEAL, log);
        if (outcome.rows() > 0) {
            log.info("PendingUserExpirySweeper healed {} PENDING -> ACTIVE (phone already registered)",
                    outcome.rows());
        }
    }

    private void ageOut() {
        Instant cutoff = Instant.now().minus(ttlDays, ChronoUnit.DAYS);
        PagedSweep.Outcome outcome = PagedSweep.run(tx, pageSize, maxPages,
                after -> users.findStaleUnregisteredPage(cutoff, after, PageRequest.of(0, pageSize)),
                LoyaltyUser::getId,
                page -> {
                    for (LoyaltyUser u : page) {
                        u.setStatus(LoyaltyUser.Status.INACTIVE);
                        u.setStatusReason(LoyaltyUser.StatusReason.PENDING_EXPIRED);
                    }
                },
                metrics, LoyaltyMetrics.SWEEP_PENDING_AGE_OUT, log);
        if (outcome.rows() > 0) {
            log.info("PendingUserExpirySweeper flipped {} PENDING -> INACTIVE (unregistered, older than {} days)",
                    outcome.rows(), ttlDays);
        }
    }
}

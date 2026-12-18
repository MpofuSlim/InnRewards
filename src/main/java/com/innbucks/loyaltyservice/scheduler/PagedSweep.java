package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import org.slf4j.Logger;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One sweep, a page at a time (2026-12-17, "Outage risks are bounded" in
 * CLAUDE.md): the voucher and pending-user expiry sweeps used to load every due
 * row and write them all in ONE transaction, which held a connection and every
 * row lock for as long as a backlog took, and lost the whole run to one
 * conflicting row.
 *
 * <p>Each page is its own short transaction: it reads at most {@code pageSize}
 * due rows after the last id seen (keyset by id, ascending), re-reading the
 * predicate inside the transaction that writes, and applies the change. A page
 * whose transaction fails is rolled back alone, counted and logged; the sweep
 * goes on after it, and its rows are due again on the next run. A run stops at
 * {@code maxPages}; the rest goes on the next run. With no transaction runner
 * (a sweeper built by hand in a unit test) each page runs inline.
 */
final class PagedSweep {

    /** The all-zero UUID: below every id Postgres orders. */
    static final UUID START = new UUID(0L, 0L);

    /** What one run did. {@code complete} = no due row left (not stopped by the cap or a failed read). */
    record Outcome(long rows, int pages, int failedPages, boolean complete) {
    }

    private PagedSweep() {
    }

    static <T> Outcome run(TransactionOperations tx, int pageSize, int maxPages,
                           Function<UUID, List<T>> loadAfter, Function<T, UUID> idOf, Consumer<List<T>> apply,
                           LoyaltyMetrics metrics, String sweep, Logger log) {
        UUID after = START;
        long rows = 0;
        int pages = 0;
        int failed = 0;
        while (pages < maxPages) {
            UUID cursor = after;
            UUID[] last = {null};
            int[] size = {0};
            try {
                Runnable page = () -> {
                    List<T> due = loadAfter.apply(cursor);
                    size[0] = due.size();
                    if (!due.isEmpty()) {
                        last[0] = idOf.apply(due.get(due.size() - 1));
                        apply.accept(due);
                    }
                };
                if (tx == null) {
                    page.run();
                } else {
                    tx.executeWithoutResult(status -> page.run());
                }
                pages++;
                rows += size[0];
                count(metrics, sweep, LoyaltyMetrics.SWEEP_PAGE_DONE);
            } catch (RuntimeException e) {
                pages++;
                failed++;
                count(metrics, sweep, LoyaltyMetrics.SWEEP_PAGE_FAILED);
                if (last[0] == null) {
                    // The page could not even be read: nothing to step past.
                    log.warn("{} sweep: reading a page failed; stopping this run", sweep, e);
                    return new Outcome(rows, pages, failed, false);
                }
                log.warn("{} sweep: a page of {} rows failed and was rolled back; they are due again next run",
                        sweep, size[0], e);
            }
            if (size[0] < pageSize) {
                return new Outcome(rows, pages, failed, true);
            }
            after = last[0];
        }
        count(metrics, sweep, LoyaltyMetrics.SWEEP_CAPPED);
        log.warn("{} sweep stopped at its {}-page cap ({} rows); the rest is swept on the next run",
                sweep, maxPages, rows);
        return new Outcome(rows, pages, failed, false);
    }

    private static void count(LoyaltyMetrics metrics, String sweep, String outcome) {
        if (metrics != null) {
            metrics.incSweep(sweep, outcome);
        }
    }
}

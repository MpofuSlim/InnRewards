package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The paged sweeps and the voucher-order purge (2026-12-17, "Outage risks are
 * bounded"): one short transaction per page, keyset by id, a failed page
 * skipped not fatal, a cap per run.
 */
class PagedSweepsTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:05:00Z");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LoyaltyMetrics metrics = new LoyaltyMetrics(registry);

    /** Each callback runs inline, counted; the n-th (1-based) throws after its work if asked. */
    private static final class Tx implements TransactionOperations {
        final AtomicInteger opened = new AtomicInteger();
        int failOn = -1;

        @Override
        public <T> T execute(TransactionCallback<T> action) {
            int n = opened.incrementAndGet();
            T result = action.doInTransaction(new SimpleTransactionStatus());
            if (n == failOn) {
                throw new IllegalStateException("commit failed");
            }
            return result;
        }
    }

    private double sweep(String sweep, String outcome) {
        var c = registry.find("loyalty.sweep.pages").tag("sweep", sweep).tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    private static List<Voucher> vouchers(int n) {
        List<Voucher> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Voucher v = new Voucher();
            v.setId(new UUID(0, i + 1L + (long) n * 1000));
            v.setStatus(Voucher.Status.ISSUED);
            out.add(v);
        }
        return out;
    }

    @Test
    void theSeries_areRegisteredAtZero() {
        for (String s : List.of("voucher_expiry", "pending_heal", "pending_age_out")) {
            for (String o : List.of("done", "failed", "capped")) {
                assertThat(sweep(s, o)).isZero();
            }
        }
    }

    @Test
    void theVoucherSweep_pagesByKeyset_eachPageItsOwnTransaction() {
        VoucherRepository repo = mock(VoucherRepository.class);
        List<Voucher> first = vouchers(2);
        List<Voucher> second = vouchers(1);
        when(repo.findExpiredPage(eq(NOW), eq(new UUID(0, 0)), eq(PageRequest.of(0, 2)))).thenReturn(first);
        when(repo.findExpiredPage(eq(NOW), eq(first.get(1).getId()), eq(PageRequest.of(0, 2)))).thenReturn(second);
        Tx tx = new Tx();

        PagedSweep.Outcome outcome = new VoucherExpirySweeper(repo, tx, metrics, 2, 10).run(NOW);

        assertThat(outcome).isEqualTo(new PagedSweep.Outcome(3, 2, 0, true));
        assertThat(tx.opened.get()).isEqualTo(2);
        assertThat(first).allMatch(v -> v.getStatus() == Voucher.Status.EXPIRED);
        assertThat(second).allMatch(v -> v.getStatus() == Voucher.Status.EXPIRED);
        assertThat(sweep("voucher_expiry", "done")).isEqualTo(2);
        verify(repo, times(0)).findExpired(any());
    }

    @Test
    void aFailedPage_isRolledBackAlone_andTheSweepGoesOnAfterIt() {
        VoucherRepository repo = mock(VoucherRepository.class);
        List<Voucher> first = vouchers(2);
        List<Voucher> second = vouchers(1);
        when(repo.findExpiredPage(eq(NOW), eq(new UUID(0, 0)), any())).thenReturn(first);
        when(repo.findExpiredPage(eq(NOW), eq(first.get(1).getId()), any())).thenReturn(second);
        Tx tx = new Tx();
        tx.failOn = 1;

        PagedSweep.Outcome outcome = new VoucherExpirySweeper(repo, tx, metrics, 2, 10).run(NOW);

        assertThat(outcome.failedPages()).isEqualTo(1);
        assertThat(outcome.complete()).isTrue();
        assertThat(sweep("voucher_expiry", "failed")).isEqualTo(1);
        verify(repo).findExpiredPage(eq(NOW), eq(first.get(1).getId()), any());
    }

    @Test
    void aRun_stopsAtItsPageCap() {
        VoucherRepository repo = mock(VoucherRepository.class);
        when(repo.findExpiredPage(any(), any(), any())).thenAnswer(i -> vouchers(2));

        PagedSweep.Outcome outcome = new VoucherExpirySweeper(repo, new Tx(), metrics, 2, 3).run(NOW);

        assertThat(outcome).isEqualTo(new PagedSweep.Outcome(6, 3, 0, false));
        assertThat(sweep("voucher_expiry", "capped")).isEqualTo(1);
    }

    @Test
    void aPageThatCannotBeRead_stopsTheRun() {
        VoucherRepository repo = mock(VoucherRepository.class);
        when(repo.findExpiredPage(any(), any(), any())).thenThrow(new IllegalStateException("db down"));

        PagedSweep.Outcome outcome = new VoucherExpirySweeper(repo, new Tx(), metrics, 2, 10).run(NOW);

        assertThat(outcome.complete()).isFalse();
        verify(repo, times(1)).findExpiredPage(any(), any(), any());
    }

    @Test
    void aNothingToDoSweep_isOnePage() {
        VoucherRepository repo = mock(VoucherRepository.class);
        when(repo.findExpiredPage(any(), any(), any())).thenReturn(List.of());
        assertThat(new VoucherExpirySweeper(repo, new Tx(), metrics, 500, 10).run(NOW))
                .isEqualTo(new PagedSweep.Outcome(0, 1, 0, true));
    }

    // ------------------------------------------------------------------ the voucher-order purge

    @Test
    void thePurge_deletesInBatches_pastTheRetention_andCountsThem() {
        VoucherPurchaseOrderRepository orders = mock(VoucherPurchaseOrderRepository.class);
        when(orders.purgeUnpaidBefore(any(), anyInt())).thenReturn(500, 500, 12);
        Tx tx = new Tx();

        VoucherOrderPurgeJob.Outcome outcome =
                new VoucherOrderPurgeJob(orders, metrics, tx, true, 30, 500, 200).run(NOW);

        assertThat(outcome).isEqualTo(new VoucherOrderPurgeJob.Outcome(1012, 3, true));
        assertThat(tx.opened.get()).isEqualTo(3);
        verify(orders, times(3)).purgeUnpaidBefore(NOW.minus(30, ChronoUnit.DAYS), 500);
        assertThat(registry.find("loyalty.retention.purged").tag("table", "voucher_purchase_orders")
                .counter().count()).isEqualTo(1012);
    }

    @Test
    void thePurge_neverRetainsLessThanAWeek_andStopsAtItsCap() {
        VoucherPurchaseOrderRepository orders = mock(VoucherPurchaseOrderRepository.class);
        when(orders.purgeUnpaidBefore(any(), anyInt())).thenReturn(10);

        VoucherOrderPurgeJob.Outcome outcome =
                new VoucherOrderPurgeJob(orders, metrics, new Tx(), true, 1, 10, 2).run(NOW);

        assertThat(outcome).isEqualTo(new VoucherOrderPurgeJob.Outcome(20, 2, false));
        verify(orders, times(2)).purgeUnpaidBefore(NOW.minus(7, ChronoUnit.DAYS), 10);
    }

    @Test
    void theRetentionSeries_isRegisteredAtZero() {
        assertThat(registry.find("loyalty.retention.purged").tag("table", "voucher_purchase_orders")
                .counter().count()).isZero();
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.CampaignRepository;
import com.innbucks.loyaltyservice.repository.FraudAttemptRepository;
import com.innbucks.loyaltyservice.repository.InvoiceRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.repository.VoucherTemplateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import java.io.StringWriter;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Outage risks (2026-12-17): the per-day report's range cap, and the CSV
 * exports' row cap, keyset paging and one transaction per page.
 */
class ReportRangeAndExportBoundsTest {

    private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final InvoiceRepository invoices = mock(InvoiceRepository.class);

    private final ReportingService reporting = new ReportingService(
            mock(TenantRepository.class), mock(MerchantRepository.class), mock(LoyaltyUserRepository.class),
            transactions, vouchers, invoices, mock(FraudAttemptRepository.class), mock(CampaignRepository.class),
            mock(MerchantService.class), mock(UserService.class), mock(ShopService.class), mock(ShopRepository.class),
            mock(VoucherTemplateRepository.class), mock(VoucherRedemptionRepository.class),
            mock(LoyaltyRuleRepository.class));

    // ---------------------------------------------------------------- the range cap

    @Test
    void aYearAndALeapDay_isServed_oneDayMoreIsRefused_beforeAnyQuery() {
        LocalDate from = LocalDate.of(2024, 1, 1);
        assertThat(reporting.pointsTimeSeries(TENANT, (UUID) null, from, from.plusDays(365))).hasSize(366);

        assertThatThrownBy(() -> reporting.pointsTimeSeries(TENANT, (UUID) null, from, from.plusDays(366)))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("RANGE_TOO_LONG");
                    assertThat(e.getStatus().value()).isEqualTo(400);
                    assertThat(e.getMessage()).isEqualTo(ReportingService.RANGE_TOO_LONG_MESSAGE);
                });
    }

    @Test
    void theRangeThatOomKilledThePod_isA400_andNothingIsRead() {
        LocalDate from = LocalDate.of(1000, 1, 1);
        LocalDate to = LocalDate.of(9000, 1, 1);
        assertThatThrownBy(() -> reporting.pointsTimeSeries(TENANT, (UUID) null, from, to))
                .hasFieldOrPropertyWithValue("code", "RANGE_TOO_LONG");
        assertThatThrownBy(() -> reporting.pointsTimeSeries(TENANT, java.util.Set.of(UUID.randomUUID()), from, to))
                .hasFieldOrPropertyWithValue("code", "RANGE_TOO_LONG");
        verifyNoInteractions(transactions);
    }

    @Test
    void anInvertedRange_keepsItsOwnCode() {
        assertThatThrownBy(() -> reporting.pointsTimeSeries(TENANT, (UUID) null,
                LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1)))
                .hasFieldOrPropertyWithValue("code", "RANGE_INVERTED");
    }

    @Test
    void sqlAggregatedReports_takeAnyRange() {
        // One row per type whatever the range: not capped.
        when(transactions.sumPointsByType(any(), any(), any(), any())).thenReturn(List.of());
        assertThat(reporting.pointsByType(TENANT, (UUID) null, LocalDate.of(2000, 1, 1),
                LocalDate.of(2026, 1, 1))).isEmpty();
    }

    // ---------------------------------------------------------------- the transaction export

    private static LoyaltyTransaction txn(Instant at) {
        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setId(UUID.randomUUID());
        t.setCreatedAt(at);
        t.setType(TransactionType.PURCHASE);
        t.setPointsDelta(BigDecimal.ONE);
        t.setUserId(UUID.randomUUID());
        return t;
    }

    private static CapacityProperties capacity(int maxRows, int pageSize) {
        return new CapacityProperties(null, null, maxRows, pageSize, Duration.ofSeconds(5), null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null);
    }

    /** Counts transactions; each callback runs inline. */
    private static final class CountingTx implements TransactionOperations {
        final AtomicInteger opened = new AtomicInteger();

        @Override
        public <T> T execute(TransactionCallback<T> action) {
            opened.incrementAndGet();
            TransactionStatus status = new SimpleTransactionStatus();
            return action.doInTransaction(status);
        }
    }

    private CountingTx installTx() throws Exception {
        CountingTx tx = new CountingTx();
        Field f = ReportingService.class.getDeclaredField("exportTx");
        f.setAccessible(true);
        f.set(reporting, tx);
        return tx;
    }

    /** A writer that records the truncation call and the order of events. */
    private static final class RecordingWriter extends StringWriter implements ReportingService.TruncationAware {
        final List<String> events = new ArrayList<>();

        @Override
        public void truncatedAt(int maxRows) {
            events.add("truncated:" + maxRows + ":written=" + getBuffer().length());
        }
    }

    @Test
    void theTransactionExport_pagesByKeyset_eachPageItsOwnTransaction() throws Exception {
        reporting.setCapacity(capacity(1000, 2));
        CountingTx tx = installTx();
        Instant t0 = Instant.parse("2026-12-01T08:00:00Z");
        LoyaltyTransaction a = txn(t0), b = txn(t0.plusSeconds(1)), c = txn(t0.plusSeconds(2));
        // probe (offset = the row cap): nothing past it
        when(transactions.exportPageForTenant(eq(TENANT), any(), any(), any(), any(), eq(PageRequest.of(1000, 1))))
                .thenReturn(List.of());
        // first page from the range start and the zero id, then after b
        when(transactions.exportPageForTenant(eq(TENANT), any(), any(), any(), eq(new UUID(0, 0)),
                eq(PageRequest.of(0, 2)))).thenReturn(List.of(a, b));
        when(transactions.exportPageForTenant(eq(TENANT), any(), any(), eq(b.getCreatedAt()), eq(b.getId()),
                eq(PageRequest.of(0, 2)))).thenReturn(List.of(c));

        RecordingWriter out = new RecordingWriter();
        ReportingService.ExportResult r = reporting.writeCsv(out, TENANT, null,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1));

        assertThat(r).isEqualTo(new ReportingService.ExportResult(3, false));
        assertThat(out.toString().lines()).hasSize(4);
        assertThat(out.events).isEmpty();
        assertThat(tx.opened.get()).as("the probe and two pages, each its own transaction").isEqualTo(3);
        // never the OFFSET/COUNT paging
        verify(transactions, never()).findByTenantIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(
                any(), any(), any(), any());
    }

    @Test
    void theTransactionExport_stopsAtTheRowCap_andSaysSoBeforeItsFirstWrite() throws Exception {
        reporting.setCapacity(capacity(3, 2));
        installTx();
        Instant t0 = Instant.parse("2026-12-01T08:00:00Z");
        LoyaltyTransaction a = txn(t0), b = txn(t0.plusSeconds(1)), c = txn(t0.plusSeconds(2));
        when(transactions.exportPageForTenant(eq(TENANT), any(), any(), any(), any(), eq(PageRequest.of(3, 1))))
                .thenReturn(List.of(txn(t0.plusSeconds(9))));
        when(transactions.exportPageForTenant(eq(TENANT), any(), any(), any(), eq(new UUID(0, 0)),
                eq(PageRequest.of(0, 2)))).thenReturn(List.of(a, b));
        // the last page asks only for what is left under the cap
        when(transactions.exportPageForTenant(eq(TENANT), any(), any(), eq(b.getCreatedAt()), eq(b.getId()),
                eq(PageRequest.of(0, 1)))).thenReturn(List.of(c));

        RecordingWriter out = new RecordingWriter();
        ReportingService.ExportResult r = reporting.writeCsv(out, TENANT, null,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1));

        assertThat(r).isEqualTo(new ReportingService.ExportResult(3, true));
        assertThat(out.events).containsExactly("truncated:3:written=0");
        assertThat(out.toString().lines()).hasSize(4).first().asString().startsWith("id,createdAt");
    }

    @Test
    void anEmptyScope_writesTheHeaderAlone_andReadsNothing() {
        StringWriter out = new StringWriter();
        ReportingService.ExportResult r = reporting.writeCsv(out, TENANT, java.util.Set.of(),
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1));
        assertThat(r.rows()).isZero();
        assertThat(out.toString().lines()).hasSize(1);
        verifyNoInteractions(transactions);
    }

    // ---------------------------------------------------------------- the voucher export

    private static Voucher voucher(Instant issuedAt) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setCode("9087876598764566");
        v.setStatus(Voucher.Status.ISSUED);
        v.setIssuedAt(issuedAt);
        return v;
    }

    @Test
    void theVoucherExport_pagesByKeyset_newestFirst_andStopsAtTheCap() throws Exception {
        reporting.setCapacity(capacity(3, 2));
        CountingTx tx = installTx();
        Instant t0 = Instant.parse("2026-12-01T08:00:00Z");
        Voucher a = voucher(t0.plusSeconds(3)), b = voucher(t0.plusSeconds(2)), c = voucher(t0.plusSeconds(1));
        when(vouchers.exportPage(any(), isNull(), isNull(), eq(3), eq(1))).thenReturn(List.of(voucher(t0)));
        when(vouchers.exportPage(any(), isNull(), isNull(), eq(0), eq(2))).thenReturn(List.of(a, b));
        when(vouchers.exportPage(any(), eq(b.getIssuedAt()), eq(b.getId()), eq(0), eq(1))).thenReturn(List.of(c));

        RecordingWriter out = new RecordingWriter();
        ReportingService.ExportResult r = reporting.writeVoucherCsv(out, "OPERATOR", null, null, null, null,
                null, null, null);

        assertThat(r).isEqualTo(new ReportingService.ExportResult(3, true));
        assertThat(out.events).containsExactly("truncated:3:written=0");
        assertThat(out.toString().lines()).hasSize(4);
        assertThat(tx.opened.get()).isEqualTo(3);
        verify(vouchers, never()).findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(Pageable.class));
    }

    @Test
    void theRefusals_stillComeBeforeTheProbe_andTheFirstWrite() throws Exception {
        installTx();
        StringWriter out = new StringWriter();
        assertThatThrownBy(() -> reporting.writeVoucherCsv(out, "NOPE", TENANT, null, null, null, null, null, null))
                .hasFieldOrPropertyWithValue("code", "BAD_SCOPE");
        assertThat(out.toString()).isEmpty();
        verify(vouchers, never()).exportPage(any(), any(), any(), anyInt(), anyInt());
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.entity.Invoice;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.InvoiceRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FC-80: the nightly run bills closed periods it missed, never a day twice, and
 * never reaches back past its floor.
 *
 * <p>Before, the run only ever looked at the period that had just closed, so a
 * DAILY day or a WEEKLY week whose night failed was never billed; and it judged
 * "already invoiced" by the EXACT period, so a merchant switched from DAILY to
 * MONTHLY was billed its whole month again on top of the days already billed.
 * Every voucher read here answers one $10 voucher per merchant for ANY window,
 * so every window the run looks at is billable: what is invoiced is decided by
 * the walk-back and the overlap rule alone.
 */
class InvoicingWalkBackTest {

    private static final UUID TENANT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    /** A Wednesday. */
    private static final LocalDate TODAY = LocalDate.of(2027, 1, 13);

    private final InvoiceRepository invoices = mock(InvoiceRepository.class);
    private final MerchantRepository merchants = mock(MerchantRepository.class);
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
    private final LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private final List<Object[]> existing = new ArrayList<>();

    private InvoicingService service(int catchUpDays, String catchUpFrom) {
        return new InvoicingService(invoices, merchants, transactions, vouchers, redemptions, rules,
                new LoyaltyProperties(null, null, null, new LoyaltyProperties.Invoice("INV", catchUpDays, catchUpFrom),
                        null, null, null),
                events, new InvoicingRunIsolationTest.RecordingTxManager(), meters);
    }

    private static Merchant merchant(Merchant.BillingCycle cycle, LocalDate created) {
        Merchant m = new Merchant();
        m.setId(UUID.randomUUID());
        m.setTenantId(TENANT);
        m.setName("Walk-back " + cycle);
        m.setCurrency("USD");
        m.setBillingCycle(cycle);
        m.setFeeIssuedType(Merchant.FeeType.FIXED);
        m.setFeeIssuedFixed(new BigDecimal("0.50"));
        m.setCreatedAt(created.atStartOfDay().toInstant(ZoneOffset.UTC));
        return m;
    }

    private void invoiced(Merchant m, LocalDate start, LocalDate end) {
        existing.add(new Object[]{m.getId(), start, end});
    }

    @BeforeEach
    void stub() {
        when(invoices.findPeriodsEndingOnOrAfter(any(), any())).thenReturn(existing);
        when(invoices.findOverlapping(any(), any(), any())).thenReturn(Optional.empty());
        when(transactions.sumPointsIssued(any(), any(), any())).thenReturn(BigDecimal.ZERO);
        when(transactions.sumPointsRedeemed(any(), any(), any())).thenReturn(BigDecimal.ZERO);
        when(invoices.saveAndFlush(any(Invoice.class))).thenAnswer(inv -> {
            Invoice i = inv.getArgument(0);
            i.setId(UUID.randomUUID());
            return i;
        });
    }

    private void billable(Merchant... ms) {
        when(merchants.findAll()).thenReturn(List.of(ms));
        List<Object[]> rows = new ArrayList<>();
        for (Merchant m : ms) {
            rows.add(new Object[]{m.getId(), Instant.parse("2027-01-01T10:00:00Z"), new BigDecimal("10.00")});
        }
        when(vouchers.issuedFaceValuesBetween(any(), any(), any())).thenReturn(rows);
    }

    /** The {@code [start, end]} of every invoice the run wrote, oldest first. */
    private List<String> written() {
        ArgumentCaptor<Invoice> saved = ArgumentCaptor.forClass(Invoice.class);
        verify(invoices, org.mockito.Mockito.atLeast(0)).saveAndFlush(saved.capture());
        return saved.getAllValues().stream()
                .sorted(Comparator.comparing(Invoice::getPeriodStart))
                .map(i -> i.getPeriodStart() + ".." + i.getPeriodEnd())
                .toList();
    }

    @Test
    void aDailyDayWhoseRunFailed_isBilledByALaterRun() {
        Merchant m = merchant(Merchant.BillingCycle.DAILY, LocalDate.of(2026, 1, 1));
        billable(m);
        // Billed every day of the look-back except 2027-01-09, whose run failed.
        for (LocalDate d = TODAY.minusDays(35); d.isBefore(TODAY); d = d.plusDays(1)) {
            if (!d.equals(LocalDate.of(2027, 1, 9))) {
                invoiced(m, d, d);
            }
        }

        assertThat(service(35, "").runPeriodicForAllMerchants(TODAY)).isEqualTo(1);
        assertThat(written()).containsExactly("2027-01-09..2027-01-09");
    }

    @Test
    void aWeeklyWeekWhoseRunFailed_isBilledByALaterRun() {
        Merchant m = merchant(Merchant.BillingCycle.WEEKLY, LocalDate.of(2026, 1, 1));
        billable(m);
        invoiced(m, LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 10));   // last week: billed
        invoiced(m, LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 27));
        invoiced(m, LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20));
        invoiced(m, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13));
        // Missed: 2026-12-28..2027-01-03. Weeks ending before 2026-12-09 are
        // past the 35-day look-back.

        assertThat(service(35, "").runPeriodicForAllMerchants(TODAY)).isEqualTo(1);
        assertThat(written()).containsExactly("2026-12-28..2027-01-03");
    }

    @Test
    void theLookBack_boundsHowFarTheRunReaches() {
        Merchant m = merchant(Merchant.BillingCycle.DAILY, LocalDate.of(2026, 1, 1));
        billable(m);

        // Nothing invoiced at all: every day that ended within 5 days is billed, no more.
        assertThat(service(5, "").runPeriodicForAllMerchants(TODAY)).isEqualTo(5);
        assertThat(written()).containsExactly(
                "2027-01-08..2027-01-08", "2027-01-09..2027-01-09", "2027-01-10..2027-01-10",
                "2027-01-11..2027-01-11", "2027-01-12..2027-01-12");
    }

    @Test
    void catchUpFrom_isAFloor_butTheMostRecentPeriodIsBilledWhateverItSays() {
        Merchant daily = merchant(Merchant.BillingCycle.DAILY, LocalDate.of(2026, 1, 1));
        Merchant monthly = merchant(Merchant.BillingCycle.MONTHLY, LocalDate.of(2026, 1, 1));
        billable(daily, monthly);

        // The floor is after yesterday: no walk-back at all, but the period that
        // closed most recently is billed, as the run always has.
        assertThat(service(35, "2027-01-13").runPeriodicForAllMerchants(TODAY)).isEqualTo(2);
        assertThat(written()).containsExactly("2026-12-01..2026-12-31", "2027-01-12..2027-01-12");
    }

    @Test
    void theShippedDefault_reachesNoPeriodThatEndedBeforeItShipped() {
        // The default catch-up-from (2026-12-08): on the first nights after the
        // deploy, the run walks back to no history the old run had already decided.
        LoyaltyProperties.Invoice defaults = new LoyaltyProperties.Invoice(null, null, null);
        assertThat(defaults.catchUpDays()).isEqualTo(35);
        assertThat(defaults.catchUpFloor()).isEqualTo(LocalDate.of(2026, 12, 8));

        Merchant m = merchant(Merchant.BillingCycle.DAILY, LocalDate.of(2026, 1, 1));
        billable(m);
        InvoicingService svc = new InvoicingService(invoices, merchants, transactions, vouchers, redemptions, rules,
                new LoyaltyProperties(null, null, null, null, null, null, null),
                events, new InvoicingRunIsolationTest.RecordingTxManager(), meters);

        assertThat(svc.runPeriodicForAllMerchants(LocalDate.of(2026, 12, 10))).isEqualTo(2);
        assertThat(written()).containsExactly("2026-12-08..2026-12-08", "2026-12-09..2026-12-09");
    }

    @Test
    void noPeriodThatEndedBeforeTheMerchantExisted_isLookedAt() {
        Merchant m = merchant(Merchant.BillingCycle.DAILY, LocalDate.of(2027, 1, 10));
        billable(m);

        assertThat(service(35, "").runPeriodicForAllMerchants(TODAY)).isEqualTo(3);
        assertThat(written()).containsExactly(
                "2027-01-10..2027-01-10", "2027-01-11..2027-01-11", "2027-01-12..2027-01-12");
    }

    @Test
    void aMonthAlreadyBilledByTheDay_isBilledOnlyFromTheDayAfterTheLastDailyInvoice() {
        // Switched from DAILY to MONTHLY on 2026-12-10: 1..9 December were billed
        // as days. Before FC-80 the whole of December was billed again on top.
        Merchant m = merchant(Merchant.BillingCycle.MONTHLY, LocalDate.of(2026, 1, 1));
        billable(m);
        for (LocalDate d = LocalDate.of(2026, 12, 1); d.isBefore(LocalDate.of(2026, 12, 10)); d = d.plusDays(1)) {
            invoiced(m, d, d);
        }

        assertThat(service(35, "").runPeriodicForAllMerchants(TODAY)).isEqualTo(1);
        assertThat(written()).containsExactly("2026-12-10..2026-12-31");
    }

    @Test
    void aPeriodCoveredToItsLastDay_isNotBilledAgain() {
        Merchant m = merchant(Merchant.BillingCycle.MONTHLY, LocalDate.of(2026, 1, 1));
        billable(m);
        // An operator invoiced a custom period that reaches the end of December.
        invoiced(m, LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 31));

        assertThat(service(35, "").runPeriodicForAllMerchants(TODAY)).isZero();
        verify(invoices, never()).saveAndFlush(any(Invoice.class));
    }

    @Test
    void anInvoiceAnotherWriterLandedMeanwhile_isSkipped_notCountedAsAFailure() {
        Merchant m = merchant(Merchant.BillingCycle.DAILY, LocalDate.of(2027, 1, 12));
        billable(m);
        // The unique index refused the insert: persist turns that into INVOICE_EXISTS.
        when(invoices.saveAndFlush(any(Invoice.class)))
                .thenThrow(LoyaltyException.conflict("INVOICE_EXISTS", "invoice already exists for this merchant + period"));

        assertThat(service(35, "").runPeriodicForAllMerchants(TODAY)).isZero();
        assertThat(meters.counter(InvoicingService.RUN_FAILED_METRIC).count()).isZero();
    }

    @Test
    void unbilledPart_isTheWholePeriod_nothing_orTheDaysAfterTheLatestOverlap() {
        var dec = new InvoicingService.Period(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        assertThat(InvoicingService.unbilledPart(dec, List.of())).isEqualTo(dec);
        assertThat(InvoicingService.unbilledPart(dec, List.of(
                new InvoicingService.Period(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)))))
                .as("an invoice that does not touch it").isEqualTo(dec);
        assertThat(InvoicingService.unbilledPart(dec, List.of(
                new InvoicingService.Period(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 5)),
                new InvoicingService.Period(LocalDate.of(2026, 12, 6), LocalDate.of(2026, 12, 12)))))
                .isEqualTo(new InvoicingService.Period(LocalDate.of(2026, 12, 13), LocalDate.of(2026, 12, 31)));
        assertThat(InvoicingService.unbilledPart(dec, List.of(dec))).isNull();
    }

    @Test
    void aBadLookBackOrFloor_failsTheBoot() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new LoyaltyProperties.Invoice("INV", 0, ""))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new LoyaltyProperties.Invoice("INV", 35, "08/12/2026"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new LoyaltyProperties.Invoice("INV", 35, " ").catchUpFloor()).isNull();
    }
}

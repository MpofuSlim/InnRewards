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
import com.innbucks.loyaltyservice.security.FeesPermissions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FC-80, the service half: a manual generate bills only a period that is over
 * and no day twice; a lost race on V77's unique index is a 409, not a 500;
 * and generating or settling is InnBucks' even if a caller reaches the service
 * past the endpoint's {@code @PreAuthorize}. The endpoints themselves are
 * pinned through the real chain by {@code InvoiceControllerSecurityTest}.
 */
class InvoiceGenerateAndPayAuthorityTest {

    private static final UUID TENANT = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    private final InvoiceRepository invoices = mock(InvoiceRepository.class);
    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);

    private final InvoicingService service = new InvoicingService(invoices, mock(MerchantRepository.class),
            transactions, vouchers, redemptions, rules,
            new LoyaltyProperties(null, null, null, null, null, null, null),
            mock(ApplicationEventPublisher.class), new InvoicingRunIsolationTest.RecordingTxManager(),
            new SimpleMeterRegistry());

    private final Merchant merchant = new Merchant();

    @BeforeEach
    void setUp() {
        merchant.setId(UUID.randomUUID());
        merchant.setTenantId(TENANT);
        merchant.setName("Chicken Inn");
        merchant.setCurrency("USD");
        merchant.setFeeIssuedType(Merchant.FeeType.FIXED);
        merchant.setFeeIssuedFixed(new BigDecimal("0.50"));
        when(invoices.findOverlapping(any(), any(), any())).thenReturn(Optional.empty());
        when(invoices.findByMerchantIdAndPeriodStartAndPeriodEnd(any(), any(), any())).thenReturn(Optional.empty());
        when(vouchers.findByMerchantIdAndIssuedAtBetween(any(), any(), any())).thenReturn(List.of(voucher()));
        when(transactions.sumPointsIssued(any(), any(), any())).thenReturn(BigDecimal.ZERO);
        when(transactions.sumPointsRedeemed(any(), any(), any())).thenReturn(BigDecimal.ZERO);
        when(invoices.saveAndFlush(any(Invoice.class))).thenAnswer(inv -> {
            Invoice i = inv.getArgument(0);
            i.setId(UUID.randomUUID());
            return i;
        });
        authenticate("ROLE_SUPER_ADMIN");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static com.innbucks.loyaltyservice.entity.Voucher voucher() {
        var v = new com.innbucks.loyaltyservice.entity.Voucher();
        v.setValue(new BigDecimal("10.00"));
        return v;
    }

    private static void authenticate(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "someone@example.com", null, Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private static String codeOf(Runnable call) {
        try {
            call.run();
        } catch (LoyaltyException e) {
            return e.getCode();
        }
        throw new AssertionError("expected a refusal");
    }

    // ------------------------------------------------------------- the period

    @Test
    void aPeriodThatHasNotEnded_isRefused_andNothingIsRead() {
        // The current month: before FC-80 this was invoiced for the days so far,
        // and the nightly run then saw the month as billed and never billed the rest.
        assertThatThrownBy(() -> service.generateClosedPeriod(merchant,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), TODAY))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(InvoicingService.NOT_ENDED_CODE);
                    assertThat(e.getStatus().value()).isEqualTo(400);
                    assertThat(e.getMessage()).isEqualTo("This billing period ends on 2026-12-31 and has not "
                            + "ended yet. Invoice it from 2027-01-01.");
                });
        // Today itself is not over either.
        assertThat(codeOf(() -> service.generateClosedPeriod(merchant, TODAY, TODAY, TODAY)))
                .isEqualTo(InvoicingService.NOT_ENDED_CODE);
        verify(invoices, never()).saveAndFlush(any(Invoice.class));
    }

    @Test
    void aPeriodThatEndedYesterday_isGenerated() {
        Optional<Invoice> inv = service.generateClosedPeriod(merchant,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 7), TODAY);
        assertThat(inv).isPresent();
        assertThat(inv.get().getTotalAmount()).isEqualByComparingTo("0.50");
    }

    @Test
    void aStartAfterTheEnd_isRefused() {
        assertThat(codeOf(() -> service.generateClosedPeriod(merchant,
                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 1), TODAY)))
                .isEqualTo(InvoicingService.INVALID_PERIOD_CODE);
    }

    @Test
    void theSamePeriodAgain_isInvoiceExists_andSomeOfItsDays_isOverlaps() {
        Invoice nov = new Invoice();
        nov.setInvoiceNumber("INV-1-1000");
        nov.setPeriodStart(LocalDate.of(2026, 11, 1));
        nov.setPeriodEnd(LocalDate.of(2026, 11, 30));
        when(invoices.findOverlapping(eq(merchant.getId()), any(), any())).thenReturn(Optional.of(nov));

        assertThat(codeOf(() -> service.generateClosedPeriod(merchant,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), TODAY))).isEqualTo("INVOICE_EXISTS");
        assertThatThrownBy(() -> service.generateClosedPeriod(merchant,
                LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 5), TODAY))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(InvoicingService.OVERLAP_CODE);
                    assertThat(e.getStatus().value()).isEqualTo(409);
                    assertThat(e.getMessage()).isEqualTo("Invoice INV-1-1000 already covers 2026-11-01 to "
                            + "2026-11-30. Choose days no invoice covers.");
                });
        verify(invoices, never()).saveAndFlush(any(Invoice.class));
    }

    @Test
    void aLostRaceOnTheUniqueIndex_isInvoiceExists_notA500() {
        when(invoices.saveAndFlush(any(Invoice.class))).thenThrow(new DataIntegrityViolationException("could not execute",
                new ConstraintViolationException("duplicate key", new SQLException("duplicate key value violates "
                        + "unique constraint \"uq_invoices_merchant_period\"", "23505"), "uq_invoices_merchant_period")));

        assertThat(codeOf(() -> service.generateClosedPeriod(merchant,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), TODAY))).isEqualTo("INVOICE_EXISTS");
    }

    @Test
    void anotherConstraint_isNotMistakenForADuplicatePeriod() {
        DataIntegrityViolationException other = new DataIntegrityViolationException("could not execute",
                new ConstraintViolationException("duplicate key", new SQLException("duplicate key value violates "
                        + "unique constraint \"invoices_invoice_number_key\"", "23505"), "invoices_invoice_number_key"));
        when(invoices.saveAndFlush(any(Invoice.class))).thenThrow(other);

        assertThatThrownBy(() -> service.generateClosedPeriod(merchant,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), TODAY)).isSameAs(other);
    }

    // ------------------------------------------------------------- the caller

    @Test
    void aMerchantsOwnAdmin_mayNeitherGenerateNorPay_evenPastTheEndpoint() {
        Invoice inv = new Invoice();
        inv.setId(UUID.randomUUID());
        inv.setTenantId(TENANT);
        inv.setMerchantId(merchant.getId());
        when(invoices.findById(inv.getId())).thenReturn(Optional.of(inv));

        for (String role : List.of("ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER")) {
            authenticate(role);
            assertThat(codeOf(() -> service.generateClosedPeriod(merchant,
                    LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), TODAY)))
                    .as(role).isEqualTo(InvoicingService.PLATFORM_ONLY_CODE);
            assertThat(codeOf(() -> service.markPaid(TENANT, inv.getId())))
                    .as(role).isEqualTo(InvoicingService.PLATFORM_ONLY_CODE);
        }
        assertThat(inv.getStatus()).isEqualTo(Invoice.Status.PENDING);
        assertThat(inv.getPaidAt()).isNull();
    }

    @Test
    void aFinanceRoleHoldingLoyaltyFeesManage_marksPaid() {
        authenticate("ROLE_PRODUCT_OFFICER", FeesPermissions.MANAGE);
        Invoice inv = new Invoice();
        inv.setId(UUID.randomUUID());
        inv.setTenantId(TENANT);
        inv.setMerchantId(merchant.getId());
        when(invoices.findById(inv.getId())).thenReturn(Optional.of(inv));

        Instant before = Instant.now();
        assertThat(service.markPaid(TENANT, inv.getId()).getStatus()).isEqualTo(Invoice.Status.PAID);
        assertThat(inv.getPaidAt()).isAfterOrEqualTo(before);
    }
}

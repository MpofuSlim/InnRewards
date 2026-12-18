package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.integration.VoucherRedemptionAuditWriter;
import com.innbucks.loyaltyservice.integration.VoucherRedemptionRejectedEvent;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.CryptoSigner;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
 * The refusal-evidence budget in {@link VoucherService} (2026-12-17): an
 * EXPIRED / REVOKED / ALREADY_REDEEMED refusal past the caller's budget
 * answers exactly the same and writes neither row; an expired voucher is still
 * flipped to EXPIRED.
 */
class RefusalEvidenceWiringTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String HOLDER_PHONE = "+263786546765";
    private static final String CODE = "4829137605128368";
    private final CryptoSigner signer = new CryptoSigner("change-me-voucher-secret-change-me-voucher-secret");

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
    private final LoyaltyUserRepository users = mock(LoyaltyUserRepository.class);
    private final UserService userService = mock(UserService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final FraudService fraud = mock(FraudService.class);
    private final LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final RefusalEvidenceBudget budget = mock(RefusalEvidenceBudget.class);

    private VoucherService service;

    @BeforeEach
    void setUp() {
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class), redemptions,
                merchants, merchantAuthz, new SupportedCurrencies("USD", "USD"),
                mock(LoyaltyRuleRepository.class), users, userService, mock(NotificationGateway.class),
                fraud, metrics,
                mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null),
                new ExchangeRateService(mock(ExchangeRateRepository.class),
                        new SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
                events);
        service.setRefusalEvidence(budget);
        when(metrics.redemptionLatency()).thenReturn(mock(io.micrometer.core.instrument.Timer.class));
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenReturn(new Merchant());
        when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(new Merchant());
        var auth = new UsernamePasswordAuthenticationToken(
                "till@test.local", null, List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT, null, null, null));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private Voucher voucher(Voucher.Status status, Instant expiresAt) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT);
        v.setStatus(status);
        v.setUsesRemaining(status == Voucher.Status.REDEEMED ? 0 : 1);
        v.setValue(new BigDecimal("5.00"));
        v.setRemainingBalance(status == Voucher.Status.REDEEMED ? BigDecimal.ZERO : new BigDecimal("5.00"));
        v.setBaseValue(new BigDecimal("5.0000"));
        v.setCurrency("USD");
        v.setAssigneePhone(HOLDER_PHONE);
        v.setExpiresAt(expiresAt);
        v.setCode(CODE);
        v.setSignature(signer.sign(TENANT + ":-:" + CODE));
        when(vouchers.lockByCode(CODE)).thenReturn(Optional.of(v));
        LoyaltyUser holder = new LoyaltyUser();
        holder.setId(UUID.randomUUID());
        holder.setTenantId(TENANT);
        holder.setPhoneNumber(HOLDER_PHONE);
        holder.setStatus(LoyaltyUser.Status.ACTIVE);
        when(users.findByTenantIdAndPhoneNumber(TENANT, HOLDER_PHONE)).thenReturn(Optional.of(holder));
        when(userService.spendabilityOf(holder)).thenReturn(UserService.Spendability.OK);
        return v;
    }

    private void redeem() {
        service.redeem(TENANT, MERCHANT, new Dtos.RedeemVoucherRequest(MERCHANT, CODE, null,
                "TILL-3", "device-1", "10.0.0.1", null, null));
    }

    @Test
    void underTheBudget_aSpentVoucher_writesBothRows_asBefore() {
        voucher(Voucher.Status.REDEEMED, Instant.now().plus(30, ChronoUnit.DAYS));
        when(budget.record(eq(RefusalEvidenceBudget.ALREADY_REDEEMED), any())).thenReturn(true);

        assertThatThrownBy(this::redeem).isInstanceOf(LoyaltyException.class)
                .extracting("code").isEqualTo("ALREADY_REDEEMED");

        verify(events).publishEvent(any(VoucherRedemptionRejectedEvent.class));
        verify(fraud).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void overTheBudget_aSpentVoucher_answersTheSame_andWritesNothing() {
        voucher(Voucher.Status.REDEEMED, Instant.now().plus(30, ChronoUnit.DAYS));
        when(budget.record(eq(RefusalEvidenceBudget.ALREADY_REDEEMED), any())).thenReturn(false);

        assertThatThrownBy(this::redeem).isInstanceOf(LoyaltyException.class)
                .extracting("code").isEqualTo("ALREADY_REDEEMED");

        verify(events, never()).publishEvent(any(VoucherRedemptionRejectedEvent.class));
        verify(fraud, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void overTheBudget_aRevokedVoucher_writesNothing() {
        voucher(Voucher.Status.REVOKED, Instant.now().plus(30, ChronoUnit.DAYS));
        when(budget.record(eq(RefusalEvidenceBudget.REVOKED), any())).thenReturn(false);

        assertThatThrownBy(this::redeem).isInstanceOf(LoyaltyException.class)
                .extracting("code").isEqualTo("REVOKED");

        verify(events, never()).publishEvent(any(VoucherRedemptionRejectedEvent.class));
        verify(fraud, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void overTheBudget_anExpiredVoucher_isStillFlipped_butNoRowIsWritten() {
        Voucher v = voucher(Voucher.Status.ISSUED, Instant.now().minus(1, ChronoUnit.DAYS));
        when(budget.record(eq(RefusalEvidenceBudget.EXPIRED), any())).thenReturn(false);

        assertThatThrownBy(this::redeem).isInstanceOf(LoyaltyException.class)
                .extracting("code").isEqualTo("EXPIRED");

        ArgumentCaptor<VoucherRedemptionRejectedEvent> event = ArgumentCaptor.forClass(VoucherRedemptionRejectedEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().markExpired()).isTrue();
        assertThat(event.getValue().recordRow()).isFalse();
        verify(fraud, never()).record(any(), any(), any(), any(), any(), any(), any(), any());

        // ... and the listener flips the voucher without writing the REJECTED row.
        VoucherRedemptionAuditWriter writer = new VoucherRedemptionAuditWriter(redemptions, vouchers, null);
        writer.onRedemptionRejected(event.getValue());
        verify(redemptions, never()).saveAndFlush(any(VoucherRedemption.class));
        verify(vouchers).markExpiredIfDue(v.getId());
    }
}

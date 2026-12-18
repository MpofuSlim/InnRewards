package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link VoucherService} asks {@link VoucherActionLimits} on a staff revoke and
 * a staff transfer, before anything is written; tells a PAID voucher's holder of
 * its revoke; and tells the previous holder of a STAFF transfer who moved it
 * (2026-12-18).
 */
class VoucherStaffActionWiringTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String HOLDER_PHONE = "+263771111111";
    private static final String RECIPIENT_PHONE = "+263772222222";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final MerchantRepository merchants = mock(MerchantRepository.class);
    private final UserService userService = mock(UserService.class);
    private final MemberActivityNotifier memberNotifier = mock(MemberActivityNotifier.class);
    private final VoucherActionLimits limits = mock(VoucherActionLimits.class);
    private VoucherService service;

    @BeforeEach
    void setUp() {
        LoyaltyProperties props = mock(LoyaltyProperties.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
        when(props.voucher().secret()).thenReturn("test-voucher-secret");
        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setTenantId(TENANT);
        when(merchants.findById(MERCHANT)).thenReturn(Optional.of(m));
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class),
                mock(VoucherRedemptionRepository.class), mock(MerchantService.class),
                new MerchantAuthz(merchants, mock(ShopRepository.class)),
                new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
                mock(com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository.class),
                mock(LoyaltyUserRepository.class), userService, mock(NotificationGateway.class),
                mock(FraudService.class), new LoyaltyMetrics(new SimpleMeterRegistry()), memberNotifier, props,
                new ExchangeRateService(mock(com.innbucks.loyaltyservice.repository.ExchangeRateRepository.class),
                        new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
                        new BigDecimal("25")),
                mock(org.springframework.context.ApplicationEventPublisher.class));
        service.setVoucherActionLimits(limits);
        when(vouchers.findByCode(anyString())).thenReturn(Optional.empty());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aRevoke_spendsTheCap_beforeTheStatusChanges() {
        Voucher v = liveVoucher();
        authenticate("ROLE_SHOP_ADMIN", MERCHANT, null);
        doThrow(new TooManyRequestsException(TooManyRequestsException.REVOKE_LIMIT_EXCEEDED, "m", 60))
                .when(limits).spend(VoucherActionLimits.Action.REVOKE);

        assertThatThrownBy(() -> service.revoke(TENANT, v.getId())).isInstanceOf(TooManyRequestsException.class);
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.ISSUED);
    }

    @Test
    void aRevokeTheCallerMayNotMake_spendsNothing() {
        Voucher v = liveVoucher();
        authenticate("ROLE_SHOP_ADMIN", UUID.randomUUID(), null);
        assertThatThrownBy(() -> service.revoke(TENANT, v.getId())).isInstanceOf(LoyaltyException.class);
        verify(limits, never()).spend(any());
    }

    @Test
    void aPaidLiveVoucher_revoked_tellsItsHolder() {
        Voucher v = liveVoucher();
        when(limits.isPaid(v.getId())).thenReturn(true);
        authenticate("ROLE_SHOP_ADMIN", MERCHANT, null);

        service.revoke(TENANT, v.getId());

        assertThat(v.getStatus()).isEqualTo(Voucher.Status.REVOKED);
        verify(limits).spend(VoucherActionLimits.Action.REVOKE);
        verify(limits).revokedPaid(v, HOLDER_PHONE);
    }

    @Test
    void anUnpaidVoucher_orOneAlreadySpent_isRevokedQuietly() {
        Voucher unpaid = liveVoucher();
        authenticate("ROLE_SHOP_ADMIN", MERCHANT, null);
        service.revoke(TENANT, unpaid.getId());

        Voucher spent = liveVoucher();
        spent.setStatus(Voucher.Status.REDEEMED);
        when(limits.isPaid(spent.getId())).thenReturn(true);
        service.revoke(TENANT, spent.getId());

        verify(limits, never()).revokedPaid(any(), any());
    }

    @Test
    void aStaffTransfer_spendsTheCap_andTellsThePreviousHolderWhoMovedIt() {
        Voucher v = liveVoucher();
        recipient();
        authenticate("ROLE_SHOP_ADMIN", MERCHANT, null);

        service.transfer(TENANT, v.getId(), new Dtos.VoucherTransferRequest(null, RECIPIENT_PHONE, null));

        verify(limits).spend(VoucherActionLimits.Action.TRANSFER);
        verify(memberNotifier).notifyVoucherMovedByStaff(eq(MERCHANT), eq(HOLDER_PHONE),
                eq(new BigDecimal("10.0000")), eq("USD"));
        verify(memberNotifier, never()).notifyVoucherSent(any(), any(), any());
    }

    @Test
    void aStaffTransferOverTheCap_movesNothing() {
        Voucher v = liveVoucher();
        recipient();
        authenticate("ROLE_SHOP_ADMIN", MERCHANT, null);
        doThrow(new TooManyRequestsException(TooManyRequestsException.TRANSFER_LIMIT_EXCEEDED, "m", 60))
                .when(limits).spend(VoucherActionLimits.Action.TRANSFER);

        assertThatThrownBy(() -> service.transfer(TENANT, v.getId(),
                new Dtos.VoucherTransferRequest(null, RECIPIENT_PHONE, null)))
                .isInstanceOf(TooManyRequestsException.class);
        assertThat(v.getAssigneePhone()).isEqualTo(HOLDER_PHONE);
        assertThat(v.getTransferredAt()).isNull();
    }

    @Test
    void theHoldersOwnTransfer_spendsNothing_andKeepsTheSenderCopy() {
        Voucher v = liveVoucher();
        recipient();
        authenticate("ROLE_CUSTOMER", null, HOLDER_PHONE);

        service.transfer(TENANT, v.getId(), new Dtos.VoucherTransferRequest(null, RECIPIENT_PHONE, null));

        verify(limits, never()).spend(any());
        verify(memberNotifier).notifyVoucherSent(eq(HOLDER_PHONE), any(), eq("USD"));
        verify(memberNotifier, never()).notifyVoucherMovedByStaff(any(), any(), any(), any());
    }

    private Voucher liveVoucher() {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT);
        v.setCode("4829137605128368");
        v.setSignature("sig");
        v.setStatus(Voucher.Status.ISSUED);
        v.setAssignedUserId(UUID.randomUUID());
        v.setAssigneePhone(HOLDER_PHONE);
        v.setUsesRemaining(1);
        v.setIssuedAt(Instant.now().minus(1, ChronoUnit.DAYS));
        v.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setValue(new BigDecimal("10.0000"));
        v.setCurrency("USD");
        when(vouchers.lockById(v.getId())).thenReturn(Optional.of(v));
        when(vouchers.findById(v.getId())).thenReturn(Optional.of(v));
        return v;
    }

    private void recipient() {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(UUID.randomUUID());
        u.setPhoneNumber(RECIPIENT_PHONE);
        when(userService.findOrCreatePending(eq(TENANT), eq(RECIPIENT_PHONE), any())).thenReturn(u);
    }

    private static void authenticate(String role, UUID merchantId, String phone) {
        var auth = new UsernamePasswordAuthenticationToken(
                "staff@test.local", null, List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(merchantId, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

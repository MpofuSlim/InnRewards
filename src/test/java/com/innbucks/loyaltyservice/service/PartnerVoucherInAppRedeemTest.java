package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.VoucherCodeGuessException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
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
 * 2026-12-14: a PARTNER voucher redeemed in the app by its own holder. It used
 * to answer exactly like an unknown code: a counted guess for the redeem
 * lockout and INVALID_CODE fraud evidence, which the fraud hold counts. The
 * holder already sees the voucher (and its code) in their wallet, so the
 * pretence protected nothing and punished the one person entitled to it. Now:
 * a plain 409 PARTNER_VOUCHER, recorded nowhere, counted nowhere. Anyone else
 * (another customer, a till, a till token carrying the holder's number) still
 * gets exactly the old counted 404.
 */
class PartnerVoucherInAppRedeemTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID PARTNER = UUID.randomUUID();
    private static final String HOLDER = "+263786546765";
    private static final String CODE = "4829137605128368";
    private static final String VOUCHER_SECRET = "change-me-voucher-secret-change-me-voucher-secret";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final FraudService fraud = mock(FraudService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);
    private final CryptoSigner signer = new CryptoSigner(VOUCHER_SECRET);
    private VoucherService service;

    @BeforeEach
    void setUp() {
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class),
                mock(VoucherRedemptionRepository.class), merchants, merchantAuthz,
                new SupportedCurrencies("USD", "USD"), mock(LoyaltyRuleRepository.class),
                mock(LoyaltyUserRepository.class), mock(UserService.class), mock(NotificationGateway.class),
                fraud, metrics, mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null),
                new ExchangeRateService(mock(ExchangeRateRepository.class),
                        new SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
                mock(ApplicationEventPublisher.class));
        when(metrics.redemptionLatency()).thenReturn(mock(io.micrometer.core.instrument.Timer.class));
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenReturn(new Merchant());
        when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(new Merchant());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private Voucher partnerVoucher(String storedHolderPhone) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT);
        v.setPartnerId(PARTNER);
        v.setStatus(Voucher.Status.ISSUED);
        v.setUsesRemaining(1);
        v.setValue(new BigDecimal("20.00"));
        v.setRemainingBalance(new BigDecimal("20.00"));
        v.setCurrency("USD");
        v.setAssigneePhone(storedHolderPhone);
        v.setExpiresAt(Instant.now().plus(365, ChronoUnit.DAYS));
        v.setCode(CODE);
        v.setSignature(signer.sign(TENANT + ":-:" + CODE));
        when(vouchers.lockByCode(CODE)).thenReturn(Optional.of(v));
        return v;
    }

    private Dtos.RedemptionResponse redeem() {
        return service.redeemIdempotent(TENANT, MERCHANT, new Dtos.RedeemVoucherRequest(MERCHANT, CODE,
                null, null, "device-1", "10.0.0.1", new BigDecimal("20.00"), "APP-1"));
    }

    private static void as(String phone, UUID merchantClaim, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("caller", null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(merchantClaim, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void theHolder_inTheApp_getsAPlainRefusal_notCounted_notRecorded() {
        Voucher v = partnerVoucher(HOLDER);
        as(HOLDER, null, "ROLE_CUSTOMER");

        assertThatThrownBy(this::redeem)
                .isInstanceOf(LoyaltyException.class)
                .isNotInstanceOf(VoucherCodeGuessException.class)
                .satisfies(e -> {
                    LoyaltyException le = (LoyaltyException) e;
                    assertThat(le.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(le.getCode()).isEqualTo("PARTNER_VOUCHER");
                    assertThat(le.getMessage()).isEqualTo(
                            "This voucher can only be used through the partner service it was bought on, not here.");
                });
        verify(fraud, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(v.getRemainingBalance()).isEqualByComparingTo("20.00");
    }

    @Test
    void theHolder_whoseNumberIsStoredInAnotherSpelling_isRecognisedToo() {
        partnerVoucher("263786546765");
        as(HOLDER, null, "ROLE_CUSTOMER");

        assertThatThrownBy(this::redeem)
                .isNotInstanceOf(VoucherCodeGuessException.class)
                .hasFieldOrPropertyWithValue("code", "PARTNER_VOUCHER");
    }

    @Test
    void anotherCustomer_stillGetsTheCountedUnknownCode() {
        partnerVoucher(HOLDER);
        as("+263771111111", null, "ROLE_CUSTOMER");

        assertThatThrownBy(this::redeem)
                .isInstanceOf(VoucherCodeGuessException.class)
                .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND);
        verify(fraud).record(eq(TENANT), any(), eq(MERCHANT), eq(CODE), eq(FraudAttempt.Reason.INVALID_CODE),
                eq("partner voucher presented off the partner API"), any(), any());
    }

    @Test
    void aTill_evenOneCarryingTheHoldersNumber_stillGetsTheCountedUnknownCode() {
        partnerVoucher(HOLDER);
        as(HOLDER, MERCHANT, "ROLE_SHOP_USER");

        assertThatThrownBy(this::redeem)
                .isInstanceOf(VoucherCodeGuessException.class)
                .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND);
    }

    @Test
    void aCustomerTokenMixedWithAStaffRole_provesNoPhone_andGetsTheUnknownCode() {
        partnerVoucher(HOLDER);
        as(HOLDER, MERCHANT, "ROLE_CUSTOMER", "ROLE_SHOP_ADMIN");

        assertThatThrownBy(this::redeem)
                .isInstanceOf(VoucherCodeGuessException.class);
    }
}

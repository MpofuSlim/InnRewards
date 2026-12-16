package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.PhoneRegistrationRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.util.MsisdnValidator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A voucher recipient someone TYPES on our own apps must be a mobile number of
 * the cell's country (2026-12-16): {@code 400 RECIPIENT_NOT_LOCAL_MOBILE}
 * "Vouchers can only be sent to a local mobile number.", the points transfer's
 * FC-84 code, on the portal's issue, a voucher transfer and a voucher list line.
 * Refused before anything is written. A paid order's issue is never refused (the
 * money moved); its message is skipped by the guard instead.
 */
class VoucherRecipientLocalMobileTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String FOREIGN = "+27821234567";
    private static final String MESSAGE = "Vouchers can only be sent to a local mobile number.";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final UserService realUsers = new UserService(mock(LoyaltyUserRepository.class),
            mock(WalletRepository.class), null, null, mock(PhoneRegistrationRepository.class), null);
    private final UserService userService = mock(UserService.class);
    private VoucherService service;

    @BeforeEach
    void setUp() {
        LoyaltyProperties props = mock(LoyaltyProperties.class, RETURNS_DEEP_STUBS);
        when(props.voucher().secret()).thenReturn("test-voucher-secret-value");
        SupportedCurrencies currencies = new SupportedCurrencies("USD", "USD");
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class),
                mock(VoucherRedemptionRepository.class), mock(MerchantService.class), merchantAuthz, currencies,
                mock(LoyaltyRuleRepository.class), mock(LoyaltyUserRepository.class), userService,
                mock(NotificationGateway.class), mock(FraudService.class),
                new LoyaltyMetrics(new SimpleMeterRegistry()),
                mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class), props,
                new ExchangeRateService(mock(ExchangeRateRepository.class), currencies, new BigDecimal("25")),
                mock(org.springframework.context.ApplicationEventPublisher.class));
        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setTenantId(TENANT);
        m.setCurrency("USD");
        when(merchantAuthz.requireCallerAdministersMerchant(any(), any())).thenReturn(m);
        // The mock answers exactly as the real rule does.
        when(userService.normalizeLocalMobile(anyString(), anyString()))
                .thenAnswer(inv -> realUsers.normalizeLocalMobile(inv.getArgument(0), inv.getArgument(1)));
    }

    @Test
    void theRule_sameCodeAsTheTransfer_withTheVouchersOwnWords() {
        assertThat(realUsers.normalizeLocalMobile("0771234567", MESSAGE)).isEqualTo("+263771234567");
        assertThatThrownBy(() -> realUsers.normalizeLocalMobile(FOREIGN, MESSAGE))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("RECIPIENT_NOT_LOCAL_MOBILE");
                    assertThat(e.getMessage()).isEqualTo(MESSAGE);
                });
        assertThatThrownBy(() -> realUsers.normalizeLocalMobile("not a phone", MESSAGE))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> assertThat(e.getCode()).isEqualTo("BAD_PHONE"));
        // The points transfer keeps its own words.
        assertThatThrownBy(() -> realUsers.normalizeLocalMobile(FOREIGN))
                .hasMessage("Points can only be sent to a local mobile number.");
        assertThat(realUsers.isLocalMobile("+263771234567")).isTrue();
        assertThat(realUsers.isLocalMobile(FOREIGN)).isFalse();
    }

    @Test
    void issue_toAnotherCountrysNumber_isRefused_beforeAnythingIsCreated() {
        Dtos.IssueVoucherRequest req = new Dtos.IssueVoucherRequest(MERCHANT, null, new BigDecimal("5.00"), "USD",
                null, FOREIGN, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.issue(TENANT, req))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("RECIPIENT_NOT_LOCAL_MOBILE");
                    assertThat(e.getMessage()).isEqualTo(MESSAGE);
                });
        verify(vouchers, never()).save(any(Voucher.class));
        verify(userService, never()).findOrCreatePending(any(), any(), any());
    }

    @Test
    void transfer_toAnotherCountrysNumber_isRefused_beforeTheVoucherIsLocked() {
        assertThatThrownBy(() -> service.transfer(TENANT, UUID.randomUUID(),
                new Dtos.VoucherTransferRequest(null, FOREIGN, null)))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("RECIPIENT_NOT_LOCAL_MOBILE");
                    assertThat(e.getMessage()).isEqualTo(MESSAGE);
                });
        verifyNoInteractions(vouchers);
    }

    @Test
    void aListLine_withAnotherCountrysNumber_isALineError() {
        String csv = "phone,amount\r\n0771234567,5.00\r\n+27821234567,5.00\r\n";
        assertThatThrownBy(() -> VoucherListCsv.parse(csv.getBytes(StandardCharsets.UTF_8), 200,
                raw -> MsisdnValidator.normalizeToE164(raw, "ZW"),
                e164 -> MsisdnValidator.isLocalMobile(e164, "ZW")))
                .isInstanceOfSatisfying(LoyaltyDataException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("LIST_INVALID");
                    @SuppressWarnings("unchecked")
                    List<VoucherListCsv.LineError> errors =
                            (List<VoucherListCsv.LineError>) ((Map<String, Object>) e.getData()).get("errors");
                    assertThat(errors).containsExactly(new VoucherListCsv.LineError(3, "phone", MESSAGE));
                });
        // Without the local rule (the old 3-argument parse) the line is accepted.
        assertThat(VoucherListCsv.parse(csv.getBytes(StandardCharsets.UTF_8), 200,
                raw -> MsisdnValidator.normalizeToE164(raw, "ZW"))).hasSize(2);
        assertThat(Optional.of(VoucherListCsv.NOT_LOCAL_MOBILE)).contains(MESSAGE);
    }
}

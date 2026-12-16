package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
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
 * A customer spends WHOLE points (2026-12-16): {@code /loyalty/redeem} with a
 * plain customer's own token refuses a fraction of a point with
 * {@code 400 REDEEM_WHOLE_POINTS_ONLY}, before anything is debited. Every burn
 * texts the customer, and 0.0001 points was a row and a message each. The
 * till's burn is unchanged (POS guide), and the spend's notice names the merchant
 * for its message budget.
 */
class RedemptionWholePointsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final String PHONE = "+263771234567";

    private final UserService users = mock(UserService.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final WalletService walletService = mock(WalletService.class);
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final RedemptionRateService rateService = mock(RedemptionRateService.class);
    private final MemberActivityNotifier memberNotifier = mock(MemberActivityNotifier.class);
    @SuppressWarnings("unchecked")
    private final org.springframework.beans.factory.ObjectProvider<RedemptionService> self =
            mock(org.springframework.beans.factory.ObjectProvider.class);
    private final RedemptionService service = new RedemptionService(users, merchants, walletService, transactions,
            mock(LoyaltyMetrics.class), rateService, memberNotifier, self,
            new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
            new ExchangeRateService(mock(com.innbucks.loyaltyservice.repository.ExchangeRateRepository.class),
                    new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
            mock(com.innbucks.loyaltyservice.security.MerchantAuthz.class));

    @BeforeEach
    void setUp() {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(USER);
        u.setPhoneNumber(PHONE);
        when(users.require(TENANT, USER)).thenReturn(u);
        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setCurrency("USD");
        when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(m);
        Wallet w = new Wallet();
        w.setId(UUID.randomUUID());
        when(walletService.mainWallet(PHONE)).thenReturn(w);
        when(walletService.apply(any(), any(), any(), any(), any())).thenReturn(new BigDecimal("50"));
        when(rateService.valueOf(any(), any())).thenReturn(new BigDecimal("0.0100"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void as(String role, String phone) {
        var auth = new UsernamePasswordAuthenticationToken("caller", null, List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(null, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static Dtos.RedemptionRequest points(String points) {
        return new Dtos.RedemptionRequest(MERCHANT, USER, new BigDecimal(points), "reason", null);
    }

    @Test
    void aCustomersFractionOfAPoint_isRefused_andNothingIsDebited() {
        as("ROLE_CUSTOMER", PHONE);
        assertThatThrownBy(() -> service.redeemPoints(TENANT, MERCHANT, points("0.0001"), true))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REDEEM_WHOLE_POINTS_ONLY");
                    assertThat(e.getStatus().value()).isEqualTo(400);
                    assertThat(e.getMessage()).isEqualTo("Points can only be spent in whole numbers.");
                });
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
        verify(transactions, never()).save(any());
    }

    @Test
    void aCustomersWholePoints_arePosted_andTheNoticeNamesTheMerchant() {
        as("ROLE_CUSTOMER", PHONE);
        service.redeemPoints(TENANT, MERCHANT, points("2.0000"), true);
        verify(walletService).apply(any(), eq(new BigDecimal("-2.0000")), any(), any(), eq(TENANT));
        verify(memberNotifier).notifyPointsRedeemedAt(eq(MERCHANT), eq(PHONE), any(), any());
    }

    @Test
    void aTillsFractionalBurn_isUnchanged() {
        as("ROLE_SHOP_USER", null);
        service.redeemPoints(TENANT, MERCHANT, points("0.5"), true);
        verify(walletService).apply(any(), eq(new BigDecimal("-0.5")), any(), any(), eq(TENANT));
    }

    @Test
    void theS2sOverload_isNotACustomersOwnSpend_andIsUnchanged() {
        service.redeemPoints(TENANT, MERCHANT, points("0.5"));
        verify(transactions).save(any());
    }
}

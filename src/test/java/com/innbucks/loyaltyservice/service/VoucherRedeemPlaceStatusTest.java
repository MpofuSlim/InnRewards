package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.VoucherCodeGuessException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A voucher redeem at a switched-off merchant or shop (owner decision,
 * 2026-12-14): refused with the till checkout's own {@code MERCHANT_INACTIVE} /
 * {@code SHOP_INACTIVE}, nothing spent, no fraud evidence written and never a
 * counted guess, so the redeem agrees with the Super app's "where can I spend
 * this?" list. An open place is unchanged.
 */
class VoucherRedeemPlaceStatusTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID OTHER_MERCHANT = UUID.randomUUID();
    private static final UUID SHOP = UUID.randomUUID();
    private static final String HOLDER_PHONE = "+263786546765";
    private static final String VOUCHER_SECRET = "change-me-voucher-secret-change-me-voucher-secret";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
    private final LoyaltyUserRepository users = mock(LoyaltyUserRepository.class);
    private final UserService userService = mock(UserService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final ShopRepository shops = mock(ShopRepository.class);
    private final FraudService fraud = mock(FraudService.class);
    private final LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final CryptoSigner signer = new CryptoSigner(VOUCHER_SECRET);

    private VoucherService service;

    @BeforeEach
    void setUp() {
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class), redemptions,
                merchants, merchantAuthz,
                new SupportedCurrencies("USD", "USD"),
                mock(LoyaltyRuleRepository.class), users, userService,
                mock(NotificationGateway.class), fraud, metrics,
                mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null),
                new ExchangeRateService(mock(ExchangeRateRepository.class),
                        new SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
                events);
        service.setShops(shops);
        when(metrics.redemptionLatency()).thenReturn(mock(io.micrometer.core.instrument.Timer.class));
        when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(merchant(MERCHANT, Merchant.Status.ACTIVE));
        // Like the real one: refuses a staff caller that does not administer it.
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenAnswer(inv -> {
            if (CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")
                    || MERCHANT.equals(CallerDetails.currentMerchantId())) {
                return merchant(MERCHANT, Merchant.Status.ACTIVE);
            }
            throw LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "You can only act on merchants you administer.");
        });
        when(redemptions.save(any())).thenAnswer(inv -> {
            VoucherRedemption r = inv.getArgument(0);
            r.setRedeemedAt(Instant.now());
            return r;
        });
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static Merchant merchant(UUID id, Merchant.Status status) {
        Merchant m = new Merchant();
        m.setId(id);
        m.setTenantId(TENANT);
        m.setStatus(status);
        return m;
    }

    private void merchantIs(Merchant.Status status) {
        when(merchants.findInTenant(TENANT, MERCHANT)).thenReturn(Optional.of(merchant(MERCHANT, status)));
    }

    private void shopIs(Shop.Status status) {
        Shop s = new Shop();
        s.setId(SHOP);
        s.setTenantId(TENANT);
        s.setMerchantId(MERCHANT);
        s.setStatus(status);
        when(shops.findById(SHOP)).thenReturn(Optional.of(s));
    }

    private Voucher voucher(UUID issuer) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(issuer);
        v.setStatus(Voucher.Status.ISSUED);
        v.setUsesRemaining(1);
        v.setValue(new BigDecimal("5.00"));
        v.setRemainingBalance(new BigDecimal("5.00"));
        v.setCurrency("USD");
        v.setAssigneePhone(HOLDER_PHONE);
        String code = "ABCD2345EFGH";
        v.setCode(code);
        v.setSignature(signer.sign(TENANT + ":-:" + code));
        when(vouchers.lockByCode(code)).thenReturn(Optional.of(v));
        return v;
    }

    private static Dtos.RedeemVoucherRequest request(Voucher v) {
        return new Dtos.RedeemVoucherRequest(MERCHANT, v.getCode(), null, "WESTGATE", "device-1", "10.0.0.1");
    }

    private static void as(String role, UUID merchantClaim, UUID shopClaim, String phone) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(merchantClaim, shopClaim, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private void assertRefused(Voucher v, String code, String message) {
        assertThatThrownBy(() -> service.redeem(TENANT, MERCHANT, request(v)))
                .isInstanceOf(LoyaltyException.class)
                .isNotInstanceOf(VoucherCodeGuessException.class)
                .satisfies(e -> {
                    LoyaltyException le = (LoyaltyException) e;
                    assertThat(le.getStatus().value()).isEqualTo(400);
                    assertThat(le.getCode()).isEqualTo(code);
                    assertThat(le.getMessage()).isEqualTo(message);
                });
        assertThat(v.getRemainingBalance()).as("nothing spent").isEqualByComparingTo("5.00");
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.ISSUED);
        verify(redemptions, never()).save(any());
        verifyNoInteractions(fraud);
        verifyNoInteractions(events);
    }

    @Test
    void onlyAnActiveMerchantOrShopTakesVouchers() {
        for (Merchant.Status s : Merchant.Status.values()) {
            assertThat(VoucherService.takesVouchers(merchant(MERCHANT, s))).isEqualTo(s == Merchant.Status.ACTIVE);
        }
        for (Shop.Status s : Shop.Status.values()) {
            Shop shop = new Shop();
            shop.setStatus(s);
            assertThat(VoucherService.takesVouchers(shop)).isEqualTo(s == Shop.Status.ACTIVE);
        }
    }

    @Test
    void theHolderInTheApp_atASwitchedOffMerchant_isRefusedMerchantInactive() {
        Voucher v = voucher(MERCHANT);
        merchantIs(Merchant.Status.INACTIVE);
        as("ROLE_CUSTOMER", null, null, HOLDER_PHONE);

        assertRefused(v, "MERCHANT_INACTIVE", "merchant is not active; no loyalty operations will run");
    }

    @Test
    void aTill_atASwitchedOffMerchant_isRefusedMerchantInactive() {
        Voucher v = voucher(MERCHANT);
        merchantIs(Merchant.Status.INACTIVE);
        as("ROLE_SHOP_USER", MERCHANT, null, null);

        assertRefused(v, "MERCHANT_INACTIVE", "merchant is not active; no loyalty operations will run");
    }

    @Test
    void aTillOfASwitchedOffShop_isRefusedShopInactive_evenAtAnOpenMerchant() {
        Voucher v = voucher(MERCHANT);
        merchantIs(Merchant.Status.ACTIVE);
        shopIs(Shop.Status.INACTIVE);
        as("ROLE_SHOP_USER", MERCHANT, SHOP, null);

        assertRefused(v, "SHOP_INACTIVE", "This shop isn't accepting purchases right now.");
    }

    @Test
    void aSwitchedOffMerchant_isSaidBeforeWrongMerchant_andIsNotFraudEvidence() {
        // Another merchant's voucher at a switched-off merchant: the till learns
        // its merchant is off, not that the voucher belongs elsewhere (which
        // WRONG_MERCHANT would record as fraud evidence).
        Voucher v = voucher(OTHER_MERCHANT);
        merchantIs(Merchant.Status.INACTIVE);
        as("ROLE_SHOP_USER", MERCHANT, null, null);

        assertRefused(v, "MERCHANT_INACTIVE", "merchant is not active; no loyalty operations will run");
    }

    @Test
    void staffWhoDoNotAdministerTheMerchant_learnNothingAboutItsState() {
        Voucher v = voucher(MERCHANT);
        merchantIs(Merchant.Status.INACTIVE);
        as("ROLE_MERCHANT_ADMIN", null, null, null);

        assertThatThrownBy(() -> service.redeem(TENANT, MERCHANT, request(v)))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("NOT_MERCHANT_OWNER"));
        assertThat(v.getRemainingBalance()).isEqualByComparingTo("5.00");
    }

    @Test
    void anOpenMerchantAndShop_redeemAsBefore() {
        Voucher v = voucher(MERCHANT);
        merchantIs(Merchant.Status.ACTIVE);
        shopIs(Shop.Status.ACTIVE);
        as("ROLE_SHOP_USER", MERCHANT, SHOP, null);

        Dtos.RedemptionResponse r = service.redeem(TENANT, MERCHANT, request(v));

        assertThat(r.status()).isEqualTo(Voucher.Status.REDEEMED.name());
        assertThat(r.value()).isEqualByComparingTo("5.00");
    }

    @Test
    void anUnknownMerchant_keepsItsOldAnswer() {
        // findInTenant answers empty: the status check stays out of the way and
        // the existing refusal (here WRONG_MERCHANT) is unchanged.
        Voucher v = voucher(OTHER_MERCHANT);
        as("ROLE_SUPER_ADMIN", null, null, null);

        assertThatThrownBy(() -> service.redeem(TENANT, MERCHANT, request(v)))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WRONG_MERCHANT"));
    }
}

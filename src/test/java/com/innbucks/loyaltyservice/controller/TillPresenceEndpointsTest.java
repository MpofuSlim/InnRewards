package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.EligibilityDeferral;
import com.innbucks.loyaltyservice.service.OnDemandEligibilityCheck;
import com.innbucks.loyaltyservice.service.PresenceCodeService;
import com.innbucks.loyaltyservice.service.RedemptionService;
import com.innbucks.loyaltyservice.service.ShopCheckoutService;
import com.innbucks.loyaltyservice.service.ShopService;
import com.innbucks.loyaltyservice.service.TillBalanceService;
import com.innbucks.loyaltyservice.service.TillPresence;
import com.innbucks.loyaltyservice.service.TillReversalGuard;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.TransferService;
import com.innbucks.loyaltyservice.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The till endpoints and the Super app's issue endpoint with a presence code
 * (2026-12-09), called directly with mocked collaborators: the code resolves
 * to the phone server-side AFTER the shop checks, the resolved phone is what
 * every later step sees, a spend is finished spent or released, and the phone
 * form is served exactly as before (counted, refused only when the switch is on).
 */
class TillPresenceEndpointsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID OTHER_MERCHANT = UUID.randomUUID();
    private static final UUID SHOP = UUID.randomUUID();
    private static final UUID OTHER_SHOP = UUID.randomUUID();
    private static final String TYPED = "+263771111111";
    private static final String PRESENT = "+263772222222";
    private static final String CODE = "IBPC1.q2Vx0bT7kH4mN9pR1sW3yA";

    private final ShopService shops = mock(ShopService.class);
    private final TenantContext tenantContext = mock(TenantContext.class);
    private final ShopCheckoutService checkout = mock(ShopCheckoutService.class);
    private final TillBalanceService tillBalance = mock(TillBalanceService.class);
    private final GuestCheckoutNotifier notifier = mock(GuestCheckoutNotifier.class);
    private final TillPresence presence = mock(TillPresence.class);
    private final RedemptionService redemptions = mock(RedemptionService.class);
    private final MerchantAuthz merchantAuthz = new MerchantAuthz(mock(MerchantRepository.class),
            mock(ShopRepository.class));
    private final EligibilityDeferral deferral =
            new EligibilityDeferral(mock(OnDemandEligibilityCheck.class), mock(UserService.class));

    private final ShopController shopController = new ShopController(shops, tenantContext, checkout, notifier,
            deferral, tillBalance, merchantAuthz, presence);
    private final TransactionController txController = new TransactionController(mock(TransactionService.class),
            mock(TransferService.class), redemptions, tenantContext, mock(UserService.class), merchantAuthz,
            deferral, mock(TillReversalGuard.class), presence);

    private TillPresence.Claim claim;

    @BeforeEach
    void seed() {
        when(tenantContext.requireTenantId()).thenReturn(TENANT);
        when(shops.get(TENANT, SHOP)).thenReturn(shop(SHOP, MERCHANT));
        when(shops.get(TENANT, OTHER_SHOP)).thenReturn(shop(OTHER_SHOP, OTHER_MERCHANT));
        claim = new TillPresence.Claim(PRESENT, false, "loyalty:presence:c:x", "till-ref", "tok", true);
        when(presence.claimForSpend(any(), anyString(), any(), any())).thenReturn(claim);
        when(presence.lookup(any(), anyString(), any())).thenReturn(PRESENT);
        when(checkout.tillCheckout(any(), any(), anyString(), any(), any(), any(), any(), anyString()))
                .thenAnswer(inv -> new ShopCheckoutService.TillResult(new ShopCheckoutService.Result(
                        SHOP, MERCHANT, TENANT, UUID.randomUUID(), new BigDecimal("10.00"), BigDecimal.ZERO,
                        new BigDecimal("10"), new BigDecimal("10"), UUID.randomUUID(), null),
                        BigDecimal.ZERO, "USD", false));
        when(redemptions.redeemPointsIdempotent(any(), any(), any(), anyBoolean()))
                .thenReturn(new RedemptionService.RedemptionResult(UUID.randomUUID(), new BigDecimal("400")));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------------ balance lookup

    @Test
    void balanceLookup_withACode_looksUpThePhoneItResolvesTo_neverATypedOne() {
        asCashier();
        shopController.balanceLookup(SHOP, new Dtos.TillBalanceRequest(null, CODE));

        verify(presence).lookup(eq(TENANT), eq(CODE), eq(TillPresence.shop(SHOP)));
        verify(tillBalance).lookup(TENANT, MERCHANT, PRESENT);
        verify(presence, never()).phoneForm(anyString());
    }

    @Test
    void balanceLookup_byPhone_isServedAsBefore_andCounted() {
        asCashier();
        shopController.balanceLookup(SHOP, new Dtos.TillBalanceRequest(TYPED));

        verify(tillBalance).lookup(TENANT, MERCHANT, TYPED);
        verify(presence).phoneForm(LoyaltyMetrics.TILL_BALANCE_LOOKUP);
        verify(presence, never()).lookup(any(), anyString(), any());
    }

    @Test
    void balanceLookup_withThePhoneAndACode_isRefused_beforeAnyCodeIsTouched() {
        asCashier();
        assertCode(HttpStatus.BAD_REQUEST, "RECIPIENT_REQUIRED",
                () -> shopController.balanceLookup(SHOP, new Dtos.TillBalanceRequest(TYPED, CODE)));
        verify(presence, never()).lookup(any(), anyString(), any());
        verifyNoInteractions(tillBalance);
    }

    @Test
    void balanceLookup_atAnotherMerchantsShop_isRefused_beforeTheCodeIsResolved() {
        asCashier();
        assertCode(HttpStatus.FORBIDDEN, "SHOP_NOT_OWNED",
                () -> shopController.balanceLookup(OTHER_SHOP, new Dtos.TillBalanceRequest(null, CODE)));
        verifyNoInteractions(presence, tillBalance);
    }

    @Test
    void balanceLookup_byPhone_whenPresenceIsRequired_readsNothing() {
        asCashier();
        doThrow(LoyaltyException.badRequest("PRESENCE_CODE_REQUIRED", "x"))
                .when(presence).phoneForm(LoyaltyMetrics.TILL_BALANCE_LOOKUP);
        assertCode(HttpStatus.BAD_REQUEST, "PRESENCE_CODE_REQUIRED",
                () -> shopController.balanceLookup(SHOP, new Dtos.TillBalanceRequest(TYPED)));
        verifyNoInteractions(tillBalance);
    }

    // ------------------------------------------------------------------ guest checkout

    @Test
    void checkout_withACode_chargesThePresentCustomer_thenUsesTheCodeUp() {
        asCashier();
        var res = shopController.guestCheckout(SHOP, new Dtos.GuestShopCheckoutRequest(null,
                new BigDecimal("7.00"), new BigDecimal("5.00"), null, null, "POS-0042", CODE));

        assertThat(res.getStatusCode().value()).isEqualTo(201);
        var order = inOrder(presence, checkout);
        order.verify(presence).claimForSpend(eq(TENANT), eq(CODE), eq(TillPresence.shop(SHOP)), eq("POS-0042"));
        order.verify(checkout).tillCheckout(eq(TENANT), eq(SHOP), eq(PRESENT), any(), any(), any(), any(),
                eq("POS-0042"));
        order.verify(presence).spent(claim);
        verify(presence, never()).release(any());
        verify(notifier).notifyPointsEarned(any(), anyString(), eq(PRESENT), any(), any());
    }

    @Test
    void checkout_withACode_andNoReference_claimsWithNoReference() {
        asCashier();
        shopController.guestCheckout(SHOP, new Dtos.GuestShopCheckoutRequest(null,
                new BigDecimal("7.00"), null, null, null, null, "482913"));
        verify(presence).claimForSpend(eq(TENANT), eq("482913"), any(), isNull());
    }

    @Test
    void aRefusedCheckout_givesTheCodeBack() {
        asCashier();
        when(checkout.tillCheckout(any(), any(), anyString(), any(), any(), any(), any(), anyString()))
                .thenThrow(LoyaltyException.badRequest("INSUFFICIENT_FUNDS", "no"));
        assertCode(HttpStatus.BAD_REQUEST, "INSUFFICIENT_FUNDS",
                () -> shopController.guestCheckout(SHOP, new Dtos.GuestShopCheckoutRequest(null,
                        null, new BigDecimal("5.00"), null, null, "POS-1", CODE)));
        verify(presence).release(claim);
        verify(presence, never()).spent(any());
        verifyNoInteractions(notifier);
    }

    @Test
    void checkout_byPhone_isServedAsBefore_andOnlyAPointsPartIsCounted() {
        asCashier();
        shopController.guestCheckout(SHOP, new Dtos.GuestShopCheckoutRequest(TYPED, new BigDecimal("10.00")));
        verify(presence, never()).phoneForm(anyString());
        verify(checkout).tillCheckout(eq(TENANT), eq(SHOP), eq(TYPED), any(), isNull(), isNull(), isNull(),
                anyString());

        shopController.guestCheckout(SHOP, new Dtos.GuestShopCheckoutRequest(TYPED, null,
                new BigDecimal("5.00"), null, null, "POS-2"));
        verify(presence).phoneForm(LoyaltyMetrics.TILL_GUEST_CHECKOUT);
        verify(presence, never()).claimForSpend(any(), anyString(), any(), any());
        verify(presence, org.mockito.Mockito.times(2)).spent(isNull());
    }

    @Test
    void checkout_withThePhoneAndACode_isRefused() {
        asCashier();
        assertCode(HttpStatus.BAD_REQUEST, "RECIPIENT_REQUIRED",
                () -> shopController.guestCheckout(SHOP, new Dtos.GuestShopCheckoutRequest(TYPED,
                        new BigDecimal("10.00"), null, null, null, null, CODE)));
        verifyNoInteractions(checkout);
    }

    // ------------------------------------------------------------------ points burn

    @Test
    void burn_withACode_burnsThePresentCustomersPoints_byPhone_thenUsesTheCodeUp() {
        asCashier();
        txController.redeem(new Dtos.RedemptionRequest(null, null, null, null, "POS-7", new BigDecimal("5.00"),
                null, null, CODE));

        verify(presence).claimForSpend(eq(TENANT), eq(CODE), eq(TillPresence.shop(SHOP)), eq("POS-7"));
        ArgumentCaptor<Dtos.RedemptionRequest> sent = ArgumentCaptor.forClass(Dtos.RedemptionRequest.class);
        verify(redemptions).redeemPointsIdempotent(eq(TENANT), eq(MERCHANT), sent.capture(), eq(true));
        assertThat(sent.getValue().assigneePhone()).isEqualTo(PRESENT);
        assertThat(sent.getValue().userId()).isNull();
        assertThat(sent.getValue().presenceCode()).isNull();
        assertThat(sent.getValue().reference()).isEqualTo("POS-7");
        assertThat(sent.getValue().amount()).isEqualByComparingTo("5.00");
        verify(presence).spent(claim);
    }

    @Test
    void aRefusedBurn_givesTheCodeBack() {
        asCashier();
        when(redemptions.redeemPointsIdempotent(any(), any(), any(), anyBoolean()))
                .thenThrow(LoyaltyException.forbidden("USER_PENDING", "pending"));
        assertCode(HttpStatus.FORBIDDEN, "USER_PENDING", () -> txController.redeem(new Dtos.RedemptionRequest(
                null, null, null, null, "POS-8", new BigDecimal("5.00"), null, null, CODE)));
        verify(presence).release(claim);
        verify(presence, never()).spent(claim);
    }

    @Test
    void burn_withACodeAndAnAccount_isRefused() {
        asCashier();
        assertCode(HttpStatus.BAD_REQUEST, "RECIPIENT_REQUIRED", () -> txController.redeem(
                new Dtos.RedemptionRequest(null, null, null, null, null, new BigDecimal("5"), null, TYPED, CODE)));
        assertCode(HttpStatus.BAD_REQUEST, "RECIPIENT_REQUIRED", () -> txController.redeem(
                new Dtos.RedemptionRequest(null, UUID.randomUUID(), null, null, null, new BigDecimal("5"), null,
                        null, CODE)));
        verifyNoInteractions(redemptions);
    }

    @Test
    void aTillsBurnByPhone_isCounted_andACustomersOwnBurnIsNot() {
        asCashier();
        Dtos.RedemptionRequest byPhone = new Dtos.RedemptionRequest(null, null, null, null, null,
                new BigDecimal("5"), null, TYPED);
        txController.redeem(byPhone);
        verify(presence).phoneForm(LoyaltyMetrics.TILL_REDEEM);
        verify(redemptions).redeemPointsIdempotent(TENANT, MERCHANT, byPhone, true);

        as(null, null, TYPED, "ROLE_CUSTOMER");
        txController.redeem(new Dtos.RedemptionRequest(MERCHANT, null, null, null, null, new BigDecimal("5"),
                null, TYPED));
        verify(presence).phoneForm(anyString()); // still the one call
    }

    @Test
    void aTillsBurnByPhone_whenPresenceIsRequired_burnsNothing() {
        asCashier();
        doThrow(LoyaltyException.badRequest("PRESENCE_CODE_REQUIRED", "x"))
                .when(presence).phoneForm(LoyaltyMetrics.TILL_REDEEM);
        assertCode(HttpStatus.BAD_REQUEST, "PRESENCE_CODE_REQUIRED", () -> txController.redeem(
                new Dtos.RedemptionRequest(null, UUID.randomUUID(), null, null, null, new BigDecimal("5"), null,
                        null)));
        verifyNoInteractions(redemptions);
    }

    // ------------------------------------------------------------------ Super app issue

    @Test
    void theSuperApp_getsACodeForTheProvenPhone_neverCached() {
        PresenceCodeService codes = mock(PresenceCodeService.class);
        when(presence.codes()).thenReturn(codes);
        when(codes.issue(PRESENT, null)).thenReturn(new PresenceCodeService.Issued(CODE, "482913",
                Instant.parse("2026-12-09T10:02:00Z"), 120));
        MePresenceCodeController me = new MePresenceCodeController(presence, tenantContext);
        as(null, null, PRESENT, "ROLE_CUSTOMER");

        var res = me.issue();

        assertThat(res.getStatusCode().value()).isEqualTo(201);
        assertThat(res.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(res.getBody().getData().qrPayload()).isEqualTo(CODE);
        assertThat(res.getBody().getData().code()).isEqualTo("482913");
        assertThat(res.getBody().getData().ttlSeconds()).isEqualTo(120);
        assertThat(res.getBody().getData().toString()).doesNotContain("482913").doesNotContain(CODE);
        verify(presence).issued();
    }

    @Test
    void aStaffToken_carryingAPhone_getsNoCode() {
        PresenceCodeService codes = mock(PresenceCodeService.class);
        when(presence.codes()).thenReturn(codes);
        MePresenceCodeController me = new MePresenceCodeController(presence, tenantContext);
        as(MERCHANT, SHOP, PRESENT, "ROLE_SHOP_USER");

        assertCode(HttpStatus.BAD_REQUEST, "NO_PHONE_CLAIM", me::issue);
        verifyNoInteractions(codes);
    }

    // ------------------------------------------------------------------ fixtures

    private static Dtos.ShopResponse shop(UUID id, UUID merchantId) {
        return new Dtos.ShopResponse(id, TENANT, merchantId, "Outlet", "addr", Shop.Status.ACTIVE, Instant.now());
    }

    private static void asCashier() {
        as(MERCHANT, SHOP, null, "ROLE_SHOP_USER");
    }

    private static void as(UUID merchantId, UUID shopId, String phone, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken(phone != null ? phone : "caller@test.local", null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(merchantId, shopId, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void assertCode(HttpStatus status, String code, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LoyaltyException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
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
import com.innbucks.loyaltyservice.service.ShopCheckoutService;
import com.innbucks.loyaltyservice.service.ShopService;
import com.innbucks.loyaltyservice.service.TillBalanceService;
import com.innbucks.loyaltyservice.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * FC-93: which callers may use a shop at the till — the guest checkout and the
 * balance lookup, which take the shop from the URL.
 *
 * <p>A tenant can hold merchants of several businesses. The shop was loaded in
 * the caller's tenant and then only pinned for a token that names a merchant or
 * a shop, so a MERCHANT_ADMIN (which acts for its organization and carries
 * neither) could read another business's customers' balances and credit points
 * that business is invoiced for. A cash-only checkout never reached the burn's
 * merchant check. Now a caller with no merchant and no shop on its token must
 * administer the shop's merchant ({@link MerchantAuthz}), before any customer is
 * read or written.
 *
 * <p>The REAL {@link MerchantAuthz} over mocked repositories; the controller is
 * called directly with a hand-built security context.
 */
class TillShopMerchantScopeTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID ORG_A = UUID.randomUUID();
    private static final UUID ORG_B = UUID.randomUUID();
    private static final UUID MERCHANT_A = UUID.randomUUID();
    private static final UUID MERCHANT_A2 = UUID.randomUUID();
    private static final UUID MERCHANT_B = UUID.randomUUID();
    private static final UUID UNOWNED_MERCHANT = UUID.randomUUID();
    private static final UUID SHOP_A = UUID.randomUUID();
    private static final UUID SHOP_A_SIBLING = UUID.randomUUID();
    private static final UUID SHOP_A2 = UUID.randomUUID();
    private static final UUID SHOP_B = UUID.randomUUID();
    private static final UUID SHOP_UNOWNED = UUID.randomUUID();
    private static final String PHONE = "+263771234567";

    private final ShopService shops = mock(ShopService.class);
    private final TenantContext tenantContext = mock(TenantContext.class);
    private final ShopCheckoutService checkout = mock(ShopCheckoutService.class);
    private final TillBalanceService tillBalance = mock(TillBalanceService.class);
    private final MerchantRepository merchants = mock(MerchantRepository.class);
    private final MerchantAuthz merchantAuthz = new MerchantAuthz(merchants, mock(ShopRepository.class));
    private final ShopController controller = new ShopController(shops, tenantContext, checkout,
            mock(GuestCheckoutNotifier.class),
            new EligibilityDeferral(mock(OnDemandEligibilityCheck.class), mock(UserService.class)),
            tillBalance, merchantAuthz);

    @BeforeEach
    void seed() {
        when(tenantContext.requireTenantId()).thenReturn(TENANT);
        merchant(MERCHANT_A, ORG_A);
        merchant(MERCHANT_A2, ORG_A);
        merchant(MERCHANT_B, ORG_B);
        merchant(UNOWNED_MERCHANT, null);
        shop(SHOP_A, MERCHANT_A);
        shop(SHOP_A_SIBLING, MERCHANT_A);
        shop(SHOP_A2, MERCHANT_A2);
        shop(SHOP_B, MERCHANT_B);
        shop(SHOP_UNOWNED, UNOWNED_MERCHANT);
        when(checkout.tillCheckout(any(), any(), anyString(), any(), any(), any(), any(), anyString()))
                .thenAnswer(inv -> new ShopCheckoutService.TillResult(new ShopCheckoutService.Result(
                        inv.getArgument(1), MERCHANT_A, TENANT, UUID.randomUUID(), new BigDecimal("10.00"),
                        BigDecimal.ZERO, new BigDecimal("10"), new BigDecimal("10"), UUID.randomUUID(), null),
                        BigDecimal.ZERO, "USD", false));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ---- MERCHANT_ADMIN: only its own organization's merchants' shops ------

    @Test
    void aMerchantAdmin_isRefusedAtAnotherBusinesssShop_onBothTillCalls_beforeAnyCustomerIsTouched() {
        asMerchantAdmin(ORG_A);

        assertNotMerchantOwner(() -> controller.balanceLookup(SHOP_B, new Dtos.TillBalanceRequest(PHONE)));
        assertNotMerchantOwner(() -> controller.guestCheckout(SHOP_B, cashOnly()));

        verifyNoInteractions(tillBalance, checkout);
    }

    @Test
    void aMerchantAdmin_usesItsOwnShops_includingEveryBrandItsBusinessRuns() {
        asMerchantAdmin(ORG_A);

        controller.balanceLookup(SHOP_A, new Dtos.TillBalanceRequest(PHONE));
        controller.balanceLookup(SHOP_A2, new Dtos.TillBalanceRequest(PHONE));
        assertThat(controller.guestCheckout(SHOP_A, cashOnly()).getStatusCode().value()).isEqualTo(201);
        assertThat(controller.guestCheckout(SHOP_A2, cashOnly()).getStatusCode().value()).isEqualTo(201);

        verify(tillBalance).lookup(TENANT, MERCHANT_A, PHONE);
        verify(tillBalance).lookup(TENANT, MERCHANT_A2, PHONE);
        verify(checkout).tillCheckout(eq(TENANT), eq(SHOP_A), eq(PHONE), any(), any(), any(), any(), anyString());
        verify(checkout).tillCheckout(eq(TENANT), eq(SHOP_A2), eq(PHONE), any(), any(), any(), any(), anyString());
    }

    @Test
    void aMerchantAdmin_isRefusedAtAShopOfAMerchantNobodyOwns() {
        // MerchantAuthz's fail-closed rule: an unstamped merchant is SUPER_ADMIN's.
        asMerchantAdmin(ORG_A);
        assertNotMerchantOwner(() -> controller.balanceLookup(SHOP_UNOWNED, new Dtos.TillBalanceRequest(PHONE)));
        assertNotMerchantOwner(() -> controller.guestCheckout(SHOP_UNOWNED, cashOnly()));
        verifyNoInteractions(tillBalance, checkout);
    }

    @Test
    void aTokenWithNeitherMerchantNorShopNorOrganization_isRefusedEverywhere() {
        // A merchant admin whose session acts for no loyalty organization, and a
        // shop-staff account whose row carries no loyalty merchant or shop: both
        // used to reach every shop of the tenant.
        for (String role : new String[] {"ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER"}) {
            as(null, null, null, role);
            assertNotMerchantOwner(() -> controller.balanceLookup(SHOP_A, new Dtos.TillBalanceRequest(PHONE)));
            assertNotMerchantOwner(() -> controller.guestCheckout(SHOP_A, cashOnly()));
        }
        verifyNoInteractions(tillBalance, checkout);
    }

    // ---- SUPER_ADMIN: any shop in the tenant ------------------------------

    @Test
    void aSuperAdmin_usesAnyShopInTheTenant() {
        as(null, null, null, "ROLE_SUPER_ADMIN");
        for (UUID shop : new UUID[] {SHOP_A, SHOP_B, SHOP_UNOWNED}) {
            controller.balanceLookup(shop, new Dtos.TillBalanceRequest(PHONE));
            controller.guestCheckout(shop, cashOnly());
        }
        verify(tillBalance).lookup(TENANT, MERCHANT_B, PHONE);
        verify(checkout).tillCheckout(eq(TENANT), eq(SHOP_B), eq(PHONE), any(), any(), any(), any(), anyString());
    }

    // ---- tokens that name a merchant or a shop: today's checks, unchanged ---

    @Test
    void aMerchantKey_isRefusedAtAnotherMerchantsShop_withTheGuidesCode() {
        // A merchant-wide POS key: SHOP_USER, the key's merchant, no shop.
        as(MERCHANT_A, null, null, "ROLE_SHOP_USER");
        assertCode("SHOP_NOT_OWNED", () -> controller.balanceLookup(SHOP_B, new Dtos.TillBalanceRequest(PHONE)));
        assertCode("SHOP_NOT_OWNED", () -> controller.guestCheckout(SHOP_B, cashOnly()));
        verifyNoInteractions(tillBalance, checkout);
    }

    @Test
    void aMerchantKey_usesEveryShopOfItsMerchant_withNoOwnershipLookup() {
        as(MERCHANT_A, null, null, "ROLE_SHOP_USER");
        controller.balanceLookup(SHOP_A, new Dtos.TillBalanceRequest(PHONE));
        controller.guestCheckout(SHOP_A, cashOnly());
        verify(tillBalance).lookup(TENANT, MERCHANT_A, PHONE);
        // The pin decides; MerchantAuthz is not consulted for a merchant-scoped token.
        verify(merchants, never()).findById(any());
    }

    @Test
    void aStoreKeyOrCashier_staysPinnedToItsOutlet() {
        as(MERCHANT_A, SHOP_A, null, "ROLE_SHOP_USER");
        assertCode("NOT_SHOP_MEMBER",
                () -> controller.balanceLookup(SHOP_A_SIBLING, new Dtos.TillBalanceRequest(PHONE)));
        assertCode("SHOP_NOT_OWNED", () -> controller.balanceLookup(SHOP_B, new Dtos.TillBalanceRequest(PHONE)));
        controller.balanceLookup(SHOP_A, new Dtos.TillBalanceRequest(PHONE));
        verify(tillBalance).lookup(TENANT, MERCHANT_A, PHONE);
        verify(merchants, never()).findById(any());
    }

    @Test
    void aPromotedShopAdmin_keepsItsPin_evenWithItsOrganizationsHat() {
        // A SHOP_ADMIN its own organization promoted: the pin wins, as in MerchantAuthz.
        as(MERCHANT_A, SHOP_A, ORG_A, "ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN");
        assertCode("SHOP_NOT_OWNED", () -> controller.guestCheckout(SHOP_B, cashOnly()));
        assertCode("NOT_SHOP_MEMBER", () -> controller.guestCheckout(SHOP_A_SIBLING, cashOnly()));
    }

    // ---- fixtures ----------------------------------------------------------

    private void merchant(UUID id, UUID organization) {
        Merchant m = new Merchant();
        m.setId(id);
        m.setTenantId(TENANT);
        m.setOrganizationId(organization);
        when(merchants.findById(id)).thenReturn(Optional.of(m));
    }

    private void shop(UUID id, UUID merchantId) {
        when(shops.get(TENANT, id)).thenReturn(new Dtos.ShopResponse(id, TENANT, merchantId, "Outlet " + id,
                "addr", Shop.Status.ACTIVE, Instant.now()));
    }

    private static Dtos.GuestShopCheckoutRequest cashOnly() {
        return new Dtos.GuestShopCheckoutRequest(PHONE, new BigDecimal("10.00"));
    }

    private static void asMerchantAdmin(UUID organization) {
        as(null, null, organization, "ROLE_MERCHANT_ADMIN");
    }

    private static void as(UUID merchantId, UUID shopId, UUID organization, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(merchantId, shopId, null, UUID.randomUUID(), organization));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void assertNotMerchantOwner(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertCode("NOT_MERCHANT_OWNER", call);
    }

    private static void assertCode(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(LoyaltyException.class, e -> {
            assertThat(e.getCode()).isEqualTo(code);
            assertThat(e.getStatus().value()).isEqualTo(403);
        });
    }
}

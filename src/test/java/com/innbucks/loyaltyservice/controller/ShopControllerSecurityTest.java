package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.service.ShopCheckoutService;
import com.innbucks.loyaltyservice.service.ShopService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Security surface tests for ShopController. Shops are the per-outlet bucket
 * staff get scoped to via SHOP_ADMIN / SHOP_USER roles, so the role + tenant
 * boundaries here decide who can onboard which staff in user-service later.
 */
class ShopControllerSecurityTest extends ControllerSecurityTestBase {

    @MockitoBean ShopService shopService;
    @MockitoBean ShopCheckoutService shopCheckoutService;
    @Autowired MerchantRepository merchantRepository;

    private static final String VALID_SHOP_BODY = """
            {"merchantId":"b4c0d2e3-2345-6789-abcd-ef0123456789","name":"Avondale"}
            """;

    // SHOP_ADMIN/SHOP_USER carry merchantId in the JWT, so the guest-checkout
    // body never needs one — just the walk-in customer's phone + the cash paid.
    private static final String VALID_GUEST_BODY = """
            {"phoneNumber":"+263771234567","cashAmount":10.00}
            """;

    @Test
    void post_shop_without_token_returns_401() throws Exception {
        mockMvc.perform(post("/loyalty/shops")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_SHOP_BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void get_shops_without_token_returns_401() throws Exception {
        mockMvc.perform(get("/loyalty/shops"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void get_shop_by_id_without_token_returns_401() throws Exception {
        mockMvc.perform(get("/loyalty/shops/{id}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void get_shops_with_malformed_token_returns_401() throws Exception {
        mockMvc.perform(get("/loyalty/shops")
                        .header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void customer_cannot_create_shop() throws Exception {
        String customerToken = jwt("customer@test.local", "CUSTOMER");
        mockMvc.perform(post("/loyalty/shops")
                        .header("Authorization", bearer(customerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_SHOP_BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    void customer_cannot_update_shop() throws Exception {
        String customerToken = jwt("customer@test.local", "CUSTOMER");
        mockMvc.perform(put("/loyalty/shops/{id}", UUID.randomUUID())
                        .header("Authorization", bearer(customerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_SHOP_BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    void customer_cannot_activate_shop() throws Exception {
        String customerToken = jwt("customer@test.local", "CUSTOMER");
        mockMvc.perform(post("/loyalty/shops/{id}/activate", UUID.randomUUID())
                        .header("Authorization", bearer(customerToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void admin_without_tenant_header_returns_400() throws Exception {
        String admin = jwt("admin@test.local", "MERCHANT_ADMIN");
        mockMvc.perform(get("/loyalty/shops")
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void admin_who_is_not_member_of_tenant_returns_403() throws Exception {
        UUID otherTenant = newTenant("shop-cross");
        String stranger = jwt("stranger@test.local", "MERCHANT_ADMIN");
        mockMvc.perform(get("/loyalty/shops")
                        .header("Authorization", bearer(stranger))
                        .header("X-Tenant-Id", otherTenant.toString()))
                .andExpect(status().isForbidden());
    }

    // --- A cashier reads their own shop --------------------------------------------
    // SHOP_USER can list shops and read one by id; ShopService scopes both to the
    // shop on the token (ShopCallerScopeTest), so the till gets its own outlet's
    // name without a picker.

    @Test
    void shop_user_can_list_shops() throws Exception {
        UUID tenantId = newTenant("shop-list-cashier");
        joinTenant(tenantId, "cashier@test.local");
        UUID merchantId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        when(shopService.list(any(), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(
                        new Dtos.ShopResponse(shopId, tenantId, merchantId, "Pizza Inn Avondale", "addr",
                                Shop.Status.ACTIVE, Instant.now())),
                        org.springframework.data.domain.Pageable.unpaged(), 1));

        String cashier = TestJwtFactory.shopUser("cashier@test.local", merchantId, shopId, jwtSecret);
        mockMvc.perform(get("/loyalty/shops")
                        .header("Authorization", bearer(cashier))
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].id").value(shopId.toString()));
    }

    @Test
    void shop_user_can_read_their_shop_by_id_through_the_scoped_read() throws Exception {
        UUID tenantId = newTenant("shop-get-cashier");
        joinTenant(tenantId, "cashier@test.local");
        UUID merchantId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        when(shopService.getForCaller(any(), eq(shopId)))
                .thenReturn(new Dtos.ShopResponse(shopId, tenantId, merchantId, "Pizza Inn Avondale", "addr",
                        Shop.Status.ACTIVE, Instant.now()));

        String cashier = TestJwtFactory.shopUser("cashier@test.local", merchantId, shopId, jwtSecret);
        mockMvc.perform(get("/loyalty/shops/{id}", shopId)
                        .header("Authorization", bearer(cashier))
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Pizza Inn Avondale"));
        // The endpoint must go through the caller-scoped read, never the
        // unscoped one guest checkout uses.
        verify(shopService).getForCaller(any(), eq(shopId));
        org.mockito.Mockito.verify(shopService, org.mockito.Mockito.never()).get(any(), any());
    }

    // --- Guest checkout (earn for an unregistered customer) ---------------------

    // A04/A01: guest-checkout is merchant-authenticated again. No bearer token -> 401.
    @Test
    void guest_checkout_without_token_returns_401() throws Exception {
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_GUEST_BODY))
                .andExpect(status().isUnauthorized());
    }

    // A04/A01: a CUSTOMER is not a shop operator -> 403 (guest-checkout is limited
    // to SHOP_USER/SHOP_ADMIN/MERCHANT_ADMIN/SUPER_ADMIN).
    @Test
    void customer_cannot_guest_checkout_returns_403() throws Exception {
        String customerToken = jwt("customer@test.local", "CUSTOMER");
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", UUID.randomUUID())
                        .header("Authorization", bearer(customerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_GUEST_BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    void guest_checkout_for_shop_under_other_merchant_returns_403() throws Exception {
        // The shop belongs to a DIFFERENT merchant than the caller's JWT scope, so
        // even a fully-authenticated shopkeeper can't earn through someone else's shop.
        // (Public for anonymous callers, but the ownership guard STILL fires when a
        // merchant JWT is presented.)
        UUID tenantId = newTenant("shop-guest-cross");
        joinTenant(tenantId, "cashier@test.local");
        UUID callerMerchant = UUID.randomUUID();
        UUID otherMerchant = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();

        when(shopService.get(any(), eq(shopId)))
                .thenReturn(new Dtos.ShopResponse(shopId, tenantId, otherMerchant,
                        "Someone Else's Shop", "addr", Shop.Status.ACTIVE, Instant.now()));

        String cashier = TestJwtFactory.shopAdmin("cashier@test.local", callerMerchant, shopId, jwtSecret);
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shopId)
                        .header("Authorization", bearer(cashier))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_GUEST_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SHOP_NOT_OWNED"));
    }

    @Test
    void shop_user_guest_checkout_through_a_sibling_outlet_returns_403() throws Exception {
        // Right merchant, wrong branch: a cashier earns only through the outlet
        // their token names, where the sale is reconciled against their till.
        UUID tenantId = newTenant("shop-guest-sibling");
        joinTenant(tenantId, "cashier@test.local");
        UUID merchantId = UUID.randomUUID();
        UUID ownShop = UUID.randomUUID();
        UUID siblingShop = UUID.randomUUID();

        when(shopService.get(any(), eq(siblingShop)))
                .thenReturn(new Dtos.ShopResponse(siblingShop, tenantId, merchantId,
                        "Pizza Inn Borrowdale", "addr", Shop.Status.ACTIVE, Instant.now()));

        String cashier = TestJwtFactory.shopUser("cashier@test.local", merchantId, ownShop, jwtSecret);
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", siblingShop)
                        .header("Authorization", bearer(cashier))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_GUEST_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_SHOP_MEMBER"));
        org.mockito.Mockito.verifyNoInteractions(shopCheckoutService);
    }

    @Test
    void shop_admin_guest_checkout_earns_points_returns_201() throws Exception {
        UUID tenantId = newTenant("shop-guest-ok");
        joinTenant(tenantId, "cashier@test.local");
        UUID merchantId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        UUID loyaltyUserId = UUID.randomUUID();
        UUID purchaseTxnId = UUID.randomUUID();

        when(shopService.get(any(), eq(shopId)))
                .thenReturn(new Dtos.ShopResponse(shopId, tenantId, merchantId,
                        "Pizza Inn Avondale", "addr", Shop.Status.ACTIVE, Instant.now()));
        // Cash-only body: no points part reaches the checkout.
        when(shopCheckoutService.tillCheckout(any(), eq(shopId), eq("+263771234567"), any(), isNull(), isNull(),
                isNull(), any()))
                .thenReturn(till(new ShopCheckoutService.Result(shopId, merchantId, tenantId, loyaltyUserId,
                        new BigDecimal("10.00"), BigDecimal.ZERO, new BigDecimal("10.0000"),
                        new BigDecimal("10.0000"), purchaseTxnId, null)));

        String cashier = TestJwtFactory.shopAdmin("cashier@test.local", merchantId, shopId, jwtSecret);
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shopId)
                        .header("Authorization", bearer(cashier))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_GUEST_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.loyaltyUserId").value(loyaltyUserId.toString()))
                .andExpect(jsonPath("$.data.merchantId").value(merchantId.toString()))
                // pointsEarned is a BigDecimal -> JSON number; assert presence rather
                // than an exact numeric match to avoid Double/BigDecimal matcher flakiness.
                .andExpect(jsonPath("$.data.pointsEarned").exists());

        // With no reference in the body the backend generates one ("SHOP-" +
        // UUID) — mirrors /payments/shop-checkout.
        verify(shopCheckoutService).tillCheckout(
                eq(tenantId), eq(shopId), eq("+263771234567"), any(), isNull(), isNull(), isNull(),
                startsWith("SHOP-"));
    }

    @Test
    void a_split_payment_reaches_the_checkout_with_the_tills_reference() throws Exception {
        UUID tenantId = newTenant("shop-guest-split");
        joinTenant(tenantId, "cashier@test.local");
        UUID merchantId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        UUID burnId = UUID.randomUUID();

        when(shopService.get(any(), eq(shopId)))
                .thenReturn(new Dtos.ShopResponse(shopId, tenantId, merchantId,
                        "Pizza Inn Avondale", "addr", Shop.Status.ACTIVE, Instant.now()));
        when(shopCheckoutService.tillCheckout(any(), eq(shopId), eq("+263771234567"), any(), any(), any(),
                any(), any()))
                .thenReturn(new ShopCheckoutService.TillResult(
                        new ShopCheckoutService.Result(shopId, merchantId, tenantId, UUID.randomUUID(),
                                new BigDecimal("7.00"), new BigDecimal("500"), BigDecimal.ZERO,
                                new BigDecimal("1000"), UUID.randomUUID(), burnId),
                        new BigDecimal("5.00"), "USD", false));

        String cashier = TestJwtFactory.shopAdmin("cashier@test.local", merchantId, shopId, jwtSecret);
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shopId)
                        .header("Authorization", bearer(cashier))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"+263771234567","cashAmount":7.00,"pointsValue":5.00,
                                 "transactionType":"CARD_PAYMENT","reference":"  POS-0042-0117 "}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.pointsRedeemed").value(500))
                .andExpect(jsonPath("$.data.pointsValue").value(5.00))
                .andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.redemptionTransactionId").value(burnId.toString()))
                .andExpect(jsonPath("$.data.replayed").value(false));

        verify(shopCheckoutService).tillCheckout(eq(tenantId), eq(shopId), eq("+263771234567"),
                eq(new BigDecimal("7.00")), eq(new BigDecimal("5.00")), isNull(),
                eq(com.innbucks.loyaltyservice.entity.TransactionType.CARD_PAYMENT), eq("POS-0042-0117"));
    }

    private static ShopCheckoutService.TillResult till(ShopCheckoutService.Result r) {
        return new ShopCheckoutService.TillResult(r, BigDecimal.ZERO, "USD", false);
    }

    @Test
    void merchant_admin_guest_checkout_needs_no_body_merchant_id() throws Exception {
        // MERCHANT_ADMIN carries no merchantId claim. The merchant is taken from the
        // shop, and the caller must administer it: its organization owns the merchant
        // (FC-93), so the checkout goes through without a body merchantId.
        UUID tenantId = newTenant("shop-guest-ma");
        joinTenant(tenantId, "admin@test.local");
        UUID merchantId = merchantOf(tenantId, TestJwtFactory.DEFAULT_ORGANIZATION);
        UUID shopId = UUID.randomUUID();
        UUID loyaltyUserId = UUID.randomUUID();

        when(shopService.get(any(), eq(shopId)))
                .thenReturn(new Dtos.ShopResponse(shopId, tenantId, merchantId,
                        "Pizza Inn Westgate", "addr", Shop.Status.ACTIVE, Instant.now()));
        when(shopCheckoutService.tillCheckout(any(), eq(shopId), eq("+263771234567"), any(), any(), any(),
                any(), any()))
                .thenReturn(till(new ShopCheckoutService.Result(shopId, merchantId, tenantId, loyaltyUserId,
                        new BigDecimal("10.00"), BigDecimal.ZERO, new BigDecimal("10.0000"),
                        new BigDecimal("10.0000"), UUID.randomUUID(), null)));

        String admin = jwt("admin@test.local", "MERCHANT_ADMIN");
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shopId)
                        .header("Authorization", bearer(admin))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_GUEST_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.merchantId").value(merchantId.toString()));
    }

    // FC-93: a tenant holds merchants of several businesses. Tenant membership is
    // not enough: a merchant admin uses the till only at shops of merchants its own
    // organization owns, and is refused before any customer is read or written.
    @Test
    void merchant_admin_cannot_check_out_at_another_businesss_shop() throws Exception {
        UUID tenantId = newTenant("shop-guest-ma-other");
        joinTenant(tenantId, "admin@test.local");
        UUID otherBusinessMerchant = merchantOf(tenantId, UUID.randomUUID());
        UUID shopId = UUID.randomUUID();
        when(shopService.get(any(), eq(shopId)))
                .thenReturn(new Dtos.ShopResponse(shopId, tenantId, otherBusinessMerchant,
                        "Someone Else's Outlet", "addr", Shop.Status.ACTIVE, Instant.now()));

        String admin = jwt("admin@test.local", "MERCHANT_ADMIN");
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shopId)
                        .header("Authorization", bearer(admin))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_GUEST_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_MERCHANT_OWNER"));
        mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", shopId)
                        .header("Authorization", bearer(admin))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"+263771234567"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_MERCHANT_OWNER"));
        org.mockito.Mockito.verifyNoInteractions(shopCheckoutService);
    }

    private UUID merchantOf(UUID tenantId, UUID organizationId) {
        Merchant m = new Merchant();
        m.setTenantId(tenantId);
        m.setName("Merchant " + UUID.randomUUID());
        m.setOrganizationId(organizationId);
        return merchantRepository.save(m).getId();
    }
}

package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.RuleAdminService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.MerchantFixtures;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * FC-81: {@code ?sort=<anything>} on a paged list must never reach the
 * database as a property the entity does not have. Before the fix an unknown
 * property was a 500 with an ERROR (and a Sentry event); it is now the
 * bean-validation shape, {@code 400 "Validation failed"} with {@code data.sort},
 * on every paged endpoint, while a real property still sorts.
 */
class UnknownSortPropertyIT extends ControllerSecurityTestBase {

    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;

    @Autowired MerchantService merchantService;
    @Autowired ShopRepository shopRepository;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired TransactionService transactionService;
    @Autowired LoyaltyUserRepository loyaltyUsers;

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;
    private UUID userId;
    private String phone;

    @BeforeEach
    void seed() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "platform", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
        tenantId = newTenant("fc81-sort");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Sort Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName("Sort Cafe Samora Machel");
        shopId = shopRepository.save(shop).getId();
        ruleAdminService.createRule(tenantId, merchantId, new Dtos.RuleRequest(null, TransactionType.PURCHASE,
                BigDecimal.ONE, BigDecimal.ONE, null, null, null, null));
        phone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        transactionService.post(tenantId, merchantId,
                new Dtos.TransactionRequest(merchantId, null, phone, TransactionType.PURCHASE,
                        new BigDecimal("10"), "USD", "SEED-" + UUID.randomUUID()),
                EarnChannel.CHECKOUT_S2S);
        userId = loyaltyUsers.findByTenantIdAndPhoneNumber(tenantId, phone).orElseThrow().getId();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private record Call(String path, String token) {
    }

    /** Every paged GET that hands the caller's sort to a repository: an unknown property is a 400. */
    private List<Call> sortedLists() {
        String sa = TestJwtFactory.superAdmin(jwtSecret);
        String shopUser = TestJwtFactory.shopUser("till@test.local", merchantId, shopId, jwtSecret);
        String customer = TestJwtFactory.builder("c@test.local").role("CUSTOMER").tier(2).verified(true)
                .phoneNumber(phone).sign(jwtSecret);
        String window = "from=2020-01-01&to=2099-01-01";
        return List.of(
                new Call("/loyalty/transactions/my-shop", shopUser),
                new Call("/loyalty/reports/points/shop/" + shopId + "?" + window, shopUser),
                new Call("/loyalty/users/" + userId + "/transactions", sa),
                new Call("/loyalty/tenants", sa),
                new Call("/loyalty/invoices/merchant/" + merchantId, sa),
                new Call("/loyalty/shops", sa),
                new Call("/loyalty/rules", sa),
                new Call("/loyalty/rules/campaigns", sa),
                new Call("/loyalty/merchants", sa),
                new Call("/loyalty/vouchers?status=ISSUED", sa),
                new Call("/loyalty/reports/vouchers/operator", sa),
                new Call("/loyalty/reports/vouchers/tenant", sa),
                new Call("/loyalty/reports/vouchers/merchant/" + merchantId, sa),
                new Call("/loyalty/reports/vouchers/shop/" + shopId, sa),
                new Call("/loyalty/vouchers/users/by-phone/" + phone + "/active", sa),
                new Call("/loyalty/users/me/transactions", customer));
    }

    /** Paged GETs that never pass the sort to a query: they ignore it, as before. */
    private List<Call> listsThatIgnoreTheSort() {
        String sa = TestJwtFactory.superAdmin(jwtSecret);
        return List.of(
                new Call("/loyalty/mini-apps/manifest", sa),
                new Call("/loyalty/reports/merchants/full", sa),
                new Call("/loyalty/reports/fraud", sa));
    }

    private MvcResult get(Call call, String sort) throws Exception {
        String sep = call.path().contains("?") ? "&" : "?";
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get(call.path() + sep + "sort=" + java.net.URLEncoder.encode(sort,
                                java.nio.charset.StandardCharsets.UTF_8))
                        .header("Authorization", bearer(call.token()))
                        .header("X-Tenant-Id", tenantId.toString()))
                .andReturn();
    }

    @Test
    void anUnknownSortProperty_isA400NamingSort_onEveryPagedEndpoint() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (Call call : sortedLists()) {
            for (String sort : List.of("nope", "nope,desc", "createdAt.nope", "pg_sleep(5)", "id;drop")) {
                MvcResult r = get(call, sort);
                String body = r.getResponse().getContentAsString();
                if (r.getResponse().getStatus() != 400
                        || !body.contains("\"code\":\"400 BAD_REQUEST\"")
                        || !body.contains("\"message\":\"Validation failed\"")
                        || !body.contains("\"sort\":\"This list can't be sorted by that field.\"")) {
                    wrong.add(call.path() + " sort=" + sort + " -> " + r.getResponse().getStatus() + " " + body);
                }
            }
        }
        for (Call call : listsThatIgnoreTheSort()) {
            MvcResult r = get(call, "nope");
            if (r.getResponse().getStatus() != 200) {
                wrong.add(call.path() + " sort=nope -> " + r.getResponse().getStatus() + " "
                        + r.getResponse().getContentAsString());
            }
        }
        assertThat(wrong).as("paged endpoints that did not refuse an unknown sort").isEmpty();
    }

    @Test
    void aRealSortProperty_stillSorts() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (Call call : sortedLists()) {
            String sort = call.path().contains("/vouchers") ? "issuedAt,desc" : "createdAt,desc";
            if (call.path().startsWith("/loyalty/invoices")) {
                sort = "periodEnd,desc";
            }
            MvcResult r = get(call, sort);
            if (r.getResponse().getStatus() != 200) {
                wrong.add(call.path() + " sort=" + sort + " -> " + r.getResponse().getStatus() + " "
                        + r.getResponse().getContentAsString());
            }
        }
        assertThat(wrong).as("a real property must still sort").isEmpty();
    }

    @Test
    void sortByCode_whileCodesAreWithheld_isStillFc79sRefusal() throws Exception {
        String reader = TestJwtFactory.builder("reader@test.local").permissions(List.of("loyalty-reports:read"))
                .sign(jwtSecret);
        MvcResult r = get(new Call("/loyalty/reports/vouchers/operator", reader), "code");
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(r.getResponse().getContentAsString())
                .contains("Voucher codes are not shown to this account, so the list can't be sorted by code.");
    }
}

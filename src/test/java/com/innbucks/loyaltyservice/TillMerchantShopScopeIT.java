package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.RuleAdminService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.MerchantFixtures;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-93 end to end: real JWTs, the real security chain and services, real
 * Postgres. One tenant holds the merchants of two businesses, the way a
 * tenant can. Before the fix a MERCHANT_ADMIN of business A checked out (and
 * credited points business B is invoiced for) and read balances at business
 * B's till, because the till only checked the tenant. Now:
 * <ul>
 *   <li>A's admin is refused at B's shop on the checkout and the balance
 *       lookup ({@code 403 NOT_MERCHANT_OWNER}), and nothing is written;</li>
 *   <li>A's admin uses both of A's merchants' shops (a brand run by one
 *       business sees no difference);</li>
 *   <li>a merchant-wide POS key of A is refused at B's shop with the guide's
 *       {@code SHOP_NOT_OWNED}, as before;</li>
 *   <li>SUPER_ADMIN uses any shop in the tenant.</li>
 * </ul>
 */
class TillMerchantShopScopeIT extends ControllerSecurityTestBase {

    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;

    @Autowired MerchantService merchantService;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired TransactionService transactionService;
    @Autowired UserService userService;
    @Autowired ShopRepository shopRepository;
    @Autowired WalletRepository wallets;
    @Autowired JdbcTemplate jdbc;

    private static final UUID ORG_A = TestJwtFactory.DEFAULT_ORGANIZATION;
    private final UUID orgB = UUID.randomUUID();

    private UUID tenantId;
    private UUID merchantA;
    private UUID merchantA2;
    private UUID merchantB;
    private UUID shopA;
    private UUID shopA2;
    private UUID shopB;
    private String customerPhone;

    @BeforeEach
    void seed() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "it-fixture", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
        tenantId = newTenant("till-two-businesses");
        merchantA = merchant("Chicken Inn", ORG_A);
        merchantA2 = merchant("Pizza Inn", ORG_A);
        merchantB = merchant("Another Business", orgB);
        shopA = shop(merchantA, "Chicken Inn Avondale");
        shopA2 = shop(merchantA2, "Pizza Inn Avondale");
        shopB = shop(merchantB, "Another Business Westgate");

        // 1000 points earned at business B, registered so they can be spent.
        customerPhone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        transactionService.post(tenantId, merchantB,
                new Dtos.TransactionRequest(merchantB, null, customerPhone, TransactionType.PURCHASE,
                        new BigDecimal("1000"), "USD", "SEED-" + UUID.randomUUID()),
                EarnChannel.CHECKOUT_S2S);
        userService.promoteByPhone(customerPhone);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anAdminOfBusinessA_isRefusedAtBusinessBsShop_onTheCheckoutAndTheLookup_andNothingIsWritten()
            throws Exception {
        String adminA = TestJwtFactory.merchantAdmin("admin-a-" + UUID.randomUUID() + "@test.local", jwtSecret);
        long bRowsBefore = rowsOf(merchantB);

        checkout(adminA, shopB, "10.00", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_MERCHANT_OWNER"))
                .andExpect(jsonPath("$.message").value("You can only act on merchants you administer."));
        checkout(adminA, shopB, "0", "5.00")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_MERCHANT_OWNER"));
        lookup(adminA, shopB)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_MERCHANT_OWNER"))
                .andExpect(jsonPath("$.data").doesNotExist());

        assertThat(rowsOf(merchantB)).isEqualTo(bRowsBefore);
        assertThat(balance()).isEqualByComparingTo("1000");
    }

    @Test
    void anAdminOfBusinessA_usesEveryShopOfEveryMerchantItsBusinessRuns() throws Exception {
        String adminA = TestJwtFactory.merchantAdmin("admin-a-" + UUID.randomUUID() + "@test.local", jwtSecret);

        lookup(adminA, shopA).andExpect(status().isOk()).andExpect(jsonPath("$.data.points").value(1000));
        lookup(adminA, shopA2).andExpect(status().isOk());
        checkout(adminA, shopA, "10.00", null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.merchantId").value(merchantA.toString()));
        checkout(adminA, shopA2, "0", "5.00")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.merchantId").value(merchantA2.toString()))
                .andExpect(jsonPath("$.data.pointsRedeemed").value(500));
    }

    @Test
    void businessBsOwnAdmin_usesItsShop_andIsRefusedAtBusinessAs() throws Exception {
        String adminB = TestJwtFactory.builder("admin-b-" + UUID.randomUUID() + "@test.local")
                .role("MERCHANT_ADMIN").organization(orgB, "ADMIN", List.of("loyalty")).sign(jwtSecret);

        lookup(adminB, shopB).andExpect(status().isOk());
        checkout(adminB, shopB, "10.00", null).andExpect(status().isCreated());
        lookup(adminB, shopA)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_MERCHANT_OWNER"));
    }

    @Test
    void aMerchantWidePosKey_isRefusedAtAnotherMerchantsShop_withTheGuidesCode() throws Exception {
        String keyA = TestJwtFactory.posKey(UUID.randomUUID(), merchantA, null, jwtSecret);

        checkout(keyA, shopB, "10.00", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SHOP_NOT_OWNED"));
        lookup(keyA, shopB)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SHOP_NOT_OWNED"));
        // Its own merchant's shops, unchanged.
        lookup(keyA, shopA).andExpect(status().isOk());
        checkout(keyA, shopA, "10.00", null).andExpect(status().isCreated());
    }

    @Test
    void aSuperAdmin_usesAnyShopInTheTenant() throws Exception {
        String superAdmin = TestJwtFactory.superAdmin(jwtSecret);

        lookup(superAdmin, shopB).andExpect(status().isOk()).andExpect(jsonPath("$.data.points").value(1000));
        checkout(superAdmin, shopB, "10.00", null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.merchantId").value(merchantB.toString()));
        lookup(superAdmin, shopA).andExpect(status().isOk());
    }

    // ------------------------------------------------------------ helpers

    private UUID merchant(String name, UUID organizationId) {
        UUID id = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest(name + " " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null),
                        null, null, null, organizationId)).id();
        ruleAdminService.createRule(tenantId, id, new Dtos.RuleRequest(null, TransactionType.PURCHASE,
                BigDecimal.ONE, BigDecimal.ONE, null, null, null, null));
        return id;
    }

    private UUID shop(UUID merchantId, String name) {
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName(name);
        return shopRepository.save(shop).getId();
    }

    private ResultActions lookup(String token, UUID shop) throws Exception {
        return mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", shop)
                .header("Authorization", bearer(token))
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumber\":\"%s\"}".formatted(customerPhone)));
    }

    private ResultActions checkout(String token, UUID shop, String cash, String pointsValue) throws Exception {
        String points = pointsValue == null ? "" : ",\"pointsValue\":" + pointsValue;
        return mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shop)
                .header("Authorization", bearer(token))
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumber\":\"%s\",\"cashAmount\":%s%s,\"reference\":\"POS-%s\"}"
                        .formatted(customerPhone, cash, points, UUID.randomUUID())));
    }

    private long rowsOf(UUID merchantId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM loyalty_transactions WHERE merchant_id = ?",
                Long.class, merchantId);
        return n == null ? 0 : n;
    }

    private BigDecimal balance() {
        return wallets.findFirstByPhoneNumberAndType(customerPhone, Wallet.Type.MAIN)
                .map(Wallet::getBalance).orElse(BigDecimal.ZERO);
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.service.KillSwitches;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The kill switches through the real chain and Postgres (2026-12-18): a
 * suspended tenant, a switched-off shop or merchant, and the runtime
 * off-switches, for a person at the till (refused) and a POS key (watched by
 * default: nothing changes for a partner until a host enforces it).
 */
class KillSwitchesFlowIT extends ControllerSecurityTestBase {

    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;

    @Autowired MerchantService merchantService;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired TransactionService transactionService;
    @Autowired UserService userService;
    @Autowired ShopRepository shopRepository;
    @Autowired MerchantRepository merchantRepository;
    @Autowired WalletRepository wallets;
    @Autowired LoyaltyUserRepository loyaltyUsers;
    @Autowired KillSwitches killSwitches;

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;
    private final UUID keyId = UUID.randomUUID();
    private String customerPhone;
    private UUID customerId;

    @BeforeEach
    void seed() {
        asPlatform();
        tenantId = newTenant("kill-switch");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Switch Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        ruleAdminService.createRule(tenantId, merchantId, new Dtos.RuleRequest(null, TransactionType.PURCHASE,
                BigDecimal.ONE, BigDecimal.ONE, null, null, null, null));
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName("Switch Cafe Samora Machel");
        shopId = shopRepository.save(shop).getId();

        customerPhone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        transactionService.post(tenantId, merchantId,
                new Dtos.TransactionRequest(merchantId, null, customerPhone, TransactionType.PURCHASE,
                        new BigDecimal("1000"), "USD", "SEED-" + UUID.randomUUID()),
                EarnChannel.CHECKOUT_S2S);
        userService.promoteByPhone(customerPhone);
        LoyaltyUser u = loyaltyUsers.findByTenantIdAndPhoneNumber(tenantId, customerPhone).orElseThrow();
        customerId = u.getId();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void restore() throws Exception {
        // The switches are cell-wide and outlive this class: put every one back ON.
        for (KillSwitches.Feature f : KillSwitches.Feature.values()) {
            if (!killSwitches.isOn(f)) {
                setSwitch(f.key(), true, "restored by KillSwitchesFlowIT").andExpect(status().isOk());
            }
        }
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------ tenant suspension

    @Test
    void aSuspendedTenant_refusesACashiersEarnAndBurn_keepsReadsOpen_andLiftsOnActivate() throws Exception {
        mockMvc.perform(post("/loyalty/tenants/{id}/suspend", tenantId).header("Authorization", superAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"));
        BigDecimal before = balance();

        earn(cashier(), ref())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"))
                .andExpect(jsonPath("$.message").value(
                        "This loyalty programme is suspended. Points and vouchers can't be used in it right now."));
        burn(cashier(), ref())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));
        assertThat(balance()).isEqualByComparingTo(before);

        // Reads keep working, so support and the till can still help the customer.
        mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", shopId).headers(headers(cashier()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"%s\"}".formatted(customerPhone)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/loyalty/tenants/{id}/activate", tenantId).header("Authorization", superAdmin()))
                .andExpect(status().isOk());
        earn(cashier(), ref()).andExpect(status().isCreated());
    }

    @Test
    void aSuspendedTenant_isOnlyWatched_forAPosKey_byDefault() throws Exception {
        mockMvc.perform(post("/loyalty/tenants/{id}/suspend", tenantId).header("Authorization", superAdmin()))
                .andExpect(status().isOk());
        earn(posKey(), ref()).andExpect(status().isCreated());
        burn(posKey(), ref()).andExpect(status().isOk());
    }

    // ------------------------------------------------------------ closed places

    @Test
    void aClosedShop_refusesItsCashiersEarnAndBurn_withTheTillCheckoutsWords() throws Exception {
        closeShop();
        BigDecimal before = balance();
        earn(cashier(), ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SHOP_INACTIVE"))
                .andExpect(jsonPath("$.message").value("This shop isn't accepting purchases right now."));
        burn(cashier(), ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SHOP_INACTIVE"));
        assertThat(balance()).isEqualByComparingTo(before);
    }

    @Test
    void aClosedMerchant_refusesTheBurn_asTheVoucherRedeemDoes() throws Exception {
        String reference = ref();
        burn(cashier(), reference).andExpect(status().isOk());
        closeMerchant();
        BigDecimal before = balance();
        burn(cashier(), ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MERCHANT_INACTIVE"))
                .andExpect(jsonPath("$.message").value("merchant is not active; no loyalty operations will run"));
        assertThat(balance()).isEqualByComparingTo(before);
        // A retry of a burn made before the switch-off still replays it.
        burn(cashier(), reference).andExpect(status().isOk());
    }

    @Test
    void aPosKey_atAClosedShop_isOnlyWatched_byDefault() throws Exception {
        closeShop();
        earn(posKey(), ref()).andExpect(status().isCreated());
        burn(posKey(), ref()).andExpect(status().isOk());
    }

    // ------------------------------------------------------------ runtime switches

    @Test
    void theSwitches_areSuperAdminOnly_allOnByDefault_andNeedAReason() throws Exception {
        mockMvc.perform(get("/loyalty/admin/switches").header("Authorization", superAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(5))
                .andExpect(jsonPath("$.data[0].name").value("transfers"));
        mockMvc.perform(get("/loyalty/admin/switches")
                        .header("Authorization", bearer(TestJwtFactory.merchantAdmin("ma@shop.example", jwtSecret))))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/loyalty/admin/switches/transfers").header("Authorization", superAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Validation failed"));
        setSwitch("teleport", false, "no such thing")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_SWITCH"));
    }

    @Test
    void adjustmentsOff_refusesEveryAdjustment_503_andTheChangeIsRecorded() throws Exception {
        setSwitch("adjustments", false, "Bot wave on adjustments")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.changedBy").value("super@test.local"));
        mockMvc.perform(post("/loyalty/transactions/adjust").headers(headers(superAdmin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","merchantId":"%s","points":5,"reason":"goodwill"}
                                """.formatted(customerId, merchantId)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("FEATURE_PAUSED"))
                .andExpect(jsonPath("$.message").value(
                        "Points adjustments are paused right now. Please try again later."));
        mockMvc.perform(get("/loyalty/admin/switches/history").param("name", "adjustments")
                        .header("Authorization", superAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].enabled").value(false))
                .andExpect(jsonPath("$.data[0].reason").value("Bot wave on adjustments"));

        setSwitch("adjustments", true, "Wave over").andExpect(status().isOk());
        mockMvc.perform(post("/loyalty/transactions/adjust").headers(headers(superAdmin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","merchantId":"%s","points":5,"reason":"goodwill"}
                                """.formatted(customerId, merchantId)))
                .andExpect(status().isOk());
    }

    @Test
    void exportsOff_refusesTheCsv_503() throws Exception {
        setSwitch("exports", false, "Someone is scraping exports").andExpect(status().isOk());
        mockMvc.perform(get("/loyalty/reports/transactions/export").headers(headers(superAdmin()))
                        .param("from", "2026-01-01").param("to", "2026-12-31"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("FEATURE_PAUSED"));
    }

    @Test
    void noSwitchPulled_theTillIsUnchanged() throws Exception {
        earn(posKey(), ref()).andExpect(status().isCreated());
        burn(posKey(), ref()).andExpect(status().isOk());
        earn(cashier(), ref()).andExpect(status().isCreated());
    }

    // ------------------------------------------------------------ helpers

    private ResultActions setSwitch(String name, boolean enabled, String reason) throws Exception {
        return mockMvc.perform(put("/loyalty/admin/switches/{name}", name).header("Authorization", superAdmin())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":%s,\"reason\":\"%s\"}".formatted(enabled, reason)));
    }

    private void closeShop() {
        Shop s = shopRepository.findById(shopId).orElseThrow();
        s.setStatus(Shop.Status.INACTIVE);
        shopRepository.save(s);
    }

    private void closeMerchant() {
        Merchant m = merchantRepository.findById(merchantId).orElseThrow();
        m.setStatus(Merchant.Status.INACTIVE);
        merchantRepository.save(m);
    }

    private static void asPlatform() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "it-fixture", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
    }

    private String superAdmin() {
        return bearer(TestJwtFactory.superAdmin(jwtSecret));
    }

    private String cashier() {
        return bearer(TestJwtFactory.shopUser("cashier@shop.example", merchantId, shopId, jwtSecret));
    }

    private String posKey() {
        return bearer(TestJwtFactory.posKey(keyId, merchantId, shopId, jwtSecret));
    }

    private HttpHeaders headers(String authorization) {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", authorization);
        h.set("X-Tenant-Id", tenantId.toString());
        return h;
    }

    private static String ref() {
        return "TILL-9-" + UUID.randomUUID();
    }

    private ResultActions earn(String authorization, String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/transactions").headers(headers(authorization))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"assigneePhone":"%s","type":"PURCHASE","amount":10.00,"currency":"USD","reference":"%s"}
                        """.formatted(customerPhone, reference)));
    }

    private ResultActions burn(String authorization, String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/redeem").headers(headers(authorization))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"assigneePhone":"%s","amount":2.00,"currency":"USD","reference":"%s"}
                        """.formatted(customerPhone, reference)));
    }

    private BigDecimal balance() {
        return wallets.findFirstByPhoneNumberAndType(customerPhone, Wallet.Type.MAIN)
                .map(Wallet::getBalance).orElse(BigDecimal.ZERO);
    }
}

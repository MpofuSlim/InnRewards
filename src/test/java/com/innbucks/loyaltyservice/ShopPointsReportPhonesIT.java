package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.config.DataExposureMetrics;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.MerchantFixtures;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The per-shop points report's customer phones and its paged {@code byPhone}
 * (2026-12-17, bot-abuse batch 5), through the real security chain and the real
 * query (H2 here; the query is plain JPQL and CI runs the same class).
 *
 * <ul>
 *   <li>a cashier signed in as a person sees every phone masked, in
 *       {@code byPhone} and in {@code transactions};</li>
 *   <li>a POS key and a shop admin see them whole (the POS key is counted);</li>
 *   <li>{@code byPhone} is one page, issued-desc then phone-asc, with
 *       {@code byPhoneTotal}; out-of-range paging is the bean-validation 400.</li>
 * </ul>
 */
class ShopPointsReportPhonesIT extends ControllerSecurityTestBase {

    @Autowired MerchantService merchantService;
    @Autowired ShopRepository shopRepository;
    @Autowired LoyaltyUserRepository loyaltyUsers;
    @Autowired LoyaltyTransactionRepository transactions;
    @Autowired MeterRegistry meters;

    private static final String WINDOW = "from=2020-01-01&to=2099-01-01";

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;
    /** Three customers: 30, 20 (twice) and 20 points, so the tie orders by phone. */
    private String big;
    private String tieA;
    private String tieB;

    @BeforeEach
    void seed() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "platform", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
        tenantId = newTenant("b5-phones");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Phones Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName("Phones Cafe Samora Machel");
        shopId = shopRepository.save(shop).getId();
        SecurityContextHolder.clearContext();

        long seed = Math.floorMod(System.nanoTime(), 1_000_000L);
        big = String.format("+26377%07d", seed);
        tieA = String.format("+26378%07d", seed);
        tieB = String.format("+26371%07d", seed);
        earn(account(big), "30");
        UUID a = account(tieA);
        earn(a, "10");
        earn(a, "10");
        earn(account(tieB), "20");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private UUID account(String phone) {
        LoyaltyUser u = new LoyaltyUser();
        u.setTenantId(tenantId);
        u.setPhoneNumber(phone);
        return loyaltyUsers.saveAndFlush(u).getId();
    }

    private void earn(UUID userId, String points) {
        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setTenantId(tenantId);
        t.setMerchantId(merchantId);
        t.setShopId(shopId);
        t.setUserId(userId);
        t.setType(TransactionType.PURCHASE);
        t.setPointsDelta(new BigDecimal(points));
        t.setAmount(new BigDecimal(points));
        t.setCurrency("USD");
        t.setReference("B5-" + UUID.randomUUID());
        transactions.saveAndFlush(t);
    }

    private ResultActions report(String token, String extra) throws Exception {
        return mockMvc.perform(get("/loyalty/reports/points/shop/" + shopId + "?" + WINDOW + extra)
                .header("Authorization", bearer(token))
                .header("X-Tenant-Id", tenantId.toString()));
    }

    private double count(String caller, String outcome) {
        var c = meters.find(DataExposureMetrics.SHOP_REPORT_PHONES)
                .tag("caller", caller).tag("outcome", outcome).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void aCashierSignedInAsAPerson_seesEveryPhoneMasked() throws Exception {
        String cashier = TestJwtFactory.shopUser("till@test.local", merchantId, shopId, jwtSecret);
        double before = count(DataExposureMetrics.CALLER_CASHIER, DataExposureMetrics.OUTCOME_MASKED);

        report(cashier, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.byPhone", hasSize(3)))
                .andExpect(jsonPath("$.data.byPhone[0].phoneNumber").value("****" + big.substring(big.length() - 4)))
                .andExpect(jsonPath("$.data.byPhone[0].pointsIssued").value(30.0))
                .andExpect(jsonPath("$.data.byPhoneTotal").value(3))
                .andExpect(jsonPath("$.data.transactions.content[0].phoneNumber")
                        .value(org.hamcrest.Matchers.startsWith("****")))
                .andExpect(jsonPath("$.data.transactions.content[1].phoneNumber")
                        .value(org.hamcrest.Matchers.startsWith("****")));
        assertThat(count(DataExposureMetrics.CALLER_CASHIER, DataExposureMetrics.OUTCOME_MASKED))
                .isEqualTo(before + 1);
    }

    @Test
    void aPosKey_keepsTodaysAnswer_andIsCounted() throws Exception {
        String posKey = TestJwtFactory.posKey(UUID.randomUUID(), merchantId, shopId, jwtSecret);
        double before = count(DataExposureMetrics.CALLER_POS_KEY, DataExposureMetrics.OUTCOME_WHOLE);

        report(posKey, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.byPhone[0].phoneNumber").value(big))
                .andExpect(jsonPath("$.data.transactions.content[0].phoneNumber")
                        .value(org.hamcrest.Matchers.startsWith("+263")));
        assertThat(count(DataExposureMetrics.CALLER_POS_KEY, DataExposureMetrics.OUTCOME_WHOLE))
                .isEqualTo(before + 1);
    }

    @Test
    void aShopAdmin_seesWholePhones_andByPhoneIsOrderedAndPaged() throws Exception {
        String admin = TestJwtFactory.shopAdmin("sup@test.local", merchantId, shopId, jwtSecret);

        // Issued desc, then phone asc among the two 20s.
        String firstTie = tieA.compareTo(tieB) < 0 ? tieA : tieB;
        String secondTie = firstTie.equals(tieA) ? tieB : tieA;
        report(admin, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.byPhone[0].phoneNumber").value(big))
                .andExpect(jsonPath("$.data.byPhone[1].phoneNumber").value(firstTie))
                .andExpect(jsonPath("$.data.byPhone[2].phoneNumber").value(secondTie))
                .andExpect(jsonPath("$.data.byPhoneTotal").value(3));

        report(admin, "&byPhonePage=1&byPhoneSize=2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.byPhone", hasSize(1)))
                .andExpect(jsonPath("$.data.byPhone[0].phoneNumber").value(secondTie))
                .andExpect(jsonPath("$.data.byPhoneTotal").value(3))
                // The totals and the transactions are the whole period, whatever the page.
                .andExpect(jsonPath("$.data.transactionCount").value(4))
                .andExpect(jsonPath("$.data.pointsIssued").value(70.0));
    }

    @Test
    void outOfRangePaging_isTheValidationShape() throws Exception {
        String admin = TestJwtFactory.shopAdmin("sup@test.local", merchantId, shopId, jwtSecret);

        report(admin, "&byPhoneSize=101")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.byPhoneSize").value("must be between 1 and 100"));
        report(admin, "&byPhoneSize=0")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.byPhoneSize").value("must be between 1 and 100"));
        report(admin, "&byPhonePage=-1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.byPhonePage").value("must be 0 or more"))
                .andExpect(jsonPath("$.data.byPhoneSize").doesNotExist());
    }
}

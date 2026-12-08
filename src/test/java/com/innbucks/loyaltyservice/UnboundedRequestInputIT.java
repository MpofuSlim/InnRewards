package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-81, through the real security chain, Jackson and Postgres: a number a
 * till or a customer can send no longer ties up a request thread or reaches the
 * database as something it cannot store, and the service bounds a request body.
 *
 * <p>Without the fix: {@code 1e100000000} in an earn's {@code amount} held the
 * request thread for minutes (the timeouts below fail), {@code 1e13} was stored
 * and earned, and an amount whose points overflow {@code NUMERIC(19,4)} was
 * {@code 409 DUPLICATE_REFERENCE}.
 */
class UnboundedRequestInputIT extends ControllerSecurityTestBase {

    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;

    @Autowired MerchantService merchantService;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired TransactionService transactionService;
    @Autowired ShopRepository shopRepository;

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;
    private String phone;

    @BeforeEach
    void seed() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "platform", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
        tenantId = newTenant("fc81-numbers");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Bounds Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        // 1,000 points a dollar, x5: a legal (in-bounds) amount whose points do
        // not fit NUMERIC(19,4), the derived-overflow case.
        ruleAdminService.createRule(tenantId, merchantId, new Dtos.RuleRequest(null, TransactionType.PURCHASE,
                new BigDecimal("1000"), new BigDecimal("5"), null, null, null, null));
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName("Bounds Cafe Samora Machel");
        shopId = shopRepository.save(shop).getId();
        phone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        transactionService.post(tenantId, merchantId,
                new Dtos.TransactionRequest(merchantId, null, phone, TransactionType.PURCHASE,
                        new BigDecimal("10"), "USD", "SEED-" + UUID.randomUUID()),
                EarnChannel.CHECKOUT_S2S);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private HttpHeaders till() {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", bearer(TestJwtFactory.posKey(UUID.randomUUID(), merchantId, shopId, jwtSecret)));
        h.set("X-Tenant-Id", tenantId.toString());
        return h;
    }

    private ResultActions earn(String amount) throws Exception {
        return mockMvc.perform(post("/loyalty/transactions").headers(till())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"assigneePhone":"%s","type":"PURCHASE","amount":%s,"currency":"USD","reference":"%s"}
                        """.formatted(phone, amount, "FC81-" + UUID.randomUUID())));
    }

    private ResultActions burn(String amount) throws Exception {
        return mockMvc.perform(post("/loyalty/redeem").headers(till())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"assigneePhone":"%s","amount":%s,"currency":"USD","reference":"%s"}
                        """.formatted(phone, amount, "FC81-" + UUID.randomUUID())));
    }

    @Test
    void aHugeExponent_isRefusedAtOnce_asAFieldError() {
        for (String amount : List.of("1e100000000", "1E+10000000", "\"1e100000000\"", "1e-100000000",
                "0e100000000")) {
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> earn(amount)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                    .andExpect(jsonPath("$.message").value("Validation failed"))
                    .andExpect(jsonPath("$.data.amount")
                            .value("must be smaller than 1000000000000, with at most 18 decimal places")),
                    amount);
        }
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> burn("1e100000000")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.amount").exists()));
    }

    @Test
    void aLargeButCheapNumber_isA400_neverADuplicateReference() throws Exception {
        // Fits the column on its own but is past the bound.
        earn("10000000000000")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.amount").exists());
        // In the bound, but its points (x 5,000) do not fit NUMERIC(19,4).
        earn("999999999999")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message")
                        .value("A number in this request is too large to record. Check the amount and try again."));
    }

    @Test
    void anOrdinaryEarn_isUnchanged() throws Exception {
        earn("25.00").andExpect(status().isCreated());
        earn("99999.99").andExpect(status().isCreated());
    }

    @Test
    void aDeclaredBodyOverTheLimit_is413_beforeAnythingIsRead() throws Exception {
        byte[] body = ("{\"pad\":\"" + "x".repeat(1024 * 1024 + 10) + "\"}").getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/loyalty/session/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("413 CONTENT_TOO_LARGE"))
                .andExpect(jsonPath("$.message").value("The request body is too large. Send at most 1048576 bytes."))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void theSpec_documentsTheNewRefusals_withTheirRealCodeAndMessage() throws Exception {
        String spec = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        com.fasterxml.jackson.databind.JsonNode paths =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(spec).get("paths");
        com.fasterxml.jackson.databind.JsonNode earn = paths.get("/loyalty/transactions").get("post").get("responses");
        org.assertj.core.api.Assertions.assertThat(earn.get("413").get("content").get("application/json")
                        .get("examples").get("Body too large").get("value").asText())
                .contains("413 CONTENT_TOO_LARGE")
                .contains("The request body is too large. Send at most 1048576 bytes.");
        org.assertj.core.api.Assertions.assertThat(earn.get("400").get("content").get("application/json")
                        .get("examples").get("Number out of range").get("value").asText())
                .contains("\"amount\": \"must be smaller than 1000000000000, with at most 18 decimal places\"");
        org.assertj.core.api.Assertions.assertThat(paths.get("/loyalty/merchants").get("get").get("responses")
                        .get("400").get("content").get("application/json").get("examples").get("Unknown sort")
                        .get("value").asText())
                .contains("This list can't be sorted by that field.");
    }
}

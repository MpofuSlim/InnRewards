package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.service.ShopCheckoutService;
import com.innbucks.loyaltyservice.service.ShopService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Presence codes through the REAL security chain, JWT filter, validation,
 * {@code TillPresence}, lockout and exception handler (2026-12-09). The test
 * profile runs with no Redis, which is itself a case: issuing a code is the
 * documented 503, and the lockout runs on its in-memory store.
 *
 * <p>Declares exactly {@link ShopControllerSecurityTest}'s mock beans so the
 * two share one cached Spring context: every extra context holds its own
 * connection pool against the one test Postgres.
 */
class TillPresenceSecurityTest extends ControllerSecurityTestBase {

    @MockitoBean ShopService shopService;
    @MockitoBean ShopCheckoutService shopCheckoutService;

    @Test
    void theIssueEndpoint_withoutAToken_is401() throws Exception {
        mockMvc.perform(post("/loyalty/users/me/presence-code"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aCustomerSession_reachesTheIssue_andWithNoRedisGetsTheDocumented503() throws Exception {
        String token = TestJwtFactory.builder("customer@test.local").role("CUSTOMER").tier(1).verified(true)
                .phoneNumber("+263770000123").sign(jwtSecret);

        mockMvc.perform(post("/loyalty/users/me/presence-code").header("Authorization", bearer(token)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PRESENCE_UNAVAILABLE"))
                .andExpect(jsonPath("$.message")
                        .value("Presence codes are unavailable right now. Please try again shortly."));
    }

    @Test
    void aStaffToken_withAPhone_isNoPhoneClaim() throws Exception {
        String token = TestJwtFactory.builder("cashier@test.local").role("SHOP_USER")
                .merchantId(UUID.randomUUID()).shopId(UUID.randomUUID()).phoneNumber("+263770000123")
                .sign(jwtSecret);
        mockMvc.perform(post("/loyalty/users/me/presence-code").header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NO_PHONE_CLAIM"));
    }

    @Test
    void theTillCalls_withNeitherPhoneNorCode_answerExactlyAsBefore() throws Exception {
        Till till = till("presence-blank");
        mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", till.shop)
                        .header("Authorization", bearer(till.token))
                        .header("X-Tenant-Id", till.tenant.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.phoneNumber").value("must not be blank"));
        mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", till.shop)
                        .header("Authorization", bearer(till.token))
                        .header("X-Tenant-Id", till.tenant.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"  \",\"cashAmount\":10.00}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.phoneNumber").value("must not be blank"));
        verifyNoInteractions(shopCheckoutService);
    }

    @Test
    void thePhoneAndACodeTogether_areRefused() throws Exception {
        Till till = till("presence-both");
        mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", till.shop)
                        .header("Authorization", bearer(till.token))
                        .header("X-Tenant-Id", till.tenant.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"+263771234567\",\"presenceCode\":\"482913\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RECIPIENT_REQUIRED"))
                .andExpect(jsonPath("$.message").value("supply exactly one of phoneNumber or presenceCode"));
    }

    @Test
    void fiveWrongCodes_areOpaqueRefusals_thenTheTillIsLockedWithA429() throws Exception {
        Till till = till("presence-locked");
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", till.shop)
                            .header("Authorization", bearer(till.token))
                            .header("X-Tenant-Id", till.tenant.toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"presenceCode\":\"not-a-code\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("PRESENCE_CODE_INVALID"))
                    .andExpect(jsonPath("$.message")
                            .value("This presence code is not valid. Ask the customer to show a new one."));
        }
        mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", till.shop)
                        .header("Authorization", bearer(till.token))
                        .header("X-Tenant-Id", till.tenant.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"presenceCode\":\"not-a-code\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("PRESENCE_ATTEMPTS_LOCKED"))
                .andExpect(jsonPath("$.message")
                        .value("Too many incorrect presence codes were tried. Please wait and try again later."))
                .andExpect(jsonPath("$.data.retryAfterSeconds").exists());
    }

    private record Till(UUID tenant, UUID shop, String token) {
    }

    private Till till(String code) {
        UUID tenant = newTenant(code);
        String email = "cashier-" + UUID.randomUUID() + "@test.local";
        joinTenant(tenant, email);
        UUID merchant = UUID.randomUUID();
        UUID shop = UUID.randomUUID();
        when(shopService.get(any(), eq(shop))).thenReturn(new Dtos.ShopResponse(shop, tenant, merchant,
                "Pizza Inn Avondale", "addr", Shop.Status.ACTIVE, Instant.now()));
        // A fresh account per test: the lockout keys on the till's account.
        return new Till(tenant, shop, TestJwtFactory.builder(email).role("SHOP_USER").merchantId(merchant)
                .shopId(shop).userId(UUID.randomUUID()).sign(jwtSecret));
    }
}

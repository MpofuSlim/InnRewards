package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.Test;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * /loyalty/users/me/wallet is the customer-facing "what do I have" endpoint;
 * its security surface is "must be authenticated AND the JWT must carry a
 * phoneNumber claim". This test pins that contract.
 */
class MeControllerSecurityTest extends ControllerSecurityTestBase {

    @Test
    void wallet_without_token_returns_401() throws Exception {
        mockMvc.perform(get("/loyalty/users/me/wallet"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wallet_with_token_but_no_phone_claim_returns_400() throws Exception {
        // SUPER_ADMIN-style token: no phone claim attached.
        String token = TestJwtFactory.builder("admin@test.local")
                .role("SUPER_ADMIN").sign(jwtSecret);
        mockMvc.perform(get("/loyalty/users/me/wallet")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void wallet_with_customer_and_phone_returns_200_with_phone_in_body() throws Exception {
        String token = TestJwtFactory.builder("customer@test.local")
                .role("CUSTOMER").tier(1).verified(true)
                .phoneNumber("+263770000099")
                .sign(jwtSecret);
        mockMvc.perform(get("/loyalty/users/me/wallet")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phoneNumber").value("+263770000099"))
                .andExpect(jsonPath("$.data.totalPoints").exists())
                .andExpect(jsonPath("$.data.totalVouchers").exists());
    }

    @Test
    void statement_and_vouchers_without_token_return_401() throws Exception {
        mockMvc.perform(get("/loyalty/users/me/transactions"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/loyalty/users/me/vouchers"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void statement_and_vouchers_with_token_but_no_phone_claim_return_400() throws Exception {
        String token = TestJwtFactory.builder("admin@test.local")
                .role("SUPER_ADMIN").sign(jwtSecret);
        mockMvc.perform(get("/loyalty/users/me/transactions")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NO_PHONE_CLAIM"));
        mockMvc.perform(get("/loyalty/users/me/vouchers")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NO_PHONE_CLAIM"));
    }

    @Test
    void statement_and_vouchers_for_a_customer_with_no_account_are_empty_pages() throws Exception {
        // Needs no X-Tenant-Id: the /me reads span every tenant.
        String token = TestJwtFactory.builder("customer@test.local")
                .role("CUSTOMER").tier(1).verified(true)
                .phoneNumber("+263770000098")
                .sign(jwtSecret);
        mockMvc.perform(get("/loyalty/users/me/transactions")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isEmpty())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mockMvc.perform(get("/loyalty/users/me/vouchers")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isEmpty())
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    /**
     * FC-77, through the real filter chain: a staff or gate token carrying a
     * customer's number proves nothing, so it gets the answer a token with no
     * phone gets, on every /me read. A shop supervisor making a SHOP_USER on a
     * customer's number used to read that customer's live voucher codes here.
     */
    @Test
    void staff_and_gate_tokens_carrying_a_customers_phone_get_400_NO_PHONE_CLAIM() throws Exception {
        String[] tokens = {
                TestJwtFactory.builder("till-" + java.util.UUID.randomUUID() + "@test.local")
                        .role("SHOP_USER").merchantId(java.util.UUID.randomUUID())
                        .shopId(java.util.UUID.randomUUID()).phoneNumber("+263770000097").sign(jwtSecret),
                TestJwtFactory.builder("sup-" + java.util.UUID.randomUUID() + "@test.local")
                        .role("SHOP_ADMIN").merchantId(java.util.UUID.randomUUID())
                        .shopId(java.util.UUID.randomUUID()).phoneNumber("+263770000097").sign(jwtSecret),
                TestJwtFactory.builder("+263770000097")
                        .role("GATE_SCANNER").phoneNumber("+263770000097").sign(jwtSecret)};
        for (String token : tokens) {
            for (String path : new String[] {"/loyalty/users/me", "/loyalty/users/me/wallet",
                    "/loyalty/users/me/transactions", "/loyalty/users/me/vouchers"}) {
                mockMvc.perform(get(path).header("Authorization", bearer(token)))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("NO_PHONE_CLAIM"));
            }
        }
    }
}

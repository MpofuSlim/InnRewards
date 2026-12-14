package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /loyalty/users/me/transfer-limits} and
 * {@code GET /loyalty/users/me/vouchers/{voucherId}/where} (2026-12-14) through
 * the real filter chain and real tokens: a customer session only (FC-77), no
 * {@code X-Tenant-Id}, {@code no-store}, and one 404 for a voucher that is not
 * the caller's.
 */
class MeSpendInfoSecurityTest extends ControllerSecurityTestBase {

    private static final String LIMITS = "/loyalty/users/me/transfer-limits";

    private String customer(String phone) {
        return TestJwtFactory.builder("customer-" + UUID.randomUUID() + "@test.local")
                .role("CUSTOMER").tier(1).verified(true).phoneNumber(phone).sign(jwtSecret);
    }

    private static String where(UUID voucherId) {
        return "/loyalty/users/me/vouchers/" + voucherId + "/where";
    }

    @Test
    void withoutAToken_bothAre401() throws Exception {
        mockMvc.perform(get(LIMITS)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(where(UUID.randomUUID()))).andExpect(status().isUnauthorized());
    }

    @Test
    void staffBusinessAndGateTokens_carryingAPhone_get400NoPhoneClaim() throws Exception {
        String phone = "+263770000197";
        String[] tokens = {
                TestJwtFactory.builder("admin@test.local").role("SUPER_ADMIN").sign(jwtSecret),
                TestJwtFactory.builder("till-" + UUID.randomUUID() + "@test.local")
                        .role("SHOP_USER").merchantId(UUID.randomUUID())
                        .shopId(UUID.randomUUID()).phoneNumber(phone).sign(jwtSecret),
                TestJwtFactory.builder("sup-" + UUID.randomUUID() + "@test.local")
                        .role("SHOP_ADMIN").merchantId(UUID.randomUUID())
                        .shopId(UUID.randomUUID()).phoneNumber(phone).sign(jwtSecret),
                TestJwtFactory.builder(phone).role("GATE_SCANNER").phoneNumber(phone).sign(jwtSecret)};
        for (String token : tokens) {
            for (String path : new String[] {LIMITS, where(UUID.randomUUID())}) {
                mockMvc.perform(get(path).header("Authorization", bearer(token)))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("NO_PHONE_CLAIM"))
                        .andExpect(jsonPath("$.message")
                                .value("/me endpoints require a customer session with a phoneNumber claim"));
            }
        }
    }

    @Test
    void aCustomerWithNoWalletYet_getsTheRules_andAZeroCount_withNoStore() throws Exception {
        mockMvc.perform(get(LIMITS).header("Authorization", bearer(customer("+263770000196"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Transfer limits retrieved"))
                .andExpect(jsonPath("$.data.minPoints").value(1))
                .andExpect(jsonPath("$.data.wholePointsOnly").value(true))
                .andExpect(jsonPath("$.data.maxPerWindow").value(20))
                .andExpect(jsonPath("$.data.window").value("PT24H"))
                .andExpect(jsonPath("$.data.usedInWindow").value(0))
                .andExpect(jsonPath("$.data.remainingInWindow").value(20))
                .andExpect(jsonPath("$.data.recipientRule").value("LOCAL_MOBILE"))
                .andExpect(jsonPath("$.data.recipientCountry").value("ZW"));
    }

    @Test
    void anUnknownVoucher_is404_theSameAsSomeoneElses() throws Exception {
        mockMvc.perform(get(where(UUID.randomUUID()))
                        .header("Authorization", bearer(customer("+263770000195"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("404 NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("voucher not found"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void aVoucherIdThatIsNotAUuid_is400() throws Exception {
        mockMvc.perform(get("/loyalty/users/me/vouchers/not-a-uuid/where")
                        .header("Authorization", bearer(customer("+263770000194"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Invalid value for 'voucherId'."));
    }
}

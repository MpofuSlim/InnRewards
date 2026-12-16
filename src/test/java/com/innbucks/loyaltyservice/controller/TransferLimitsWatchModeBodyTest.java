package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /loyalty/users/me/transfer-limits} on a cell running the transfer
 * value limits in WATCH mode (the shipped default, 2026-12-16): the body is,
 * byte for byte, the answer the Super app read before the value limits existed.
 * The four value fields appear only where a host enforces them
 * ({@code TransferValueLimitsTest}).
 */
class TransferLimitsWatchModeBodyTest extends ControllerSecurityTestBase {

    @Test
    void inWatchMode_theBodyIsExactlyTheOneBeforeTheValueLimits() throws Exception {
        String token = TestJwtFactory.builder("customer-" + UUID.randomUUID() + "@test.local")
                .role("CUSTOMER").tier(1).verified(true).phoneNumber("+263770000193").sign(jwtSecret);

        mockMvc.perform(get("/loyalty/users/me/transfer-limits").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"code\":\"200 OK\",\"message\":\"Transfer limits retrieved\","
                        + "\"data\":{\"minPoints\":1,\"wholePointsOnly\":true,\"maxPerWindow\":20,"
                        + "\"window\":\"PT24H\",\"usedInWindow\":0,\"remainingInWindow\":20,"
                        + "\"recipientRule\":\"LOCAL_MOBILE\",\"recipientCountry\":\"ZW\"}}"));
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The official exchange-rate read (TIC-180) through the real security chain:
 * no JWT, the controller's X-Internal-Token check is the only gate, so Spring
 * Security must let the call reach it. USD (the base) needs no rate row, and
 * an unsupported currency reaches the real service and its 404.
 */
class InternalExchangeRateControllerSecurityTest extends ControllerSecurityTestBase {

    @Value("${innbucks.internal-api-token}") String internalToken;

    @Test
    void withTheToken_andNoJwt_theControllerAnswers() throws Exception {
        mockMvc.perform(get("/loyalty/internal/exchange-rates/USD").header("X-Internal-Token", internalToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.source").value("BASE"));
    }

    @Test
    void anUnsupportedCurrency_is404_throughTheRealService() throws Exception {
        mockMvc.perform(get("/loyalty/internal/exchange-rates/xaf").header("X-Internal-Token", internalToken))
                .andExpect(status().isNotFound())
                .andExpect(content().json("{\"currency\":\"XAF\",\"error\":\"NO_FX_RATE\"}", true));
    }

    @Test
    void withoutTheToken_is401() throws Exception {
        mockMvc.perform(get("/loyalty/internal/exchange-rates/USD"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void withAWrongToken_is401() throws Exception {
        mockMvc.perform(get("/loyalty/internal/exchange-rates/USD").header("X-Internal-Token", "not-the-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aJwtGrantsNothingHere() throws Exception {
        mockMvc.perform(get("/loyalty/internal/exchange-rates/USD")
                        .header("Authorization", bearer(jwt("admin@test.local", "SUPER_ADMIN"))))
                .andExpect(status().isUnauthorized());
    }
}

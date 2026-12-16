package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.entity.ExchangeRate;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.service.ExchangeRateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The official exchange-rate read for ticketing's booking-service (TIC-180).
 * The shapes here are the contract ticketing codes against: plain maps, no
 * ApiResult envelope, the platform rate only.
 */
class InternalExchangeRateControllerTest {

    private static final String TOKEN = "internal-token-for-the-exchange-rate-test";
    private static final UUID RATE_ID = UUID.fromString("3f6c1a52-7d0e-4b8a-9c41-2e5d8f0b7a13");
    private static final Instant FROM = Instant.parse("2026-12-01T06:00:00Z");

    private final ExchangeRateService rates = mock(ExchangeRateService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new InternalExchangeRateController(rates, TOKEN)).build();
    }

    private static ExchangeRate zwg(ExchangeRate.Source source) {
        ExchangeRate r = new ExchangeRate();
        r.setId(RATE_ID);
        r.setCurrency("ZWG");
        r.setRatePerUsd(new BigDecimal("26.830000"));
        r.setEffectiveFrom(FROM);
        r.setSource(source);
        return r;
    }

    @Test
    void zwg_returnsThePlatformRate_asStored() throws Exception {
        when(rates.currentRate(isNull(), eq("ZWG"))).thenReturn(zwg(ExchangeRate.Source.ADMIN));

        mvc.perform(get("/loyalty/internal/exchange-rates/ZWG").header("X-Internal-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("ZWG"))
                .andExpect(jsonPath("$.rateId").value(RATE_ID.toString()))
                .andExpect(jsonPath("$.effectiveFrom").value("2026-12-01T06:00:00Z"))
                .andExpect(jsonPath("$.source").value("ADMIN"))
                .andExpect(jsonPath("$.code").doesNotExist())
                // A JSON number at the stored scale, never a string.
                .andExpect(content().string(containsString("\"ratePerUsd\":26.830000")));

        // Platform scope only: the tenant is always null.
        verify(rates).currentRate(isNull(), eq("ZWG"));
    }

    @Test
    void aFeedRate_saysSo() throws Exception {
        when(rates.currentRate(isNull(), eq("ZWG"))).thenReturn(zwg(ExchangeRate.Source.FEED));

        mvc.perform(get("/loyalty/internal/exchange-rates/ZWG").header("X-Internal-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("FEED"));
    }

    @Test
    void lowerCase_isReadAsTheCode() throws Exception {
        when(rates.currentRate(isNull(), eq("ZWG"))).thenReturn(zwg(ExchangeRate.Source.ADMIN));

        mvc.perform(get("/loyalty/internal/exchange-rates/zwg").header("X-Internal-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("ZWG"));
    }

    @Test
    void usd_isTheBase_one_withNoRateRow() throws Exception {
        mvc.perform(get("/loyalty/internal/exchange-rates/usd").header("X-Internal-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.ratePerUsd").value(1))
                .andExpect(jsonPath("$.rateId").value(nullValue()))
                .andExpect(jsonPath("$.effectiveFrom").value(nullValue()))
                .andExpect(jsonPath("$.source").value("BASE"))
                .andExpect(content().string(containsString("\"ratePerUsd\":1,")));
        verifyNoInteractions(rates);
    }

    @Test
    void noRateInForce_is404_withoutTheServiceText() throws Exception {
        when(rates.currentRate(isNull(), eq("ZWG"))).thenThrow(LoyaltyException.badRequest("NO_FX_RATE",
                "No exchange rate is configured for ZWG. A platform administrator must set USD→ZWG ..."));

        mvc.perform(get("/loyalty/internal/exchange-rates/ZWG").header("X-Internal-Token", TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(content().json("{\"currency\":\"ZWG\",\"error\":\"NO_FX_RATE\"}", true));
    }

    @Test
    void unsupportedCurrency_isTheSame404() throws Exception {
        when(rates.currentRate(isNull(), eq("ZAR"))).thenThrow(LoyaltyException.badRequest("UNSUPPORTED_CURRENCY",
                "Currency ZAR is not supported on this cell. Supported: USD, ZWG."));

        mvc.perform(get("/loyalty/internal/exchange-rates/zar").header("X-Internal-Token", TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(content().json("{\"currency\":\"ZAR\",\"error\":\"NO_FX_RATE\"}", true));
    }

    @Test
    void notAThreeLetterCode_is404_andIsNeverEchoed() throws Exception {
        mvc.perform(get("/loyalty/internal/exchange-rates/zw1").header("X-Internal-Token", TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(content().json("{\"currency\":null,\"error\":\"NO_FX_RATE\"}", true));
        mvc.perform(get("/loyalty/internal/exchange-rates/ZWGX").header("X-Internal-Token", TOKEN))
                .andExpect(status().isNotFound());
        verifyNoInteractions(rates);
    }

    @Test
    void missingToken_is401_withNoBody() throws Exception {
        mvc.perform(get("/loyalty/internal/exchange-rates/ZWG"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(""));
        verify(rates, never()).currentRate(any(), anyString());
    }

    @Test
    void wrongToken_is401_withNoBody() throws Exception {
        mvc.perform(get("/loyalty/internal/exchange-rates/ZWG").header("X-Internal-Token", "not-the-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(""));
        verify(rates, never()).currentRate(any(), anyString());
    }

    @Test
    void noTokenConfigured_refusesEveryCall() throws Exception {
        MockMvc unconfigured = MockMvcBuilders
                .standaloneSetup(new InternalExchangeRateController(rates, "")).build();
        unconfigured.perform(get("/loyalty/internal/exchange-rates/USD").header("X-Internal-Token", ""))
                .andExpect(status().isUnauthorized());
    }
}

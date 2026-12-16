package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.entity.ExchangeRate;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.service.ExchangeRateService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * S2S read of InnBucks' OFFICIAL exchange rate (TIC-180), for ticketing's
 * booking-service, which prices ZWG tickets from the same rate loyalty uses.
 * One rate for both products.
 *
 * <p>Resolves the PLATFORM scope only ({@code tenantId} null): platform ADMIN
 * (a rate a SUPER_ADMIN set) beats platform FEED (the bank feed). A tenant
 * override is a loyalty programme's own pricing decision and never applies to
 * ticketing.
 *
 * <p>Same posture as {@link InternalVoucherOrderController}: the shared
 * {@code X-Internal-Token} compared in constant time (a missing or wrong token
 * is a bodyless 401), {@link Hidden} from the public Swagger, plain-map
 * responses (no ApiResult envelope), and the gateway's
 * {@code loyalty-internal-deny} route blocks {@code /loyalty/internal/**} at
 * the edge.
 *
 * <p>An unsupported currency and a supported one with no rate in force are the
 * same 404 {@code NO_FX_RATE}: either way there is no official rate to price
 * with, and the service's own message (which lists the cell's currencies) is
 * not passed on.
 */
@RestController
@RequestMapping("/loyalty/internal/exchange-rates")
@Slf4j
@Hidden
@NoResourceCheck(NoResourceCheck.INTERNAL)
public class InternalExchangeRateController {

    static final String NO_FX_RATE = "NO_FX_RATE";

    /** The refusals that mean "no official rate"; anything else is a real fault. */
    private static final Set<String> NO_RATE_CODES = Set.of("UNSUPPORTED_CURRENCY", NO_FX_RATE);

    /** Only a plain three-letter code is ever echoed back. */
    private static final Pattern ISO_CODE = Pattern.compile("[A-Z]{3}");

    private final ExchangeRateService rates;
    private final String expectedToken;

    public InternalExchangeRateController(ExchangeRateService rates,
                                          @Value("${innbucks.internal-api-token:}") String expectedToken) {
        this.rates = rates;
        this.expectedToken = expectedToken;
    }

    @GetMapping("/{currency}")
    @Operation(summary = "(S2S) The official (platform) exchange rate for a currency",
            description = "Units of the currency per 1 USD, as stored (scale 6). Platform scope only: "
                    + "platform ADMIN, else platform FEED; a tenant override never applies. USD is the "
                    + "base and answers 1 with source BASE. Case-insensitive.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The rate in force now",
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "ZWG", value = """
                                    {"currency":"ZWG","ratePerUsd":26.830000,
                                     "rateId":"3f6c1a52-7d0e-4b8a-9c41-2e5d8f0b7a13",
                                     "effectiveFrom":"2026-12-01T06:00:00Z","source":"ADMIN"}"""),
                            @ExampleObject(name = "USD (the base)", value = """
                                    {"currency":"USD","ratePerUsd":1,"rateId":null,
                                     "effectiveFrom":null,"source":"BASE"}""")})),
            @ApiResponse(responseCode = "401",
                    description = "X-Internal-Token missing or wrong. No body."),
            @ApiResponse(responseCode = "404",
                    description = "No official rate: the currency is not supported on this cell, "
                            + "or no platform rate is in force for it",
                    content = @Content(mediaType = "application/json", examples =
                            @ExampleObject(value = """
                                    {"currency":"ZWG","error":"NO_FX_RATE"}""")))
    })
    public ResponseEntity<Map<String, Object>> get(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable String currency) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String ccy = currency == null ? "" : currency.trim().toUpperCase(java.util.Locale.ROOT);
        if (!ISO_CODE.matcher(ccy).matches()) {
            return noRate(null);
        }
        if (SupportedCurrencies.BASE.equals(ccy)) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("currency", ccy);
            body.put("ratePerUsd", BigDecimal.ONE);
            body.put("rateId", null);
            body.put("effectiveFrom", null);
            body.put("source", "BASE");
            return ResponseEntity.ok(body);
        }
        ExchangeRate rate;
        try {
            rate = rates.currentRate(null, ccy);
        } catch (LoyaltyException e) {
            if (NO_RATE_CODES.contains(e.getCode())) {
                return noRate(ccy);
            }
            throw e;
        }
        // Platform scope cannot hold a tombstone (the service refuses one), but
        // a row with no rate must never be served as if it were a price.
        if (rate == null || rate.isCleared() || rate.getRatePerUsd() == null) {
            return noRate(ccy);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("currency", rate.getCurrency());
        body.put("ratePerUsd", rate.getRatePerUsd());
        body.put("rateId", rate.getId() == null ? null : rate.getId().toString());
        body.put("effectiveFrom", rate.getEffectiveFrom() == null ? null : rate.getEffectiveFrom().toString());
        body.put("source", rate.getSource() == null ? null : rate.getSource().name());
        return ResponseEntity.ok(body);
    }

    private static ResponseEntity<Map<String, Object>> noRate(String currency) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("currency", currency);
        body.put("error", NO_FX_RATE);
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
    }

    private boolean authorized(String presented) {
        if (expectedToken == null || expectedToken.isBlank()) {
            // No token configured: refuse all internal calls rather than fail-open.
            log.warn("Internal API token is not configured; rejecting call");
            return false;
        }
        if (presented == null) {
            return false;
        }
        // Constant-time compare — same rationale as InternalMerchantLookupController.
        return MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}

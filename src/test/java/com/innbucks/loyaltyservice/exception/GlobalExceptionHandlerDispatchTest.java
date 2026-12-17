package com.innbucks.loyaltyservice.exception;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.VoucherStatusConverter;
import com.innbucks.loyaltyservice.entity.Voucher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.format.support.FormattingConversionService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A request the client got wrong gets a 4xx, not a 500.
 *
 * <p>This is about the RESOLVER CHAIN, not about any one endpoint, which is why
 * it runs against a stub controller: {@code @ExceptionHandler} methods are
 * consulted before Spring's {@code DefaultHandlerExceptionResolver}, so
 * {@link GlobalExceptionHandler}'s {@code Exception} catch-all was shadowing
 * Spring's own status mapping for a whole family of standard MVC exceptions.
 * Every one of them — a mistyped parameter, a blank one, an absent one, the
 * wrong HTTP verb — came back as "Something went wrong on our end. Please try
 * again.", a message that invites a retry which cannot succeed, on an endpoint
 * that was working fine. Asserting the handler in isolation (as
 * {@link GlobalExceptionHandlerTest} does) cannot catch that: the bug was in
 * which handler Spring picks, so the test has to go through Spring's dispatch.
 *
 * <p>It also pins the V48 status alias end-to-end, through real parameter
 * binding rather than a direct call on the converter.
 */
class GlobalExceptionHandlerDispatchTest {

    /**
     * Stands in for the seven real endpoints that take a {@code Voucher.Status}
     * query parameter and the many that take a UUID path variable. A stub keeps
     * the test about binding and error mapping, with no security, tenancy or
     * repository setup to fail for unrelated reasons.
     */
    @RestController
    static class ProbeController {

        @GetMapping("/probe/vouchers")
        String byStatus(@RequestParam("status") Voucher.Status status) {
            return status.name();
        }

        @GetMapping("/probe/vouchers/{id}")
        String byId(@PathVariable("id") UUID id) {
            return id.toString();
        }

        @GetMapping("/probe/required")
        String required(@RequestParam("since") String since) {
            return since;
        }

        @GetMapping("/probe/locked")
        String locked() {
            throw new VoucherAttemptsLockedException(1800);
        }

        @GetMapping("/probe/lookup-limit")
        String lookupLimit() {
            throw new TooManyRequestsException(TooManyRequestsException.LOOKUP_LIMIT_EXCEEDED,
                    TooManyRequestsException.LOOKUP_LIMIT_MESSAGE, 1740);
        }

        @GetMapping("/probe/unknown-voucher")
        String unknownVoucher() {
            throw VoucherCodeGuessException.unknownCode();
        }

        @GetMapping("/probe/too-large")
        String tooLarge() {
            throw new org.springframework.web.multipart.MaxUploadSizeExceededException(1_048_576);
        }

        @GetMapping("/probe/not-multipart")
        String notMultipart() {
            throw new org.springframework.web.multipart.MultipartException("Current request is not a multipart request");
        }

        @GetMapping("/probe/with-data")
        String withData() {
            throw new LoyaltyDataException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                    "support_message_rate_limited", "Too many support messages.",
                    new com.innbucks.loyaltyservice.dto.SupportDtos.RateLimitDetail("RECIPIENT", 5, 1440));
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        // The converter is registered the same way Spring Boot registers it in
        // production (as a Converter bean feeding the MVC conversion service),
        // so the alias is exercised through real binding here.
        FormattingConversionService conversion = new DefaultFormattingConversionService();
        conversion.addConverter(new VoucherStatusConverter(new LoyaltyMetrics(new SimpleMeterRegistry())));
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setConversionService(conversion)
                .build();
    }

    @Test
    void aLiveStatusBinds() throws Exception {
        mvc.perform(get("/probe/vouchers").param("status", "PARTIALLY_USED"))
                .andExpect(status().isOk())
                .andExpect(content().string("PARTIALLY_USED"));
    }

    @Test
    void theRetiredDeliveredStatusBindsToIssued() throws Exception {
        // The console's existing tab, through the whole stack: it keeps working
        // across the deploy instead of erroring on a value V48 retired.
        mvc.perform(get("/probe/vouchers").param("status", "DELIVERED"))
                .andExpect(status().isOk())
                .andExpect(content().string("ISSUED"));
    }

    @Test
    void anUnknownStatusIs400_namingTheParameterAndTheAcceptedValues() throws Exception {
        mvc.perform(get("/probe/vouchers").param("status", "BOGUS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                // Named parameter + accepted values: a client cannot fix a
                // rejected value it is never told the shape of.
                .andExpect(jsonPath("$.message").value(
                        "Invalid value for 'status'. Accepted values: "
                                + "ISSUED, VIEWED, REDEEMED, PARTIALLY_USED, EXPIRED, REVOKED."))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void aBlankStatusIs400_andSaysWhatToDoAboutIt() throws Exception {
        // A filter UI's "All" tab naturally sends `?status=`, and this was a
        // 500 — measured, and NOT caused by the converter: an empty string
        // converts to null on both the default and the custom path (Spring's
        // enum converter factory returns null outright; TypeConverterDelegate
        // reaches the same answer for ours by catching the refusal and applying
        // its empty-enum-identifier rule), and
        // RequestParamMethodArgumentResolver then rejects a required parameter
        // that is "present but converted to null". A different exception type
        // from the unknown-value case above, hence a second handler.
        mvc.perform(get("/probe/vouchers").param("status", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value(
                        "Parameter 'status' was sent with no value. "
                                + "Give it a value, or omit the parameter entirely."))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void anAbsentRequiredParameterIs400_withADifferentMessageToABlankOne() throws Exception {
        // The two need different fixes — send it, versus stop sending it empty —
        // so they must not collapse into one message.
        mvc.perform(get("/probe/required"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Required parameter 'since' is missing."));
    }

    @Test
    void theRejectedValueIsNotEchoedBack() throws Exception {
        // It is caller-controlled, so reflecting it into the response body is a
        // gift to anyone probing for one.
        mvc.perform(get("/probe/vouchers").param("status", "<script>alert(1)</script>"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("script"))));
    }

    @Test
    void theWrongMethodIs405_andSaysWhichMethodsAreAllowed() throws Exception {
        // The path exists, the verb does not. `Allow` is the load-bearing half:
        // a 405 without it tells the caller they were wrong but never what
        // would be right, and it is what an HTTP client or generated SDK reads.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/probe/vouchers"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "GET"))
                .andExpect(jsonPath("$.code").value("405 METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.message").value(
                        "That HTTP method isn't supported on this path. Allowed: GET."));
    }

    @Test
    void aMalformedPathVariableIs400_evenWhenTheTargetIsNotAnEnum() throws Exception {
        // Same handler, non-enum branch: no accepted-values list to offer, so
        // the message just names the parameter. Previously a 500 on every
        // mistyped id in the service.
        mvc.perform(get("/probe/vouchers/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid value for 'id'."));
    }

    @Test
    void theRedeemLockout_is429_withRetryAfter_noStore_andTheSecondsInTheBody() throws Exception {
        // Picked over the generic LoyaltyException handler because it is more
        // specific — which is the whole thing this asserts: through that one it
        // would still be a 429 but with no Retry-After and data: null.
        mvc.perform(get("/probe/locked"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1800"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("VOUCHER_ATTEMPTS_LOCKED"))
                .andExpect(jsonPath("$.message").value(VoucherAttemptsLockedException.MESSAGE))
                .andExpect(jsonPath("$.data.retryAfterSeconds").value(1800));
    }

    @Test
    void aPerCallerLimit_is429_withRetryAfter_noStore_andTheSecondsInTheBody() throws Exception {
        // 2026-12-17: picked over the LoyaltyException handler, which would drop
        // the header and the data.
        mvc.perform(get("/probe/lookup-limit"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1740"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("LOOKUP_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.message")
                        .value("Too many customer lookups from this account. Please try again later."))
                .andExpect(jsonPath("$.data.retryAfterSeconds").value(1740));
    }

    @Test
    void aCountedUnknownCode_isStillTheSame404OnTheWire() throws Exception {
        mvc.perform(get("/probe/unknown-voucher"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("404 NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("voucher not found"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void aRefusalCarryingData_keepsItsDomainCode_andItsData() throws Exception {
        // LoyaltyDataException extends LoyaltyException, so the generic handler
        // would also match it — and would answer with data: null. Spring must
        // pick the more specific one, or a rate-limited agent is never told
        // which limit they hit.
        mvc.perform(get("/probe/with-data"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("support_message_rate_limited"))
                .andExpect(jsonPath("$.data.scope").value("RECIPIENT"))
                .andExpect(jsonPath("$.data.limit").value(5))
                .andExpect(jsonPath("$.data.windowMinutes").value(1440));
    }

    @Test
    void anUploadOverTheMultipartLimit_is413_notA500() throws Exception {
        // Voucher lists (V73) and the shop CSV upload: the servlet refuses the
        // file before any controller runs, and the catch-all answered a 500.
        mvc.perform(get("/probe/too-large"))
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("413 CONTENT_TOO_LARGE"))
                .andExpect(jsonPath("$.message").value("The uploaded file is too large. Split it into smaller files."));
    }

    @Test
    void aRequestThatIsNotMultipart_is400_notA500() throws Exception {
        mvc.perform(get("/probe/not-multipart"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message")
                        .value("Send the file as multipart/form-data, with the file in the `file` part."));
    }
}

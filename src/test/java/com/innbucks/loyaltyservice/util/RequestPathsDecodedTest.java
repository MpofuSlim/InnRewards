package com.innbucks.loyaltyservice.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-81: the log mask recognises a path segment or a query parameter by its
 * DECODED text, the way Spring reads the request, so percent-encoding a letter
 * of {@code codes} or {@code q} no longer prints a voucher code. What is printed
 * stays the raw request, segment for segment.
 */
class RequestPathsDecodedTest {

    private static final String CODE = "4829137605128368";

    @Test
    void anEncodedMarkerSegment_stillMasksTheCode() {
        assertThat(RequestPaths.forLog("/loyalty/vouchers/%63odes/" + CODE + "/viewed"))
                .isEqualTo("/loyalty/vouchers/%63odes/****/viewed");
        assertThat(RequestPaths.forLog("/loyalty/%76ouchers/codes/" + CODE + "/viewed"))
                .doesNotContain(CODE);
        assertThat(RequestPaths.forLog("/loyalty/reports/vouchers/%64etail/" + CODE))
                .isEqualTo("/loyalty/reports/vouchers/%64etail/****");
        assertThat(RequestPaths.forLog("/loyalty/vouchers/codes;x=1/" + CODE + "/viewed"))
                .doesNotContain(CODE);
    }

    @Test
    void anEncodedParameterName_stillMasksItsValue() {
        assertThat(RequestPaths.queryForLog("%71=" + CODE + "&page=0")).isEqualTo("%71=***&page=0");
        assertThat(RequestPaths.queryForLog("%63ode=" + CODE)).isEqualTo("%63ode=***");
        assertThat(RequestPaths.queryForLog("ph%6Fne=0771234567")).isEqualTo("ph%6Fne=***");
        assertThat(RequestPaths.queryForLog("PHONE=0771234567")).isEqualTo("PHONE=***");
    }

    @Test
    void anIdOnTheDetail_andOrdinaryPaths_printAsBefore() {
        String byId = "/loyalty/reports/vouchers/%64etail/c1b7e9f0-9012-3456-0123-456789012345";
        assertThat(RequestPaths.forLog(byId)).isEqualTo(byId);
        assertThat(RequestPaths.forLog("/loyalty/vouchers/users/by-phone/%2B263771234567/active"))
                .isEqualTo("/loyalty/vouchers/users/by-phone/%2B263771234567/active");
        assertThat(RequestPaths.forLog("/loyalty/vouchers/codes/")).isEqualTo("/loyalty/vouchers/codes/");
    }
}

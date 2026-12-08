package com.innbucks.loyaltyservice.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No voucher code in anything that logs a request path (FC-79). A code is a
 * bearer credential, and two endpoints carry one in the path while the voucher
 * report's search box carries one in {@code ?q=}.
 */
class RequestPathsTest {

    private static final String CODE = "4829137605128368";

    @Test
    void theViewedReceipt_losesItsCode() {
        assertThat(RequestPaths.forLog("/loyalty/vouchers/codes/" + CODE + "/viewed"))
                .isEqualTo("/loyalty/vouchers/codes/****/viewed")
                .doesNotContain(CODE);
    }

    @Test
    void aGroupedOrEncodedCode_isMaskedToo() {
        assertThat(RequestPaths.forLog("/loyalty/vouchers/codes/4829%201376%200512%208368/viewed"))
                .isEqualTo("/loyalty/vouchers/codes/****/viewed");
        assertThat(RequestPaths.forLog("/loyalty/vouchers/codes/4829-1376-0512-8368/viewed"))
                .isEqualTo("/loyalty/vouchers/codes/****/viewed");
        assertThat(RequestPaths.forLog("/foundry/loyalty/vouchers/codes/K7M2PQ9XR4TB/viewed"))
                .isEqualTo("/foundry/loyalty/vouchers/codes/****/viewed");
    }

    @Test
    void theVoucherDetail_byCode_isMasked_butByIdKeepsTheId() {
        assertThat(RequestPaths.forLog("/loyalty/reports/vouchers/detail/" + CODE))
                .isEqualTo("/loyalty/reports/vouchers/detail/****");
        assertThat(RequestPaths.forLog("/loyalty/reports/vouchers/detail/2615-2073-8705-4439"))
                .isEqualTo("/loyalty/reports/vouchers/detail/****");
        String byId = "/loyalty/reports/vouchers/detail/c1b7e9f0-9012-3456-0123-456789012345";
        assertThat(RequestPaths.forLog(byId)).isEqualTo(byId);
    }

    @Test
    void otherPaths_areUnchanged() {
        for (String path : new String[] {
                "/loyalty/vouchers/redeem",
                "/loyalty/vouchers/users/by-phone/%2B263771234567/active",
                "/loyalty/vouchers/c1b7e9f0-9012-3456-0123-456789012345/transfer",
                "/loyalty/vouchers/purchase/VCH-4F9A1C22B7D3",
                "/loyalty/reports/vouchers/tenant"}) {
            assertThat(RequestPaths.forLog(path)).as(path).isEqualTo(path);
        }
        assertThat(RequestPaths.forLog(null)).isNull();
        assertThat(RequestPaths.forLog("")).isEmpty();
    }

    @Test
    void theReportSearch_andACodeParameter_areMasked() {
        assertThat(RequestPaths.queryForLog("status=ISSUED&q=" + CODE + "&page=0"))
                .isEqualTo("status=ISSUED&q=***&page=0");
        assertThat(RequestPaths.queryForLog("q=4829+1376&size=20")).isEqualTo("q=***&size=20");
        assertThat(RequestPaths.queryForLog("code=" + CODE)).isEqualTo("code=***");
        assertThat(RequestPaths.queryForLog("voucherCode=" + CODE)).isEqualTo("voucherCode=***");
    }

    @Test
    void aParameterThatOnlyEndsInCode_staysReadable() {
        assertThat(RequestPaths.queryForLog("tenantCode=simbisa&outletCode=HARARE-01"))
                .isEqualTo("tenantCode=simbisa&outletCode=HARARE-01");
        assertThat(RequestPaths.queryForLog("seq=4&faq=1")).isEqualTo("seq=4&faq=1");
    }

    @Test
    void personalData_isStillMasked_asBefore() {
        assertThat(RequestPaths.queryForLog("phone=%2B263771234567&from=2026-09-01"))
                .isEqualTo("phone=***&from=2026-09-01");
        assertThat(RequestPaths.queryForLog("assigneePhone=0771234567")).isEqualTo("assigneePhone=***");
        assertThat(RequestPaths.queryForLog("token=abc&otp=123456")).isEqualTo("token=***&otp=***");
    }

    @Test
    void pathAndQuery_together() {
        assertThat(RequestPaths.forLog("/loyalty/reports/vouchers/detail/" + CODE, "q=" + CODE))
                .isEqualTo("/loyalty/reports/vouchers/detail/****?q=***")
                .doesNotContain(CODE);
        assertThat(RequestPaths.forLog("/loyalty/vouchers/redeem", null)).isEqualTo("/loyalty/vouchers/redeem");
    }
}

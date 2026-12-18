package com.innbucks.loyaltyservice.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Counters for what a caller is shown about OTHER people (2026-12-17, bot-abuse
 * batch 5, "Customer phones on the shop report, and vouchers that are not
 * yours" in CLAUDE.md). Every series is registered at 0, so {@code increase()}
 * sees the first one.
 *
 * <ul>
 *   <li>{@code loyalty.report.shop_points.phones{caller, outcome}}: one per call
 *       of {@code GET /loyalty/reports/points/shop/{shopId}}. {@code caller} is
 *       {@code pos_key} (a till's API-key token), {@code cashier} (a SHOP_USER
 *       signed in as a person) or {@code staff} (shop and merchant admins,
 *       SUPER_ADMIN, read-only platform access); {@code outcome} is
 *       {@code whole} or {@code masked}. {@code caller=pos_key} above 0 says a
 *       till integration calls the report.</li>
 *   <li>{@code loyalty.voucher.not_owner_hidden{endpoint}}: a customer named a
 *       voucher that exists but is not theirs and was answered as if it did not
 *       exist ({@code redeem}, {@code transfer}, {@code viewed}). A burst from
 *       one customer is someone probing codes or ids.</li>
 * </ul>
 *
 * <p>Its own component, so the two features add no constructor argument to the
 * services that were already built by hand in tests.
 */
@Component
public class DataExposureMetrics {

    public static final String SHOP_REPORT_PHONES = "loyalty.report.shop_points.phones";
    public static final String VOUCHER_NOT_OWNER_HIDDEN = "loyalty.voucher.not_owner_hidden";

    public static final String CALLER_POS_KEY = "pos_key";
    public static final String CALLER_CASHIER = "cashier";
    public static final String CALLER_STAFF = "staff";
    public static final String OUTCOME_WHOLE = "whole";
    public static final String OUTCOME_MASKED = "masked";

    public static final String ENDPOINT_REDEEM = "redeem";
    public static final String ENDPOINT_TRANSFER = "transfer";
    public static final String ENDPOINT_VIEWED = "viewed";

    private final MeterRegistry registry;

    public DataExposureMetrics(MeterRegistry registry) {
        this.registry = registry;
        // Only the pairs that can happen: staff always see whole phones, a
        // cashier always masked ones, a POS key either (the per-host switch).
        shopReportPhones(CALLER_STAFF, OUTCOME_WHOLE);
        shopReportPhones(CALLER_CASHIER, OUTCOME_MASKED);
        shopReportPhones(CALLER_POS_KEY, OUTCOME_WHOLE);
        shopReportPhones(CALLER_POS_KEY, OUTCOME_MASKED);
        for (String endpoint : List.of(ENDPOINT_REDEEM, ENDPOINT_TRANSFER, ENDPOINT_VIEWED)) {
            voucherNotOwnerHidden(endpoint);
        }
    }

    private Counter shopReportPhones(String caller, String outcome) {
        return Counter.builder(SHOP_REPORT_PHONES)
                .description("Calls of the per-shop points report, by who asked and whether phones were masked")
                .tag("caller", caller)
                .tag("outcome", outcome)
                .register(registry);
    }

    private Counter voucherNotOwnerHidden(String endpoint) {
        return Counter.builder(VOUCHER_NOT_OWNER_HIDDEN)
                .description("A customer named someone else's voucher and was answered as for an unknown one")
                .tag("endpoint", endpoint)
                .register(registry);
    }

    public void incShopReportPhones(String caller, boolean masked) {
        shopReportPhones(caller, masked ? OUTCOME_MASKED : OUTCOME_WHOLE).increment();
    }

    public void incVoucherNotOwnerHidden(String endpoint) {
        voucherNotOwnerHidden(endpoint).increment();
    }
}

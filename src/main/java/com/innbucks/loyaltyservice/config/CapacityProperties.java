package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code loyalty.capacity.*}: bounds that keep one caller, or one backlog, from
 * taking the single loyalty pod down (2026-12-17, "Outage risks are bounded:
 * exports, caps, lock waits, sweeps, order purge" in CLAUDE.md). Bot-abuse
 * batch 4.
 *
 * <p>Fields are BOXED with defaults applied here, so a missing key never binds
 * as 0 or OFF. A negative number fails the boot; where 0 has a meaning it is
 * said below.
 *
 * @param exportMaxConcurrent         CSV exports running at once on one replica (2). Over it: {@code 429 EXPORT_BUSY}.
 * @param exportMaxPerCaller          CSV exports one caller may run at once (1).
 * @param exportMaxRows               the most data rows one CSV export writes (100,000); past it the file stops
 *                                    and the response carries {@code X-Export-Truncated: true}. At least 1.
 * @param exportPageSize              rows per page, each page its own short read transaction (500). 1 to 5,000.
 * @param exportStatementTimeout      {@code SET LOCAL statement_timeout} for every export query (30s). At least 1s.
 * @param exportRetryAfterSeconds     {@code Retry-After} of {@code EXPORT_BUSY} (30). At least 1.
 * @param maxActiveRules              ACTIVE rules per (tenant, merchant or tenant-wide, transaction type) (20);
 *                                    the next create is {@code 409 RULE_LIMIT_REACHED}. 1 to
 *                                    {@link #APPLICABLE_FETCH_LIMIT}, the most the earn path reads per scope.
 * @param maxActiveCampaigns          campaigns not yet ended per (tenant, merchant or tenant-wide) (20); the next
 *                                    create is {@code 409 CAMPAIGN_LIMIT_REACHED}. 1 to
 *                                    {@link #APPLICABLE_FETCH_LIMIT}.
 * @param maxMerchantsPerOrganization merchants one organization may own (50); the next create is
 *                                    {@code 409 MERCHANT_LIMIT_REACHED}. 0 = no cap. SUPER_ADMIN is exempt.
 * @param voucherOrderRetentionDays   days after an UNPAID voucher purchase order's deadline before the purge
 *                                    deletes it (30). At least 7: a late electronic confirmation is still
 *                                    honoured while the order exists.
 * @param voucherOrderPurgeEnabled    the purge job runs (true).
 * @param voucherOrderPurgeBatchSize  rows per purge batch, each its own short transaction (500).
 * @param voucherOrderPurgeMaxBatches batches per run (200); the rest drains on later runs.
 * @param voucherOrderMaxOpenPerCaller unpaid, unexpired voucher orders one creating account may hold (10);
 *                                    0 = no cap. {@code 429 VOUCHER_ORDER_LIMIT_REACHED} when enforced.
 * @param voucherOrderMaxOpenPerPayer unpaid, unexpired voucher orders one payer phone may hold (10); 0 = no cap.
 * @param voucherOrderPosKeyMode      the two caps for a till's POS key (watch): a partner surface.
 * @param voucherOrderStaffMode       the two caps for every other caller, people on the Foundry portal or
 *                                    a till signed in as a person (enforce).
 * @param refusalEvidencePerHour      EXPIRED / REVOKED / ALREADY_REDEEMED voucher refusals one caller may record
 *                                    per hour (20); past it the same answer is given and no row is written.
 *                                    0 = no cap.
 * @param sweepPageSize               rows per page of the voucher and pending-user expiry sweeps (500), each
 *                                    page its own short transaction. 1 to 5,000.
 * @param sweepMaxPages               pages per sweep run (200); the rest is swept on the next run.
 */
@ConfigurationProperties("loyalty.capacity")
public record CapacityProperties(Integer exportMaxConcurrent,
                                 Integer exportMaxPerCaller,
                                 Integer exportMaxRows,
                                 Integer exportPageSize,
                                 Duration exportStatementTimeout,
                                 Integer exportRetryAfterSeconds,
                                 Integer maxActiveRules,
                                 Integer maxActiveCampaigns,
                                 Integer maxMerchantsPerOrganization,
                                 Integer voucherOrderRetentionDays,
                                 Boolean voucherOrderPurgeEnabled,
                                 Integer voucherOrderPurgeBatchSize,
                                 Integer voucherOrderPurgeMaxBatches,
                                 Integer voucherOrderMaxOpenPerCaller,
                                 Integer voucherOrderMaxOpenPerPayer,
                                 LimitMode voucherOrderPosKeyMode,
                                 LimitMode voucherOrderStaffMode,
                                 Integer refusalEvidencePerHour,
                                 Integer sweepPageSize,
                                 Integer sweepMaxPages) {

    /**
     * The most rules (and campaigns) the earn path reads for ONE scope (the
     * merchant's own, and the tenant-wide ones), whatever is stored:
     * {@code LoyaltyRuleRepository.findApplicable} and
     * {@code CampaignRepository.findActive}. The create caps may not exceed it,
     * so a scope within its cap is read whole.
     */
    public static final int APPLICABLE_FETCH_LIMIT = 100;

    public CapacityProperties {
        exportMaxConcurrent = orDefault(exportMaxConcurrent, 2);
        exportMaxPerCaller = orDefault(exportMaxPerCaller, 1);
        exportMaxRows = orDefault(exportMaxRows, 100_000);
        exportPageSize = orDefault(exportPageSize, 500);
        exportStatementTimeout = exportStatementTimeout == null ? Duration.ofSeconds(30) : exportStatementTimeout;
        exportRetryAfterSeconds = orDefault(exportRetryAfterSeconds, 30);
        maxActiveRules = orDefault(maxActiveRules, 20);
        maxActiveCampaigns = orDefault(maxActiveCampaigns, 20);
        maxMerchantsPerOrganization = orDefault(maxMerchantsPerOrganization, 50);
        voucherOrderRetentionDays = orDefault(voucherOrderRetentionDays, 30);
        voucherOrderPurgeEnabled = voucherOrderPurgeEnabled == null ? Boolean.TRUE : voucherOrderPurgeEnabled;
        voucherOrderPurgeBatchSize = orDefault(voucherOrderPurgeBatchSize, 500);
        voucherOrderPurgeMaxBatches = orDefault(voucherOrderPurgeMaxBatches, 200);
        voucherOrderMaxOpenPerCaller = orDefault(voucherOrderMaxOpenPerCaller, 10);
        voucherOrderMaxOpenPerPayer = orDefault(voucherOrderMaxOpenPerPayer, 10);
        voucherOrderPosKeyMode = voucherOrderPosKeyMode == null ? LimitMode.WATCH : voucherOrderPosKeyMode;
        voucherOrderStaffMode = voucherOrderStaffMode == null ? LimitMode.ENFORCE : voucherOrderStaffMode;
        refusalEvidencePerHour = orDefault(refusalEvidencePerHour, 20);
        sweepPageSize = orDefault(sweepPageSize, 500);
        sweepMaxPages = orDefault(sweepMaxPages, 200);

        atLeast("export-max-concurrent", exportMaxConcurrent, 1);
        atLeast("export-max-per-caller", exportMaxPerCaller, 1);
        atLeast("export-max-rows", exportMaxRows, 1);
        between("export-page-size", exportPageSize, 1, 5_000);
        if (exportStatementTimeout.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IllegalArgumentException("loyalty.capacity.export-statement-timeout must be at least 1s");
        }
        atLeast("export-retry-after-seconds", exportRetryAfterSeconds, 1);
        between("max-active-rules", maxActiveRules, 1, APPLICABLE_FETCH_LIMIT);
        between("max-active-campaigns", maxActiveCampaigns, 1, APPLICABLE_FETCH_LIMIT);
        atLeast("max-merchants-per-organization", maxMerchantsPerOrganization, 0);
        atLeast("voucher-order-retention-days", voucherOrderRetentionDays, 7);
        atLeast("voucher-order-purge-batch-size", voucherOrderPurgeBatchSize, 1);
        atLeast("voucher-order-purge-max-batches", voucherOrderPurgeMaxBatches, 1);
        atLeast("voucher-order-max-open-per-caller", voucherOrderMaxOpenPerCaller, 0);
        atLeast("voucher-order-max-open-per-payer", voucherOrderMaxOpenPerPayer, 0);
        atLeast("refusal-evidence-per-hour", refusalEvidencePerHour, 0);
        between("sweep-page-size", sweepPageSize, 1, 5_000);
        atLeast("sweep-max-pages", sweepMaxPages, 1);
    }

    /** Every default. */
    public static CapacityProperties defaults() {
        return new CapacityProperties(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null);
    }

    private static Integer orDefault(Integer value, int fallback) {
        return value == null ? fallback : value;
    }

    private static void atLeast(String key, int value, int min) {
        if (value < min) {
            throw new IllegalArgumentException("loyalty.capacity." + key + " must be at least " + min);
        }
    }

    private static void between(String key, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException("loyalty.capacity." + key + " must be between " + min + " and " + max);
        }
    }
}

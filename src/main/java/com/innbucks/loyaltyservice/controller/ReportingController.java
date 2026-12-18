package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.dto.VoucherReportDtos.VoucherDetail;
import com.innbucks.loyaltyservice.dto.VoucherReportDtos.VoucherReport;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.security.PartnerVoucherCodes;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.ExportAuditService;
import com.innbucks.loyaltyservice.service.ReportingService;
import com.innbucks.loyaltyservice.service.SuperAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@Slf4j
@RequestMapping("/loyalty/reports")
@Tag(name = "Reporting",
     description = "Read-only dashboards and analytics. Different scopes for different audiences: " +
                   "/operator (platform-wide, no tenant header needed), /tenant (current tenant), " +
                   "/merchant/{id} (one merchant), /user/{id} (SuperApp dashboard). Plus transaction-mix, " +
                   "fraud, and CSV export endpoints.")
public class ReportingController {

    /** The code rule on the customer dashboards (FC-79), one sentence for both. */
    private static final String VOUCHER_CODES_OF_OWN_MERCHANTS =
            "A MERCHANT_ADMIN or SHOP_ADMIN sees the `code` of an active voucher only when it is a voucher of a "
            + "merchant it administers: another merchant's voucher is listed with `code` null. SUPER_ADMIN "
            + "sees every code." + PartnerVoucherCodes.DOC;

    private final ReportingService reporting;
    private final SuperAppService superApp;
    private final TenantContext tenantContext;
    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz;
    private final com.innbucks.loyaltyservice.security.VoucherCodeVisibility codeVisibility;

    // Per-caller lookup budget (2026-12-17). Setter-injected so a controller built
    // by hand in a unit test keeps working with no budget.
    private com.innbucks.loyaltyservice.service.LookupBudget lookupBudget =
            com.innbucks.loyaltyservice.service.LookupBudget.off();

    @org.springframework.beans.factory.annotation.Autowired
    public void setLookupBudget(com.innbucks.loyaltyservice.service.LookupBudget lookupBudget) {
        this.lookupBudget = lookupBudget;
    }

    // The exports off-switch (2026-12-18). Setter-injected: a controller built by
    // hand in a unit test checks nothing.
    private com.innbucks.loyaltyservice.service.KillSwitches killSwitches =
            com.innbucks.loyaltyservice.service.KillSwitches.allOpen();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setKillSwitches(com.innbucks.loyaltyservice.service.KillSwitches killSwitches) {
        this.killSwitches = killSwitches == null
                ? com.innbucks.loyaltyservice.service.KillSwitches.allOpen() : killSwitches;
    }

    // CSV exports at once (2026-12-17). Setter-injected like the budget above;
    // a controller built by hand lets every export through.
    private com.innbucks.loyaltyservice.service.ExportGate exportGate =
            com.innbucks.loyaltyservice.service.ExportGate.unlimited();

    @org.springframework.beans.factory.annotation.Autowired
    public void setExportGate(com.innbucks.loyaltyservice.service.ExportGate exportGate) {
        this.exportGate = exportGate;
    }

    // Who exported what (V87, 2026-12-18). Setter-injected like the gate above;
    // a controller built by hand records nothing.
    private ExportAuditService exportAudit = ExportAuditService.off();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setExportAudit(ExportAuditService exportAudit) {
        this.exportAudit = exportAudit == null ? ExportAuditService.off() : exportAudit;
    }

    public ReportingController(ReportingService reporting, SuperAppService superApp,
                               TenantContext tenantContext,
                               com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz,
                               com.innbucks.loyaltyservice.security.VoucherCodeVisibility codeVisibility) {
        this.reporting = reporting;
        this.superApp = superApp;
        this.tenantContext = tenantContext;
        this.merchantAuthz = merchantAuthz;
        this.codeVisibility = codeVisibility;
    }

    /** Resolves the tenant AND enforces the caller administers {@code merchantId}
     *  (object-level authz for merchant-scoped reports). Returns the tenant id. */
    private UUID merchantAuthzTenant(UUID merchantId) {
        UUID tenantId = tenantContext.requireTenantId();
        merchantAuthz.requireCallerMayReadMerchant(tenantId, merchantId);
        return tenantId;
    }

    /**
     * The merchants a tenant-wide report may include for this caller: a
     * {@code merchantId} the caller names is ownership-checked (403
     * NOT_MERCHANT_OWNER for a sibling's) and becomes the whole scope; with none
     * named, the caller's readable merchants ({@code null} = every merchant, for
     * SUPER_ADMIN and the tenant/platform admin roles).
     */
    /** A voucher report as this caller may see it: a partner voucher's last 4
     *  only for that merchant's own staff (FC-79, {@code readable} as
     *  {@link MerchantAuthz#readableMerchants} gives it; {@code null} keeps none),
     *  and no codes for read-only platform access
     *  ({@link ReportsPermissions#codesWithheld()}). */
    private static VoucherReport forCaller(VoucherReport report, java.util.Set<UUID> readable) {
        return report.mapRows(d -> forCaller(d, readable));
    }

    /** One voucher row or detail as this caller may see it — see {@link #forCaller(VoucherReport, java.util.Set)}. */
    private static VoucherDetail forCaller(VoucherDetail detail, java.util.Set<UUID> readable) {
        VoucherDetail shaped = PartnerVoucherCodes.last4Shown(readable, detail.merchantId())
                ? detail : detail.withoutLast4();
        return ReportsPermissions.codesWithheld() ? shaped.withoutCode() : shaped;
    }

    private java.util.Set<UUID> reportScope(UUID tenantId, UUID merchantId) {
        if (merchantId != null) {
            merchantAuthz.requireCallerMayReadMerchant(tenantId, merchantId);
            return java.util.Set.of(merchantId);
        }
        return merchantAuthz.readableMerchants(tenantId);
    }

    /** A merchant or shop named in the report filters must be the caller's. */
    private void requireFilterOwnership(UUID tenantId, com.innbucks.loyaltyservice.dto.VoucherReportFilters f) {
        if (f == null) return;
        if (f.shopId() != null) merchantAuthz.requireCallerMayReadShop(tenantId, f.shopId());
        if (f.merchantId() != null) merchantAuthz.requireCallerMayReadMerchant(tenantId, f.merchantId());
    }

    /** Resolves the tenant AND enforces the caller may access {@code shopId}. */
    private UUID shopAuthzTenant(UUID shopId) {
        UUID tenantId = tenantContext.requireTenantId();
        merchantAuthz.requireCallerMayReadShop(tenantId, shopId);
        return tenantId;
    }

    @GetMapping("/operator")
    @Operation(summary = "Operator dashboard (platform-wide)",
            description = "Cross-tenant aggregates for the platform operator: total tenants, active " +
                          "merchants, transactions/vouchers/points today, fraud attempts in last 24h, " +
                          "invoice and voucher-expiry counts. No tenant header required."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Operator dashboard",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Operator dashboard", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Operator dashboard retrieved successfully",
                                      "data": {
                                        "totalTenants": 14,
                                        "activeMerchants": 132,
                                        "transactionsToday": 4821,
                                        "vouchersIssuedToday": 612,
                                        "vouchersRedeemedToday": 388,
                                        "pointsIssuedToday": 152340.0000,
                                        "pointsRedeemedToday": 47820.0000,
                                        "fraudAttempts24h": 27,
                                        "invoicesPending": 23,
                                        "invoicesPaid": 411,
                                        "expiringIn7Days": 84,
                                        "expiringIn30Days": 921
                                      }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasRole('SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    @NoResourceCheck(NoResourceCheck.PLATFORM_ONLY)
    public ResponseEntity<ApiResult<Dtos.OperatorDashboard>> operator() {
        Dtos.OperatorDashboard data = reporting.operator();
        return ResponseEntity.ok(ApiResult.ok("Operator dashboard retrieved successfully", data));
    }

    @GetMapping("/tenant")
    @Operation(summary = "Tenant dashboard",
            description = "Per-tenant rollup for the current X-Tenant-Id: merchants, active campaigns, " +
                          "outstanding/expired vouchers, total wallet balance, pending invoices." + "\n\n**Scope:** a MERCHANT_ADMIN sees only the merchants its organization owns, a SHOP_ADMIN only the merchant on its token; SUPER_ADMIN sees the whole tenant."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Tenant dashboard",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Tenant dashboard", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Tenant dashboard retrieved successfully",
                                      "data": {
                                        "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "merchants": 24,
                                        "activeCampaigns": 3,
                                        "vouchersOutstanding": 1842,
                                        "vouchersExpired": 305,
                                        "totalWalletBalance": 4218750.0000,
                                        "invoicesPending": 4
                                      }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<Dtos.TenantDashboard>> tenant() {
        UUID tenantId = tenantContext.requireTenantId();
        Dtos.TenantDashboard data = reporting.tenant(tenantId, merchantAuthz.readableMerchants(tenantId));
        return ResponseEntity.ok(ApiResult.ok("Tenant dashboard retrieved successfully", data));
    }

    @GetMapping("/merchants/full")
    @Operation(summary = "Merchant 360 report — every merchant under the tenant, fully detailed",
            description = "One row per merchant under the current X-Tenant-Id, carrying everything an " +
                          "operator needs in a single call: identity + configuration (category, currency, " +
                          "billing cycle, status, admin email, fee schedules), every shop, the rules that " +
                          "apply to the merchant (its own overrides plus tenant-global templates), " +
                          "campaigns, lifetime points activity (issued/redeemed/net outstanding, " +
                          "transaction count + per-type mix, first/last activity), lifetime voucher " +
                          "activity (status breakdown, face values, last-30-days movement), the full " +
                          "billing picture (per-status invoice counts, total billed/paid/outstanding, " +
                          "next invoice date, current-period fee estimate, 12 most recent invoices " +
                          "inline), and headline stats (shops, unique customers, fraud alerts, vouchers " +
                          "expiring soon).\n\n" +
                          "**Visibility is ownership-scoped**: SUPER_ADMIN / TENANT_ADMIN / " +
                          "PLATFORM_ADMIN see every merchant in the tenant; a MERCHANT_ADMIN sees only " +
                          "merchants their organization owns; SHOP_ADMIN sees only the " +
                          "merchant pinned in their token. Out-of-scope merchants are absent rather " +
                          "than 403 — the list is \"everything you administer\". Paginated (name-ordered); " +
                          "page numbers are per-caller stable. Requires X-Tenant-Id."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Detailed merchant reports returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Merchant 360 page", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Merchant reports retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "name": "Innbucks Westgate",
                                            "category": "Coffee",
                                            "currency": "USD",
                                            "billingCycle": "MONTHLY",
                                            "status": "ACTIVE",
                                            "organizationId": "7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e5f",
                                            "createdAt": "2026-01-12T08:30:00Z",
                                            "feeIssued":   { "type": "FIXED_PLUS_PERCENTAGE", "fixed": 0.30, "percentage": 2.5 },
                                            "feeRedeemed": { "type": "FIXED",                 "fixed": 0.10, "percentage": 0   },
                                            "loyaltyRuleId": null,
                                            "feeWaived": false,
                                            "feeWaivedReason": null,
                                            "shops": [
                                              {
                                                "id": "11111111-aaaa-bbbb-cccc-222222222222",
                                                "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                                "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                                "name": "Innbucks Westgate Mall",
                                                "address": "Westgate Shopping Centre, Harare",
                                                "status": "ACTIVE",
                                                "createdAt": "2026-01-12T09:00:00Z"
                                              }
                                            ],
                                            "rules": [
                                              {
                                                "id": "77777777-1111-2222-3333-444444444444",
                                                "scope": "MERCHANT",
                                                "transactionType": "PURCHASE",
                                                "pointsPerUnit": 1.000000,
                                                "multiplier": 1.0000,
                                                "maxPointsPerTxn": 500.0000,
                                                "pocket": "default",
                                                "active": true,
                                                "startsAt": null,
                                                "endsAt": null
                                              }
                                            ],
                                            "campaigns": [
                                              {
                                                "id": "88888888-1111-2222-3333-444444444444",
                                                "name": "Double points December",
                                                "transactionType": "PURCHASE",
                                                "multiplier": 2.0000,
                                                "active": true,
                                                "startsAt": "2026-12-01T00:00:00Z",
                                                "endsAt": "2026-12-31T23:59:59Z",
                                                "matchedTransactions": 1842
                                              }
                                            ],
                                            "points": {
                                              "issuedAllTime": 184200.0000,
                                              "redeemedAllTime": 121500.0000,
                                              "netOutstanding": 62700.0000,
                                              "transactionCount": 5231,
                                              "transactionsByType": { "PURCHASE": 4110, "REDEMPTION": 1121 },
                                              "firstTransactionAt": "2026-01-15T10:11:12Z",
                                              "lastTransactionAt": "2026-07-08T07:45:00Z"
                                            },
                                            "vouchers": {
                                              "total": 412,
                                              "byStatus": { "ISSUED": 65, "VIEWED": 12, "REDEEMED": 310, "EXPIRED": 30, "REVOKED": 7 },
                                              "valueIssuedAllTime": 10300.0000,
                                              "valueRedeemedAllTime": 7150.0000,
                                              "issuedLast30Days": 38,
                                              "redeemedLast30Days": 22
                                            },
                                            "invoices": {
                                              "total": 14,
                                              "pending": 1,
                                              "paid": 12,
                                              "overdue": 1,
                                              "cancelled": 0,
                                              "totalBilled": 1260.5000,
                                              "totalPaid": 1100.0000,
                                              "outstandingAmount": 160.5000,
                                              "nextInvoiceDate": "2026-08-01",
                                              "estimatedCurrentPeriodFees": 42.1500,
                                              "recentInvoices": [
                                                {
                                                  "id": "99999999-1111-2222-3333-444444444444",
                                                  "invoiceNumber": "INV-1751925600000-4821",
                                                  "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                                  "periodStart": "2026-06-01",
                                                  "periodEnd": "2026-06-30",
                                                  "pointsIssued": 30100.0000,
                                                  "pointsRedeemed": 18700.0000,
                                                  "vouchersIssued": 61,
                                                  "vouchersRedeemed": 44,
                                                  "totalAmount": 96.4000,
                                                  "currency": "USD",
                                                  "status": "PENDING",
                                                  "paidAt": null
                                                }
                                              ]
                                            },
                                            "stats": {
                                              "shopCount": 3,
                                              "activeShopCount": 3,
                                              "uniqueCustomers": 1874,
                                              "fraudAlerts30Days": 0,
                                              "activeCampaigns": 1,
                                              "vouchersExpiringIn30Days": 5
                                            }
                                          }
                                        ],
                                        "page": 0,
                                        "size": 20,
                                        "totalElements": 1,
                                        "totalPages": 1,
                                        "first": true,
                                        "last": true
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Missing or invalid bearer token"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Caller's role may not access reporting, or the X-Tenant-Id membership check failed",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "Not a member", value = """
                                    {
                                      "code": "403 FORBIDDEN",
                                      "message": "You don't have permission to do that.",
                                      "data": null
                                    }
                                    """)))
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','TENANT_ADMIN','PLATFORM_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<PageResponse<Dtos.MerchantFullReport>>> merchantsFull(
            @ParameterObject Pageable pageable) {
        PageResponse<Dtos.MerchantFullReport> data = PageResponse.from(
                reporting.merchantFullReports(tenantContext.requireTenantId(), pageable));
        return ResponseEntity.ok(ApiResult.ok("Merchant reports retrieved successfully", data));
    }

    @GetMapping("/merchant/{id}")
    @Operation(summary = "Merchant dashboard",
            description = "Per-merchant operational view: redemptions today, vouchers issued/redeemed, points " +
                          "issued/redeemed, fraud alerts in last 24h, next invoice date and estimated amount."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Merchant dashboard",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Merchant dashboard", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Merchant dashboard retrieved successfully",
                                      "data": {
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "redemptionsToday": 38,
                                        "vouchersIssued": 612,
                                        "vouchersRedeemed": 388,
                                        "pointsIssued": 12500.0000,
                                        "pointsRedeemed": 4300.0000,
                                        "fraudAlerts24h": 2,
                                        "nextInvoiceDate": "2026-06-01",
                                        "estimatedInvoice": 245.50
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    // Also the answer for a merchant in ANOTHER tenant: the authz
                    // lookup is tenant-scoped, so its existence is never confirmed.
                    description = "No such merchant in this tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "merchant not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Caller does not administer this merchant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not the owner", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<Dtos.MerchantDashboard>> merchant(@PathVariable UUID id) {
        UUID tenantId = tenantContext.requireTenantId();
        merchantAuthz.requireCallerMayReadMerchant(tenantId, id);
        Dtos.MerchantDashboard data = reporting.merchant(tenantId, id);
        return ResponseEntity.ok(ApiResult.ok("Merchant dashboard retrieved successfully", data));
    }

    @GetMapping("/user/{id}")
    @Operation(summary = "SuperApp user dashboard",
            description = "Customer-facing dashboard: total points across all wallets, the wallet list, " +
                          "active vouchers, and recent transactions. The {id} is the LoyaltyUser UUID, not " +
                          "the user-service userId. Requires X-Tenant-Id and only resolves a user that " +
                          "belongs to that tenant — a request for a user in another tenant is rejected with " +
                          "403 CROSS_TENANT (SUPER_ADMIN may target any tenant via the header). " +
                          VOUCHER_CODES_OF_OWN_MERCHANTS)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "User dashboard",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "User dashboard", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "User dashboard retrieved successfully",
                                      "data": {
                                        "userId": "d2c8f0a1-0123-4567-1234-567890123456",
                                        "totalPoints": 5300.0000,
                                        "wallets": [
                                          {
                                            "id": "w1a2b3c4-d5e6-f708-1929-3a4b5c6d7e8f",
                                            "userId": "d2c8f0a1-0123-4567-1234-567890123456",
                                            "label": "Main",
                                            "type": "STANDARD",
                                            "pocket": "MAIN",
                                            "balance": 4800.0000,
                                            "lockedUntil": null
                                          },
                                          {
                                            "id": "w2b3c4d5-e6f7-0819-2a3b-4c5d6e7f8091",
                                            "userId": "d2c8f0a1-0123-4567-1234-567890123456",
                                            "label": "Holiday Savings",
                                            "type": "LOCKED",
                                            "pocket": "SAVINGS",
                                            "balance": 500.0000,
                                            "lockedUntil": "2026-12-24"
                                          }
                                        ],
                                        "activeVouchers": [
                                          {
                                            "id": "c1b7e9f0-9012-3456-0123-456789012345",
                                            "code": "4829137605128368",
                                            "status": "ISSUED",
                                            "voucherType": "SINGLE_USE",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "shopId": null,
                                            "batchId": null,
                                            "campaignSource": null,
                                            "assignedUserId": "d2c8f0a1-0123-4567-1234-567890123456",
                                            "assigneePhone": "+263786546765",
                                            "assigneeName": "Sedrick Nyanyiwa",
                                            "senderName": "Tawanda Mpofu",
                                            "senderPhone": "+263782608767",
                                            "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                            "issuerPhone": "+263772000111",
                                            "issuerEmail": "shopadmin@westgate.co.zw",
                                            "usesRemaining": 1,
                                            "value": 5.0000,
                                            "currency": "USD",
                                            "baseValue": 5.0000,
                                            "issuedAt": "2026-05-04T10:30:00Z",
                                            "deliveredAt": "2026-05-04T10:30:05Z",
                                            "viewedAt": null,
                                            "redeemedAt": null,
                                            "transferredAt": null,
                                            "expiresAt": "2026-06-03T10:30:00Z",
                                            "transferredFromUserId": null,
                                            "transferredFromPhone": null,
                                            "remainingBalance": 5.0000,
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "redeemScope": "MERCHANT"
                                          }
                                        ],
                                        "recentTransactions": [
                                          {
                                            "id": "11111111-2222-3333-4444-555555555555",
                                            "type": "PURCHASE",
                                            "amount": 100.00,
                                            "pointsDelta": 100.0000,
                                            "balanceAfter": 5100.0000,
                                            "ruleId": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                            "campaignId": null,
                                            "reference": "POS-20260504-0001",
                                            "createdAt": "2026-05-04T11:00:00Z",
                                            "invoiceId": "9c1f0b8e-3a25-4d76-8f19-6b0c2e4a7d53"
                                          }
                                        ]
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "User not found",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "user not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "User belongs to a different tenant than the X-Tenant-Id header",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Cross-tenant", value = """
                                    {
                                      "code": "CROSS_TENANT",
                                      "message": "user belongs to a different tenant",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Dtos.UserDashboard>> user(@PathVariable UUID id) {
        UUID tenantId = tenantContext.requireTenantId();
        // Another merchant's voucher keeps everything but its code (FC-79).
        Dtos.UserDashboard data = codeVisibility.onDashboard(tenantId, superApp.dashboard(tenantId, id));
        return ResponseEntity.ok(ApiResult.ok("User dashboard retrieved successfully", data));
    }

    @GetMapping("/user/phone/{phone}")
    @Operation(summary = "SuperApp user dashboard (by phone number)",
            description = "Identical to GET /reports/user/{id}, but resolved by the customer's phone " +
                          "number instead of the LoyaltyUser UUID — the phone is the stable identifier " +
                          "the SuperApp or a CS agent actually has. Pass the stored E.164 form " +
                          "(e.g. +263771234567; URL-encode the leading + as %2B if your client requires " +
                          "it). Tenant-scoped: only a customer that belongs to the X-Tenant-Id is " +
                          "resolvable, so a phone that exists only under another tenant returns 404 " +
                          "(it does not reveal cross-tenant existence). Returns the same payload — note " +
                          "the response `userId` is still the LoyaltyUser UUID. " +
                          VOUCHER_CODES_OF_OWN_MERCHANTS)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "User dashboard",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "User dashboard", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "User dashboard retrieved successfully",
                                      "data": {
                                        "userId": "d2c8f0a1-0123-4567-1234-567890123456",
                                        "totalPoints": 5300.0000,
                                        "wallets": [
                                          {
                                            "id": "w1a2b3c4-d5e6-f708-1929-3a4b5c6d7e8f",
                                            "userId": "d2c8f0a1-0123-4567-1234-567890123456",
                                            "label": "Main",
                                            "type": "STANDARD",
                                            "pocket": "MAIN",
                                            "balance": 4800.0000,
                                            "lockedUntil": null
                                          }
                                        ],
                                        "activeVouchers": [],
                                        "recentTransactions": [
                                          {
                                            "id": "11111111-2222-3333-4444-555555555555",
                                            "type": "PURCHASE",
                                            "amount": 100.00,
                                            "pointsDelta": 100.0000,
                                            "balanceAfter": 5100.0000,
                                            "ruleId": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                            "campaignId": null,
                                            "reference": "POS-20260504-0001",
                                            "createdAt": "2026-05-04T11:00:00Z",
                                            "invoiceId": "9c1f0b8e-3a25-4d76-8f19-6b0c2e4a7d53"
                                          }
                                        ]
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Blank phone number",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Blank phone", value = """
                                    {
                                      "code": "BAD_PHONE",
                                      "message": "Please provide a phone number.",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "No customer with that phone number in this tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "user not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "This account has looked up more phones than its hourly (300) or daily (2000) "
                            + "budget allows; `Retry-After` says when the window ends.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Lookup budget used up", value = """
                                    {
                                      "code": "LOOKUP_LIMIT_EXCEEDED",
                                      "message": "Too many customer lookups from this account. Please try again later.",
                                      "data": { "retryAfterSeconds": 1740 }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Dtos.UserDashboard>> userByPhone(@PathVariable String phone) {
        UUID tenantId = tenantContext.requireTenantId();
        lookupBudget.spend(com.innbucks.loyaltyservice.service.LookupBudget.Lookup.USER_BY_PHONE);
        // Another merchant's voucher keeps everything but its code (FC-79).
        Dtos.UserDashboard data = codeVisibility.onDashboard(tenantId, superApp.dashboardByPhone(tenantId, phone));
        return ResponseEntity.ok(ApiResult.ok("User dashboard retrieved successfully", data));
    }

    @GetMapping("/transactions/mix")
    @Operation(summary = "Transaction mix (counts per type)",
            description = "Returns a map of `TransactionType -> count` for the (optional) merchant within " +
                          "[from, to]. Use for revenue-mix charts. `from` and `to` are required ISO dates."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Transaction mix",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Mix", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Transaction mix retrieved successfully",
                                      "data": {
                                        "PURCHASE": 1842,
                                        "QR_PAY": 612,
                                        "REDEMPTION": 388,
                                        "REFUND": 14,
                                        "ADJUSTMENT": 7,
                                        "TRANSFER": 32
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Missing/invalid date range",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Unparseable date", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Invalid value for 'from'.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Missing date", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Required parameter 'from' is missing.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<Map<String, Long>>> transactionMix(@RequestParam(required = false) UUID merchantId,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        UUID tenantId = tenantContext.requireTenantId();
        Map<String, Long> data = reporting.transactionMix(tenantId, reportScope(tenantId, merchantId), from, to);
        return ResponseEntity.ok(ApiResult.ok("Transaction mix retrieved successfully", data));
    }

    @GetMapping("/points/merchant/{merchantId}")
    @Operation(summary = "Points report (per merchant, period-bounded)",
            description = "Sum of points issued and redeemed at this merchant between `from` and `to` (UTC " +
                          "calendar days, inclusive). Complements `/reports/merchant/{id}` which is hardcoded " +
                          "to today only. `netPoints = pointsIssued - pointsRedeemed`."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Points report",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Points report", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points report retrieved successfully",
                                      "data": {
                                        "subjectId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "from": "2026-05-01",
                                        "to": "2026-05-31",
                                        "pointsIssued": 152340.0000,
                                        "pointsRedeemed": 47820.0000,
                                        "netPoints": 104520.0000,
                                        "transactionCount": 1872
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Missing/invalid/inverted date range",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Range inverted", value = """
                                    {
                                      "code": "RANGE_INVERTED",
                                      "message": "from must not be after to",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Caller does not administer this merchant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not the owner", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    // Also the answer for a merchant in ANOTHER tenant: the authz
                    // lookup is tenant-scoped, so its existence is never confirmed.
                    description = "No such merchant in this tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "merchant not found",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<Dtos.PointsReport>> pointsForMerchant(
            @PathVariable UUID merchantId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        UUID tenantId = tenantContext.requireTenantId();
        merchantAuthz.requireCallerMayReadMerchant(tenantId, merchantId);
        Dtos.PointsReport data = reporting.pointsForMerchant(
                tenantId, merchantId, from, to);
        return ResponseEntity.ok(ApiResult.ok("Points report retrieved successfully", data));
    }

    @GetMapping("/points/user/{userId}")
    @Operation(summary = "Points report (per user, period-bounded)",
            description = "Sum of points earned and spent by this LoyaltyUser between `from` and `to`. " +
                          "Complements the SuperApp dashboard's `totalPoints` (current balance, no period) " +
                          "and `recentTransactions` (raw list) — useful for a customer's monthly statement " +
                          "or a CS agent investigating a balance dispute.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Points report",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Points report", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points report retrieved successfully",
                                      "data": {
                                        "subjectId": "d2c8f0a1-0123-4567-1234-567890123456",
                                        "from": "2026-05-01",
                                        "to": "2026-05-31",
                                        "pointsIssued": 1240.0000,
                                        "pointsRedeemed": 500.0000,
                                        "netPoints": 740.0000,
                                        "transactionCount": 18
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Missing/invalid/inverted date range",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Range inverted", value = """
                                    {
                                      "code": "RANGE_INVERTED",
                                      "message": "from must not be after to",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "User belongs to a different tenant than the X-Tenant-Id header",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Cross-tenant", value = """
                                    {
                                      "code": "CROSS_TENANT",
                                      "message": "user belongs to a different tenant",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "No LoyaltyUser with that id",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "user not found",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    @NoResourceCheck(value = "TODO: customer-level read across the tenant: a merchant or shop admin of any business in it reads the customer's points activity; not narrowed to the caller's merchants (CLAUDE.md 2026-09-30).", knownGap = true)
    public ResponseEntity<ApiResult<Dtos.PointsReport>> pointsForUser(
            @PathVariable UUID userId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        Dtos.PointsReport data = reporting.pointsForUser(tenantContext.requireTenantId(), userId, from, to);
        return ResponseEntity.ok(ApiResult.ok("Points report retrieved successfully", data));
    }

    @GetMapping("/points/user/phone/{phone}")
    @Operation(summary = "Points report (per user, by phone number, period-bounded)",
            description = "Identical to GET /reports/points/user/{userId}, but resolved by the customer's " +
                          "phone number instead of the LoyaltyUser UUID. Pass the stored E.164 form " +
                          "(e.g. +263771234567; URL-encode the leading + as %2B if your client requires " +
                          "it). Tenant-scoped: a phone that exists only under another tenant returns 404. " +
                          "The response `subjectId` is still the resolved LoyaltyUser UUID.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Points report",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Points report", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points report retrieved successfully",
                                      "data": {
                                        "subjectId": "d2c8f0a1-0123-4567-1234-567890123456",
                                        "from": "2026-05-01",
                                        "to": "2026-05-31",
                                        "pointsIssued": 1240.0000,
                                        "pointsRedeemed": 500.0000,
                                        "netPoints": 740.0000,
                                        "transactionCount": 18
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Blank phone number or missing/inverted date range",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Blank phone", value = """
                                    {
                                      "code": "BAD_PHONE",
                                      "message": "Please provide a phone number.",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "No customer with that phone number in this tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "user not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "This account has looked up more phones than its hourly (300) or daily (2000) "
                            + "budget allows; `Retry-After` says when the window ends.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Lookup budget used up", value = """
                                    {
                                      "code": "LOOKUP_LIMIT_EXCEEDED",
                                      "message": "Too many customer lookups from this account. Please try again later.",
                                      "data": { "retryAfterSeconds": 1740 }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    @NoResourceCheck(value = "TODO: customer-level read across the tenant: a merchant or shop admin of any business in it reads the customer's points activity; not narrowed to the caller's merchants (CLAUDE.md 2026-09-30).", knownGap = true)
    public ResponseEntity<ApiResult<Dtos.PointsReport>> pointsForUserByPhone(
            @PathVariable String phone,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        UUID tenantId = tenantContext.requireTenantId();
        lookupBudget.spend(com.innbucks.loyaltyservice.service.LookupBudget.Lookup.POINTS_BY_PHONE);
        Dtos.PointsReport data = reporting.pointsForUserByPhone(tenantId, phone, from, to);
        return ResponseEntity.ok(ApiResult.ok("Points report retrieved successfully", data));
    }

    // What the per-shop report shows of customer phones (2026-12-17). Declared
    // beside its one handler; setter-injected so a controller built by hand in
    // a unit test still masks for a cashier (no metrics registry needed).
    private com.innbucks.loyaltyservice.service.ShopReportPhones shopReportPhones =
            new com.innbucks.loyaltyservice.service.ShopReportPhones(
                    new com.innbucks.loyaltyservice.config.DataExposureMetrics(
                            new io.micrometer.core.instrument.simple.SimpleMeterRegistry()), false);

    @org.springframework.beans.factory.annotation.Autowired
    public void setShopReportPhones(com.innbucks.loyaltyservice.service.ShopReportPhones shopReportPhones) {
        this.shopReportPhones = shopReportPhones;
    }

    @GetMapping("/points/shop/{shopId}")
    @Operation(summary = "Points report (per shop) — totals, per-customer breakdown + per-transaction detail",
            description = "Points issued / redeemed at this outlet between `from` and `to`, a `byPhone` " +
                          "breakdown of points per customer (highest earners first), AND a paginated " +
                          "`transactions` list — every transaction with phone number, transaction details " +
                          "(type/status/reference/timestamp), amount and points awarded (newest first; page " +
                          "with `page`/`size`). Only transactions stamped with `shopId` count — those from " +
                          "the shop-checkout / guest-checkout flow. Used by the per-outlet leaderboard and " +
                          "the outlet transaction ledger on the merchant dashboard.\n\n" +
                          "**`byPhone` is paged (2026-12-17):** `byPhonePage` (from 0) and `byPhoneSize` " +
                          "(1 to 100, default 100) pick one page of it, ordered by points issued (highest " +
                          "first) then phone; `byPhoneTotal` says how many customers the whole breakdown " +
                          "holds. Without the parameters it is the first 100.\n\n" +
                          "**Phones:** a cashier signed in as a person (SHOP_USER) sees every phone, in " +
                          "`byPhone` and in `transactions`, masked to its last four digits (`****4567`). " +
                          "Shop and merchant admins, SUPER_ADMIN and read-only access see them whole. A " +
                          "till's POS key sees them whole unless the cell masks them for POS keys."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Points report",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {@ExampleObject(name = "Points report (admin)", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points report retrieved successfully",
                                      "data": {
                                        "subjectId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                        "shopName": "Steers Westgate",
                                        "from": "2026-05-01",
                                        "to": "2026-05-31",
                                        "pointsIssued": 18240.0000,
                                        "pointsRedeemed": 5320.0000,
                                        "netPoints": 12920.0000,
                                        "transactionCount": 312,
                                        "byPhone": [
                                          {
                                            "phoneNumber": "+263772222222",
                                            "pointsIssued": 12000.0000,
                                            "pointsRedeemed": 3200.0000,
                                            "netPoints": 8800.0000,
                                            "transactionCount": 190
                                          },
                                          {
                                            "phoneNumber": "+263771111111",
                                            "pointsIssued": 6240.0000,
                                            "pointsRedeemed": 2120.0000,
                                            "netPoints": 4120.0000,
                                            "transactionCount": 122
                                          }
                                        ],
                                        "byPhoneTotal": 2,
                                        "transactions": {
                                          "content": [
                                            {
                                              "id": "22222222-3333-4444-5555-666666666666",
                                              "createdAt": "2026-05-28T14:12:00Z",
                                              "type": "PURCHASE",
                                              "status": "POSTED",
                                              "phoneNumber": "+263772222222",
                                              "userId": "33333333-3333-3333-3333-333333333333",
                                              "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                              "shopName": "Steers Westgate",
                                              "amount": 25.0000,
                                              "currency": "USD",
                                              "pointsAwarded": 125.0000,
                                              "direction": "EARN",
                                              "reference": "POS-8843",
                                              "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                              "ruleId": "a1a1a1a1-1111-2222-3333-444444444444",
                                              "campaignId": null
                                            },
                                            {
                                              "id": "33333333-4444-5555-6666-777777777777",
                                              "createdAt": "2026-05-27T09:05:00Z",
                                              "type": "REDEMPTION",
                                              "status": "POSTED",
                                              "phoneNumber": "+263771111111",
                                              "userId": "44444444-4444-4444-4444-444444444444",
                                              "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                              "shopName": "Steers Westgate",
                                              "amount": 0.0000,
                                              "currency": "USD",
                                              "pointsAwarded": -500.0000,
                                              "direction": "REDEEM",
                                              "reference": "POS-20260504-0002",
                                              "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                              "ruleId": null,
                                              "campaignId": null
                                            }
                                          ],
                                          "page": 0, "size": 20, "totalElements": 312, "totalPages": 16,
                                          "first": true, "last": false
                                        }
                                      }
                                    }
                                    """),
                                    @ExampleObject(name = "A cashier signed in as a person: phones masked", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points report retrieved successfully",
                                      "data": {
                                        "subjectId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                        "shopName": "Steers Westgate",
                                        "from": "2026-05-01",
                                        "to": "2026-05-31",
                                        "pointsIssued": 18240.0000,
                                        "pointsRedeemed": 5320.0000,
                                        "netPoints": 12920.0000,
                                        "transactionCount": 312,
                                        "byPhone": [
                                          {
                                            "phoneNumber": "****2222",
                                            "pointsIssued": 12000.0000,
                                            "pointsRedeemed": 3200.0000,
                                            "netPoints": 8800.0000,
                                            "transactionCount": 190
                                          },
                                          {
                                            "phoneNumber": "****1111",
                                            "pointsIssued": 6240.0000,
                                            "pointsRedeemed": 2120.0000,
                                            "netPoints": 4120.0000,
                                            "transactionCount": 122
                                          }
                                        ],
                                        "byPhoneTotal": 2,
                                        "transactions": {
                                          "content": [
                                            {
                                              "id": "22222222-3333-4444-5555-666666666666",
                                              "createdAt": "2026-05-28T14:12:00Z",
                                              "type": "PURCHASE",
                                              "status": "POSTED",
                                              "phoneNumber": "****2222",
                                              "userId": "33333333-3333-3333-3333-333333333333",
                                              "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                              "shopName": "Steers Westgate",
                                              "amount": 25.0000,
                                              "currency": "USD",
                                              "pointsAwarded": 125.0000,
                                              "direction": "EARN",
                                              "reference": "POS-8843",
                                              "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                              "ruleId": "a1a1a1a1-1111-2222-3333-444444444444",
                                              "campaignId": null
                                            }
                                          ],
                                          "page": 0, "size": 1, "totalElements": 312, "totalPages": 312,
                                          "first": true, "last": false
                                        }
                                      }
                                    }
                                    """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation failed: `byPhonePage` below 0, or `byPhoneSize` outside 1 to 100",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "byPhoneSize too large", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Validation failed",
                                      "data": { "byPhoneSize": "must be between 1 and 100" }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('SHOP_USER','SHOP_ADMIN','MERCHANT_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<Dtos.ShopPointsReport>> pointsForShop(
            @PathVariable UUID shopId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @ParameterObject Pageable pageable,
            @io.swagger.v3.oas.annotations.Parameter(description = "Page of `byPhone`, from 0. Optional, default 0.")
            @RequestParam(required = false) Integer byPhonePage,
            @io.swagger.v3.oas.annotations.Parameter(description = "Rows in a page of `byPhone`, 1 to 100. "
                    + "Optional, default 100.")
            @RequestParam(required = false) Integer byPhoneSize) {
        int phonePage = byPhonePage == null ? 0 : byPhonePage;
        int phoneSize = byPhoneSize == null ? ReportingService.SHOP_BY_PHONE_MAX_SIZE : byPhoneSize;
        if (phonePage < 0) {
            throw new com.innbucks.loyaltyservice.exception.LoyaltyDataException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "400 BAD_REQUEST", "Validation failed",
                    java.util.Map.of("byPhonePage", BY_PHONE_PAGE_MESSAGE));
        }
        if (phoneSize < 1 || phoneSize > ReportingService.SHOP_BY_PHONE_MAX_SIZE) {
            throw new com.innbucks.loyaltyservice.exception.LoyaltyDataException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "400 BAD_REQUEST", "Validation failed",
                    java.util.Map.of("byPhoneSize", BY_PHONE_SIZE_MESSAGE));
        }
        UUID tenantId = tenantContext.requireTenantId();
        merchantAuthz.requireCallerMayReadShop(tenantId, shopId);
        Dtos.ShopPointsReport data = shopReportPhones.forCaller(reporting.pointsForShop(
                tenantId, shopId, from, to, pageable, phonePage, phoneSize));
        return ResponseEntity.ok(ApiResult.ok("Points report retrieved successfully", data));
    }

    static final String BY_PHONE_PAGE_MESSAGE = "must be 0 or more";
    static final String BY_PHONE_SIZE_MESSAGE = "must be between 1 and 100";

    @GetMapping("/points/by-type")
    @Operation(summary = "Points by transaction type",
            description = "Per-type breakdown over a date range, returning count + pointsIssued + " +
                          "pointsRedeemed for each `TransactionType`. The existing `/transactions/mix` " +
                          "endpoint returns counts only (kept for backwards-compat); this one is the " +
                          "report your donut-chart actually wants. Optional `merchantId` narrows to one " +
                          "merchant (403 NOT_MERCHANT_OWNER for one you do not administer); omit it for " +
                          "everything you may see." + "\n\n**Scope:** a MERCHANT_ADMIN sees only the merchants its organization owns, a SHOP_ADMIN only the merchant on its token; SUPER_ADMIN sees the whole tenant."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Per-type rows",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "By type", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points by type retrieved successfully",
                                      "data": [
                                        {"type": "PURCHASE",   "count": 1842, "pointsIssued": 184200.0000, "pointsRedeemed":     0.0000},
                                        {"type": "REDEMPTION", "count":  388, "pointsIssued":      0.0000, "pointsRedeemed": 38800.0000},
                                        {"type": "ADJUSTMENT", "count":    7, "pointsIssued":    250.0000, "pointsRedeemed":     0.0000}
                                      ]
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<List<Dtos.PointsByTypeRow>>> pointsByType(
            @RequestParam(required = false) UUID merchantId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        UUID tenantId = tenantContext.requireTenantId();
        List<Dtos.PointsByTypeRow> data = reporting.pointsByType(
                tenantId, reportScope(tenantId, merchantId), from, to);
        return ResponseEntity.ok(ApiResult.ok("Points by type retrieved successfully", data));
    }

    @GetMapping("/points/time-series")
    @Operation(summary = "Points time-series (daily buckets)",
            description = "One row per UTC calendar day in [from, to], each with pointsIssued / " +
                          "pointsRedeemed / transactionCount. Days with no activity are filled with zeros " +
                          "so the FE always gets a contiguous series and can render a chart without holes. " +
                          "Optional `merchantId` narrows to one merchant. The range is at most 366 days, both " +
                          "days included (`400 RANGE_TOO_LONG` beyond): the response is one JSON object per day."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Daily series",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Series", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points time-series retrieved successfully",
                                      "data": [
                                        {"bucket": "2026-05-01T00:00:00Z", "pointsIssued": 5120.0000, "pointsRedeemed": 1240.0000, "transactionCount": 73},
                                        {"bucket": "2026-05-02T00:00:00Z", "pointsIssued":    0.0000, "pointsRedeemed":    0.0000, "transactionCount":  0},
                                        {"bucket": "2026-05-03T00:00:00Z", "pointsIssued": 4280.0000, "pointsRedeemed":  500.0000, "transactionCount": 61}
                                      ]
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "The range is longer than 366 days, inverted, or missing",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Range too long", value = """
                                    {
                                      "code": "RANGE_TOO_LONG",
                                      "message": "from and to can be at most 366 days apart, both days included. Ask for a shorter range.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Range inverted", value = """
                                    {
                                      "code": "RANGE_INVERTED",
                                      "message": "from must not be after to",
                                      "data": null
                                    }
                                    """)
                            }
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<List<Dtos.PointsTimeSeriesPoint>>> pointsTimeSeries(
            @RequestParam(required = false) UUID merchantId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        UUID tenantId = tenantContext.requireTenantId();
        List<Dtos.PointsTimeSeriesPoint> data = reporting.pointsTimeSeries(
                tenantId, reportScope(tenantId, merchantId), from, to);
        return ResponseEntity.ok(ApiResult.ok("Points time-series retrieved successfully", data));
    }

    @GetMapping("/fraud")
    @Operation(summary = "Recent fraud attempts",
            description = "Returns rejected redemption attempts (signature mismatch, expired, duplicate, " +
                          "wrong-merchant, blocked-user, blocked-device) for the current tenant. Used by " +
                          "compliance dashboards and to triage velocity-blocked users." + "\n\n**Scope:** a MERCHANT_ADMIN sees only the merchants its organization owns, a SHOP_ADMIN only the merchant on its token; SUPER_ADMIN sees the whole tenant."
                    + " A row is filed under the merchant whose till refused the code, which can be another "
                    + "merchant's voucher: a MERCHANT_ADMIN or SHOP_ADMIN sees `voucherCode` only when it is a "
                    + "voucher of a merchant it administers, and null otherwise (an unknown code included)."
                    + PartnerVoucherCodes.DOC_FRAUD
                    + ReportsPermissions.DOC_CODES_WITHHELD)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Fraud attempts returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Paginated fraud", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Fraud attempts retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "fa1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9",
                                            "voucherCode": "4829137605128368",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "reason": "WRONG_MERCHANT",
                                            "detail": "voucher scoped to merchant c5d1e3f4 but presented at b4c0d2e3",
                                            "deviceFingerprint": "fp-deadbeef-0001",
                                            "createdAt": "2026-05-04T13:42:00Z"
                                          },
                                          {
                                            "id": "fa2c3d4e-5f60-7182-93a4-b5c6d7e8f900",
                                            "voucherCode": "6142073958204719",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "reason": "VELOCITY_BLOCKED",
                                            "detail": "5 redemptions from device fp-cafebabe-0009 in 60s",
                                            "deviceFingerprint": "fp-cafebabe-0009",
                                            "createdAt": "2026-05-04T14:11:00Z"
                                          }
                                        ],
                                        "page": 0,
                                        "size": 20,
                                        "totalElements": 2,
                                        "totalPages": 1,
                                        "first": true,
                                        "last": true
                                      }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<PageResponse<Dtos.FraudAttemptResponse>>> fraud(@ParameterObject Pageable pageable) {
        UUID tenantId = tenantContext.requireTenantId();
        List<Dtos.FraudAttemptResponse> rows = reporting.recentFraud(tenantId, merchantAuthz.readableMerchants(tenantId));
        // A refusal records the REAL code of a live voucher (wrong merchant, not
        // the assignee, a blocked holder), so a fraud row can be spendable.
        if (ReportsPermissions.codesWithheld()) {
            rows = rows.stream().map(Dtos.FraudAttemptResponse::withoutCode).toList();
        }
        PageResponse<Dtos.FraudAttemptResponse> data = PageResponse.from(rows, pageable);
        return ResponseEntity.ok(ApiResult.ok("Fraud attempts retrieved successfully", data));
    }

    @GetMapping(value = "/transactions/export", produces = "text/csv")
    @Operation(summary = "Export transactions as CSV",
            description = "Streams a CSV of every transaction in [from, to], optionally scoped to a single " +
                          "merchant. Returns `Content-Disposition: attachment; filename=transactions.csv` so " +
                          "browsers download rather than render. Sorted ascending by `createdAt` for " +
                          "deterministic output. `balanceAfter` is intentionally absent — it's computed " +
                          "at write time and not stored, so an after-the-fact export can't reconstruct it.\n\n" +
                          "`invoiceNumber` names the invoice whose billing period covered the row, so points " +
                          "can be reconciled against the bill they were counted on. It is **blank** when the " +
                          "row isn't on any invoice — either its period hasn't been invoiced yet, or the " +
                          "merchant had no billable voucher activity that period and no invoice was raised " +
                          "(invoice totals come from voucher fees, not points, and zero-total invoices are " +
                          "skipped). A blank is a real answer, not missing data."
                    + " At most 2 exports run at once and 1 per account (`429 EXPORT_BUSY`, `Retry-After`). "
                    + "A file stops at 100,000 rows: the response then carries `X-Export-Truncated: true` and "
                    + "`X-Export-Row-Limit: 100000` (the file itself is a plain CSV); narrow the range or filters."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "CSV body (no ApiResult envelope)",
                    content = @Content(
                            mediaType = "text/csv",
                            schema = @Schema(type = "string", format = "binary"),
                            examples = @ExampleObject(name = "CSV", value = """
                                    id,createdAt,type,amount,pointsDelta,merchantId,shopId,userId,reference,invoiceNumber
                                    11111111-2222-3333-4444-555555555555,2026-05-04T11:00:00Z,PURCHASE,100.00,100.0000,b4c0d2e3-2345-6789-abcd-ef0123456789,c7d8e9f0-1234-5678-90ab-cdef12345678,d2c8f0a1-0123-4567-1234-567890123456,POS-20260504-0001,INV-1746355200000-4821
                                    22222222-3333-4444-5555-666666666666,2026-05-04T12:00:00Z,REDEMPTION,,-500.0000,b4c0d2e3-2345-6789-abcd-ef0123456789,c7d8e9f0-1234-5678-90ab-cdef12345678,d2c8f0a1-0123-4567-1234-567890123456,VOUCHER:4829137605128368,INV-1746355200000-4821
                                    33333333-4444-5555-6666-777777777777,2026-05-04T13:15:00Z,ADJUSTMENT,,250.0000,b4c0d2e3-2345-6789-abcd-ef0123456789,,d2c8f0a1-0123-4567-1234-567890123456,Goodwill credit,
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Missing/invalid date range"
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "Another export is running (at most 2 at once, 1 per account). Retry-After says when to try again.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Export busy", value = """
                                    {
                                      "code": "EXPORT_BUSY",
                                      "message": "An export is already running. Please wait for it to finish, then try again.",
                                      "data": { "retryAfterSeconds": 30 }
                                    }
                                    """)))
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public void exportCsv(@RequestParam(required = false) UUID merchantId,
                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                          jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        // Every attempt, refusals included, is one export_audit row (V87).
        audited(ExportAuditService.KIND_TRANSACTIONS,
                ExportAuditService.transactionFilters(from, to, merchantId), audit -> {
            // The exports off-switch (2026-12-18, "Kill switches that act"): 503
            // FEATURE_PAUSED, before the tenant is read or a header written.
            killSwitches.require(com.innbucks.loyaltyservice.service.KillSwitches.Feature.EXPORTS);
            UUID tenantId = tenantContext.requireTenantId();
            audit.scope(merchantId == null ? "TENANT" : "MERCHANT", tenantId, merchantId, null);
            // Streamed a page at a time; see CsvResponseWriter for why the headers
            // wait for the first write.
            try (com.innbucks.loyaltyservice.service.ExportGate.Permit permit =
                         exportGate.acquire(com.innbucks.loyaltyservice.service.ExportGate.EXPORT_TRANSACTIONS)) {
                CsvResponseWriter out = new CsvResponseWriter(response, "transactions.csv");
                runExport(permit, audit, out,
                        () -> reporting.writeCsv(out, tenantId, reportScope(tenantId, merchantId), from, to));
            }
        });
    }

    // ==================================================================
    // Detailed voucher reports. Every level returns a VoucherReport: scope
    // header + summary aggregates + a page of full per-voucher detail rows
    // (issuer number/email, receiver number/name, merchant + shop names, value
    // snapshot, full lifecycle timeline). from/to are optional (ISO dates,
    // inclusive); omit both for all-time. Optional status filters the rows (the
    // summary always covers every status). CSV variants stream one row/voucher.
    // ==================================================================

    private static final String VOUCHER_REPORT_EXAMPLE = """
            {
              "code": "200 OK",
              "message": "Voucher report retrieved successfully",
              "data": {
                "level": "MERCHANT",
                "scopeId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                "scopeName": "Innbucks Westgate",
                "from": "2026-06-01T00:00:00Z",
                "to": "2026-07-01T00:00:00Z",
                "summary": {
                  "totalIssued": 612,
                  "countByStatus": { "ISSUED": 224, "VIEWED": 18, "REDEEMED": 372, "EXPIRED": 14, "REVOKED": 2 },
                  "faceValueByStatus": { "ISSUED": 900.00, "REDEEMED": 1860.00 },
                  "totalFaceValue": 3060.00,
                  "redeemedCount": 372,
                  "redeemedFaceValue": 1860.00,
                  "outstandingCount": 224,
                  "expiredCount": 14,
                  "revokedCount": 2,
                  "redemptionRatePct": 60.78
                },
                "vouchers": {
                  "content": [
                    {
                      "id": "d2c8f0a1-0123-4567-1234-567890123456",
                      "code": "7183502649174053",
                      "status": "REDEEMED",
                      "tenantId": "11111111-1111-1111-1111-111111111111",
                      "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                      "merchantName": "Innbucks Westgate",
                      "shopId": "c5d1e3f4-3456-7890-abcd-ef0123456789",
                      "shopName": "Westgate Branch",
                      "templateId": "a1a1a1a1-1111-2222-3333-444444444444",
                      "templateName": "Coffee Combo",
                      "batchId": null,
                      "issuerUserId": "77777777-7777-7777-7777-777777777777",
                      "issuerPhone": "+263772000111",
                      "issuerEmail": "shopadmin@westgate.co.zw",
                      "receiverUserId": "33333333-3333-3333-3333-333333333333",
                      "receiverPhone": "+263771234567",
                      "receiverName": "Jane Moyo",
                      "voucherType": "SINGLE_USE",
                      "faceValue": 5.00,
                      "currency": "USD",
                      "usesRemaining": 0,
                      "deliveryChannel": "WHATSAPP",
                      "campaignSource": "spring-2026",
                      "issuedAt": "2026-06-01T08:00:00Z",
                      "deliveredAt": "2026-06-01T08:00:05Z",
                      "viewedAt": "2026-06-02T18:20:00Z",
                      "redeemedAt": "2026-06-14T09:31:00Z",
                      "expiresAt": "2026-12-31T23:59:59Z",
                      "expired": false,
                      "senderName": "Tawanda Mpofu",
                      "senderPhone": "+263782608767",
                      "transferredAt": null,
                      "transferredFromUserId": null,
                      "transferredFromPhone": null,
                      "redemptionCount": 1,
                      "redemptions": null,
                      "paymentMethod": "ECOCASH",
                      "orderRef": "VCH-4F9A1C22B7D3",
                      "remainingBalance": 0.0000
                    }
                  ],
                  "page": 0, "size": 20, "totalElements": 612, "totalPages": 31, "first": true, "last": false
                }
              }
            }
            """;

    // Object-level authz (MerchantAuthz) runs BEFORE any row is read, and it
    // tenant-scopes the lookup: a merchant/shop in another tenant is 404 (never
    // confirmed), and the only reachable 403 is the ownership refusal — a
    // LoyaltyException, so the envelope carries its DOMAIN code, not
    // "403 FORBIDDEN".
    /** A voucher report refusing {@code sort=code} while the caller's codes are withheld (FC-79). */
    private static final String CODE_SORT_REFUSED_EXAMPLE = """
            { "code": "400 BAD_REQUEST", "message": "Validation failed", "data": { "sort": "Voucher codes are not shown to this account, so the list can't be sorted by code." } }
            """;
    private static final String RANGE_INVERTED_EXAMPLE = """
            { "code": "RANGE_INVERTED", "message": "from must not be after to", "data": null }
            """;
    private static final String VOUCHER_REPORT_400_DESCRIPTION =
            "`from` after `to`, or `sort=code` from a caller whose voucher codes are withheld "
            + "(`loyalty-reports:read`)";

    private static final String NOT_MERCHANT_OWNER_EXAMPLE = """
            { "code": "NOT_MERCHANT_OWNER", "message": "You can only act on merchants you administer.", "data": null }
            """;

    private static final String MERCHANT_NOT_FOUND_EXAMPLE = """
            { "code": "404 NOT_FOUND", "message": "merchant not found", "data": null }
            """;

    @GetMapping("/vouchers/operator")
    @Operation(summary = "Voucher report — platform-wide (operator)",
            description = "Every voucher across every real tenant (the internal ticketing container tenant is " +
                          "excluded). Summary aggregates + paginated per-voucher detail. No tenant header needed."
                    + ReportsPermissions.DOC_CODES_WITHHELD_SEARCH
                    + PartnerVoucherCodes.DOC_REPORT)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Report retrieved",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Operator voucher report", value = VOUCHER_REPORT_EXAMPLE))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = VOUCHER_REPORT_400_DESCRIPTION,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Range inverted", value = RANGE_INVERTED_EXAMPLE),
                                    @ExampleObject(name = "Sort by code while codes are withheld",
                                            value = CODE_SORT_REFUSED_EXAMPLE)
                            }))
    })
    @PreAuthorize("hasRole('SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    @NoResourceCheck(NoResourceCheck.PLATFORM_ONLY)
    public ResponseEntity<ApiResult<VoucherReport>> vouchersOperator(
            @RequestParam(required = false) Voucher.Status status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @ParameterObject com.innbucks.loyaltyservice.dto.VoucherReportFilters filters,
            @ParameterObject Pageable pageable) {
        return ResponseEntity.ok(ApiResult.ok("Voucher report retrieved successfully",
                // No tenant here, so nobody is a partner merchant's own staff: no last 4.
                forCaller(reporting.vouchersForOperator(status, from, to, filters, pageable), null)));
    }

    @GetMapping("/vouchers/tenant")
    @Operation(summary = "Voucher report — current tenant",
            description = "Every voucher for the X-Tenant-Id tenant, with summary aggregates + paginated detail. " +
                          "Optional filters (all combine with AND, summary honours all but `status`): merchantId, " +
                          "shopId, currency, paymentMethod (FREE / ONLINE / INNBUCKS / ECOCASH / ONLINE_CARD / CASH / " +
                          "CARD_POS), issuedBy, phone (recipient or sender, any spelling), q (code / name / phone / " +
                          "issuer email), bulk, batchId, campaign, expiresFrom/expiresTo, redeemedFrom/redeemedTo, " +
                          "minValue/maxValue. Sort with `sort=issuedAt,desc` / `value` / `expiresAt` / `redeemedAt`." + "\n\n**Scope:** a MERCHANT_ADMIN sees only the merchants its organization owns, a SHOP_ADMIN only the merchant on its token; SUPER_ADMIN sees the whole tenant."
                    + ReportsPermissions.DOC_CODES_WITHHELD_SEARCH
                    + PartnerVoucherCodes.DOC_REPORT)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Report retrieved",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Tenant voucher report", value = VOUCHER_REPORT_EXAMPLE))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = VOUCHER_REPORT_400_DESCRIPTION,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Range inverted", value = RANGE_INVERTED_EXAMPLE),
                                    @ExampleObject(name = "Sort by code while codes are withheld",
                                            value = CODE_SORT_REFUSED_EXAMPLE)
                            }))
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<VoucherReport>> vouchersTenant(
            @RequestParam(required = false) Voucher.Status status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @ParameterObject com.innbucks.loyaltyservice.dto.VoucherReportFilters filters,
            @ParameterObject Pageable pageable) {
        UUID tenantId = tenantContext.requireTenantId();
        requireFilterOwnership(tenantId, filters);
        java.util.Set<UUID> readable = merchantAuthz.readableMerchants(tenantId);
        return ResponseEntity.ok(ApiResult.ok("Voucher report retrieved successfully",
                forCaller(reporting.vouchersForTenant(tenantId, readable,
                        status, from, to, filters, pageable), readable)));
    }

    @GetMapping("/vouchers/merchant/{merchantId}")
    @Operation(summary = "Voucher report — one merchant",
            description = "Vouchers issued under {merchantId}. Authorisation runs before any row is read: a merchant " +
                          "outside your tenant is 404 (its existence is never confirmed), and a merchant you do not " +
                          "administer is 403 NOT_MERCHANT_OWNER."
                    + ReportsPermissions.DOC_CODES_WITHHELD_SEARCH
                    + PartnerVoucherCodes.DOC_REPORT)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Report retrieved",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Merchant voucher report", value = VOUCHER_REPORT_EXAMPLE))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = VOUCHER_REPORT_400_DESCRIPTION,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Range inverted", value = RANGE_INVERTED_EXAMPLE),
                                    @ExampleObject(name = "Sort by code while codes are withheld",
                                            value = CODE_SORT_REFUSED_EXAMPLE)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller does not administer this merchant",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not the owner", value = NOT_MERCHANT_OWNER_EXAMPLE))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "No such merchant in this tenant",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = MERCHANT_NOT_FOUND_EXAMPLE)))
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<VoucherReport>> vouchersMerchant(
            @PathVariable UUID merchantId,
            @RequestParam(required = false) Voucher.Status status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @ParameterObject com.innbucks.loyaltyservice.dto.VoucherReportFilters filters,
            @ParameterObject Pageable pageable) {
        UUID tenantId = merchantAuthzTenant(merchantId);
        if (filters != null && filters.shopId() != null) {
            merchantAuthz.requireCallerMayReadShop(tenantId, filters.shopId());
        }
        return ResponseEntity.ok(ApiResult.ok("Voucher report retrieved successfully",
                forCaller(reporting.vouchersForMerchant(tenantId, merchantId, status, from, to, filters, pageable),
                        merchantAuthz.readableMerchants(tenantId))));
    }

    @GetMapping("/vouchers/shop/{shopId}")
    @Operation(summary = "Voucher report — one shop/outlet",
            description = "Vouchers issued from {shopId}. A shop outside your tenant is 404 (its existence is never " +
                          "confirmed); a shop you are not assigned to is 403 NOT_SHOP_MEMBER, and a MERCHANT_ADMIN " +
                          "who does not administer the shop's owning merchant gets 403 NOT_MERCHANT_OWNER. Only " +
                          "vouchers issued after shop attribution landed carry a shop_id; older ones won't appear here."
                    + ReportsPermissions.DOC_CODES_WITHHELD_SEARCH
                    + PartnerVoucherCodes.DOC_REPORT)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Report retrieved",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Shop voucher report", value = VOUCHER_REPORT_EXAMPLE))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = VOUCHER_REPORT_400_DESCRIPTION,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Range inverted", value = RANGE_INVERTED_EXAMPLE),
                                    @ExampleObject(name = "Sort by code while codes are withheld",
                                            value = CODE_SORT_REFUSED_EXAMPLE)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403",
                    description = "Caller may not access this shop",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Not assigned to the shop",
                                            value = "{ \"code\": \"NOT_SHOP_MEMBER\", \"message\": \"You can only access shops you are assigned to.\", \"data\": null }"),
                                    @ExampleObject(name = "Not the owning merchant's admin",
                                            value = NOT_MERCHANT_OWNER_EXAMPLE)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
                    description = "No such shop in this tenant",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found",
                                    value = "{ \"code\": \"404 NOT_FOUND\", \"message\": \"shop not found\", \"data\": null }")))
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<VoucherReport>> vouchersShop(
            @PathVariable UUID shopId,
            @RequestParam(required = false) Voucher.Status status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @ParameterObject com.innbucks.loyaltyservice.dto.VoucherReportFilters filters,
            @ParameterObject Pageable pageable) {
        UUID tenantId = shopAuthzTenant(shopId);
        return ResponseEntity.ok(ApiResult.ok("Voucher report retrieved successfully",
                forCaller(reporting.vouchersForShop(tenantId, shopId, status, from, to, filters, pageable),
                        merchantAuthz.readableMerchants(tenantId))));
    }

    @GetMapping("/vouchers/detail/{id}")
    @Operation(summary = "Single voucher — full detail + redemption log, by id OR code",
            description = "`{id}` is the voucher id (UUID) or its code, raw or grouped "
                          + "(`2615207387054439`, `2615-2073-8705-4439` and `2615 2073 8705 4439` all work). " +
                          "Every field of one voucher plus its complete redemption history (who redeemed it, when, " +
                          "at which merchant/outlet, success/rejected + reason). Tenant-guarded."
                    + ReportsPermissions.DOC_CODES_WITHHELD
                    + PartnerVoucherCodes.DOC_REPORT)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Voucher found",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Voucher detail", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Voucher detail retrieved successfully",
                                      "data": {
                                        "id": "d2c8f0a1-0123-4567-1234-567890123456",
                                        "code": "7183502649174053",
                                        "status": "REDEEMED",
                                        "tenantId": "11111111-1111-1111-1111-111111111111",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "merchantName": "Innbucks Westgate",
                                        "shopId": "c5d1e3f4-3456-7890-abcd-ef0123456789",
                                        "shopName": "Westgate Branch",
                                        "templateId": "a1a1a1a1-1111-2222-3333-444444444444",
                                        "templateName": "Coffee Combo",
                                        "shopName": "Westgate Branch",
                                        "templateName": "Coffee Combo",
                                        "batchId": null,
                                        "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                        "issuerPhone": "+263772000111",
                                        "issuerEmail": "shopadmin@westgate.co.zw",
                                        "receiverUserId": "33333333-3333-3333-3333-333333333333",
                                        "receiverPhone": "+263771234567",
                                        "receiverName": "Jane Moyo",
                                        "voucherType": "SINGLE_USE",
                                        "faceValue": 5.00,
                                        "currency": "USD",
                                        "usesRemaining": 0,
                                        "deliveryChannel": "WHATSAPP",
                                        "campaignSource": "spring-2026",
                                        "issuedAt": "2026-06-01T08:00:00Z",
                                        "deliveredAt": "2026-06-01T08:00:05Z",
                                        "viewedAt": "2026-06-02T18:20:00Z",
                                        "redeemedAt": "2026-06-14T09:31:00Z",
                                        "expiresAt": "2026-12-31T23:59:59Z",
                                        "expired": false,
                                        "senderName": "Tawanda Mpofu",
                                        "senderPhone": "+263782608767",
                                        "transferredAt": null,
                                        "transferredFromUserId": null,
                                        "transferredFromPhone": null,
                                        "redemptionCount": 1,
                                        "redemptions": [
                                          {
                                            "id": "fa1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9",
                                            "redeemedAt": "2026-06-14T09:31:00Z",
                                            "result": "SUCCESS",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "outletCode": "WESTGATE-TILL-3",
                                            "redeemerUserId": "33333333-3333-3333-3333-333333333333",
                                            "ipAddress": "41.220.10.5",
                                            "deviceFingerprint": "fp-deadbeef-0001",
                                            "reason": null,
                                            "amount": 5.0000,
                                            "reference": "TILL3-RCPT-88412",
                                            "balanceAfter": 0.0000
                                          }
                                        ],
                                        "paymentMethod": "ECOCASH",
                                        "orderRef": "VCH-4F9A1C22B7D3",
                                        "remainingBalance": 0.0000
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "No voucher with that id or code in this tenant",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found",
                                    value = "{ \"code\": \"404 NOT_FOUND\", \"message\": \"voucher not found\", \"data\": null }")))
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<VoucherDetail>> voucherDetail(@PathVariable String id) {
        UUID tenantId = tenantContext.requireTenantId();
        java.util.Set<UUID> readable = merchantAuthz.readableMerchants(tenantId);
        VoucherDetail detail = reporting.voucherDetail(tenantId, id, readable);
        return ResponseEntity.ok(ApiResult.ok("Voucher detail retrieved successfully",
                forCaller(detail, readable)));
    }

    @GetMapping(value = "/vouchers/export", produces = "text/csv")
    @Operation(summary = "Voucher CSV export — tenant / merchant / shop",
            description = "One fully-detailed row per voucher for the current tenant. Pass merchantId to scope to a " +
                          "merchant, or shopId to scope to an outlet (shopId wins). Same columns as VoucherDetail. " +
                          "The code column is grouped in fours with hyphens (7183-5026-4917-4053) — a raw " +
                          "16-digit number opened in a spreadsheet loses its last digit (15 significant digits) " +
                          "and would never redeem; hyphens keep the cell as text, and redeem accepts the code " +
                          "with them. Returns Content-Disposition: attachment; filename=vouchers.csv."
                    + ReportsPermissions.DOC_CODES_WITHHELD
                    + " Its search (`q`) does not match codes for that caller."
                    + PartnerVoucherCodes.DOC_REPORT
                    + " The last column, `codeLast4`, writes them as `****4053` so a spreadsheet keeps them as "
                    + "text; it is blank on every other row."
                    + " At most 2 exports run at once and 1 per account (`429 EXPORT_BUSY`, `Retry-After`). "
                    + "A file stops at 100,000 rows: the response then carries `X-Export-Truncated: true` and "
                    + "`X-Export-Row-Limit: 100000` (the file itself is a plain CSV); narrow the range or filters.")
    @ApiResponses({@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "CSV stream",
            content = @Content(mediaType = "text/csv", examples = @ExampleObject(name = "CSV", value =
                    "id,code,status,tenantId,merchantId,merchantName,shopId,shopName,templateId,templateName,batchId,"
                    + "issuerUserId,issuerPhone,issuerEmail,receiverUserId,receiverPhone,receiverName,voucherType,"
                    + "faceValue,currency,usesRemaining,deliveryChannel,campaignSource,issuedAt,deliveredAt,viewedAt,"
                    + "redeemedAt,expiresAt,expired,redemptionCount,"
                    + "senderName,senderPhone,transferredAt,transferredFromUserId,transferredFromPhone,"
                    + "paymentMethod,orderRef,remainingBalance,redeemScope,codeLast4\\n"
                    + "d2c8f0a1-0123-4567-1234-567890123456,7183-5026-4917-4053,REDEEMED,11111111-1111-1111-1111-111111111111,"
                    + "b4c0d2e3-2345-6789-abcd-ef0123456789,Innbucks Westgate,c5d1e3f4-3456-7890-abcd-ef0123456789,"
                    + "Westgate Branch,a1a1a1a1-1111-2222-3333-444444444444,Coffee Combo,,77777777-7777-7777-7777-777777777777,"
                    + "+263772000111,shopadmin@westgate.co.zw,33333333-3333-3333-3333-333333333333,+263771234567,Jane Moyo,"
                    + "SINGLE_USE,5.0000,USD,0,WHATSAPP,spring-2026,2026-06-01T08:00:00Z,2026-06-01T08:00:05Z,2026-06-02T18:20:00Z,"
                    + "2026-06-14T09:31:00Z,2026-12-31T23:59:59Z,false,1,"
                    + "Tawanda Mpofu,+263782608767,,,,FREE,,0.0000,MERCHANT,\\n"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "Another export is running (at most 2 at once, 1 per account). Retry-After says when to try again.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Export busy", value = """
                                    {
                                      "code": "EXPORT_BUSY",
                                      "message": "An export is already running. Please wait for it to finish, then try again.",
                                      "data": { "retryAfterSeconds": 30 }
                                    }
                                    """)))})
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public void vouchersExport(
            @RequestParam(required = false) Voucher.Status status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @ParameterObject com.innbucks.loyaltyservice.dto.VoucherReportFilters filters,
            jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        // Every attempt, refusals included, is one export_audit row (V87).
        audited(ExportAuditService.KIND_VOUCHERS,
                ExportAuditService.voucherFilters(status, from, to, filters), audit -> {
            // The exports off-switch (2026-12-18, "Kill switches that act"): 503
            // FEATURE_PAUSED, before the tenant is read or a header written.
            killSwitches.require(com.innbucks.loyaltyservice.service.KillSwitches.Feature.EXPORTS);
            UUID tenantId = tenantContext.requireTenantId();
            // merchantId / shopId are two of the filters (same query names as before).
            UUID merchantId = filters == null ? null : filters.merchantId();
            UUID shopId = filters == null ? null : filters.shopId();
            String level = shopId != null ? "SHOP" : merchantId != null ? "MERCHANT" : "TENANT";
            UUID scopeId = shopId != null ? shopId : merchantId;
            audit.scope(level, tenantId, merchantId, shopId);
            // A named shop or merchant must be the caller's; the tenant level is
            // narrowed to the caller's merchants.
            requireFilterOwnership(tenantId, filters);
            java.util.Set<UUID> readable = merchantAuthz.readableMerchants(tenantId);
            java.util.Set<UUID> scope = "TENANT".equals(level) ? readable : null;
            try (com.innbucks.loyaltyservice.service.ExportGate.Permit permit =
                         exportGate.acquire(com.innbucks.loyaltyservice.service.ExportGate.EXPORT_VOUCHERS)) {
                CsvResponseWriter out = new CsvResponseWriter(response, "vouchers.csv");
                // A partner voucher's last 4 only for that merchant's own staff (FC-79).
                runExport(permit, audit, out, () -> reporting.writeVoucherCsv(out, level, tenantId, scopeId, scope,
                        status, from, to, filters, ReportsPermissions.codesWithheld(), readable));
            }
        });
    }

    @GetMapping(value = "/vouchers/export/operator", produces = "text/csv")
    @Operation(summary = "Voucher CSV export — platform-wide (operator)",
            description = "One row per voucher across every real tenant (ticketing container tenant excluded). " +
                          "SUPER_ADMIN only. Same columns as the tenant-scoped export."
                    + ReportsPermissions.DOC_CODES_WITHHELD
                    + " Its search (`q`) does not match codes for that caller."
                    + PartnerVoucherCodes.DOC_REPORT
                    + " The last column, `codeLast4`, writes them as `****4053` so a spreadsheet keeps them as "
                    + "text; it is blank on every other row."
                    + " At most 2 exports run at once and 1 per account (`429 EXPORT_BUSY`, `Retry-After`). "
                    + "A file stops at 100,000 rows: the response then carries `X-Export-Truncated: true` and "
                    + "`X-Export-Row-Limit: 100000` (the file itself is a plain CSV); narrow the range or filters.")
    @ApiResponses({@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "CSV stream",
            content = @Content(mediaType = "text/csv",
                    examples = @ExampleObject(name = "CSV header",
                            value = "id,code,status,tenantId,merchantId,merchantName,...,expired,redemptionCount,"
                                    + "senderName,senderPhone,transferredAt,transferredFromUserId,transferredFromPhone,"
                                    + "paymentMethod,orderRef,remainingBalance,redeemScope,codeLast4\\n"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "Another export is running (at most 2 at once, 1 per account). Retry-After says when to try again.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Export busy", value = """
                                    {
                                      "code": "EXPORT_BUSY",
                                      "message": "An export is already running. Please wait for it to finish, then try again.",
                                      "data": { "retryAfterSeconds": 30 }
                                    }
                                    """)))})
    @PreAuthorize("hasRole('SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    @NoResourceCheck(NoResourceCheck.PLATFORM_ONLY)
    public void vouchersExportOperator(
            @RequestParam(required = false) Voucher.Status status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @ParameterObject com.innbucks.loyaltyservice.dto.VoucherReportFilters filters,
            jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        // Every attempt, refusals included, is one export_audit row (V87).
        audited(ExportAuditService.KIND_VOUCHERS_OPERATOR,
                ExportAuditService.voucherFilters(status, from, to, filters), audit -> {
            // The exports off-switch (2026-12-18, "Kill switches that act"): 503
            // FEATURE_PAUSED, before the tenant is read or a header written.
            killSwitches.require(com.innbucks.loyaltyservice.service.KillSwitches.Feature.EXPORTS);
            audit.scope("OPERATOR", null, filters == null ? null : filters.merchantId(),
                    filters == null ? null : filters.shopId());
            try (com.innbucks.loyaltyservice.service.ExportGate.Permit permit =
                         exportGate.acquire(com.innbucks.loyaltyservice.service.ExportGate.EXPORT_VOUCHERS)) {
                CsvResponseWriter out = new CsvResponseWriter(response, "vouchers-operator.csv");
                runExport(permit, audit, out, () -> reporting.writeVoucherCsv(out, "OPERATOR", null, null, null,
                        status, from, to, filters, ReportsPermissions.codesWithheld()));
            }
        });
    }

    /** One export's body, run under its audit attempt. */
    @FunctionalInterface
    private interface AuditedExport {
        void run(ExportAuditService.Attempt audit) throws java.io.IOException;
    }

    /**
     * Runs an export under one audit attempt (V87): whatever happens, exactly
     * one export_audit row is written when it ends, after the last byte, in its
     * own short transaction; a refusal is classified by the exception that
     * carried it. The audit write never throws, so it can neither break nor cut
     * short a file already sent, nor replace a refusal's answer.
     */
    private void audited(String kind, java.util.Map<String, Object> filters, AuditedExport body)
            throws java.io.IOException {
        ExportAuditService.Attempt audit = exportAudit.begin(kind, filters);
        try {
            body.run(audit);
        } catch (RuntimeException | java.io.IOException | Error e) {
            audit.thrown(e);
            throw e;
        } finally {
            audit.close();
        }
    }

    /**
     * Runs one export under its permit: records how it ended (a refusal before
     * the first row counts nothing; the audit classifies it from the
     * exception), and flushes what was written.
     */
    private static void runExport(com.innbucks.loyaltyservice.service.ExportGate.Permit permit,
                                  ExportAuditService.Attempt audit, CsvResponseWriter out,
                                  java.util.function.Supplier<ReportingService.ExportResult> export)
            throws java.io.IOException {
        try {
            ReportingService.ExportResult result = export.get();
            boolean truncated = result != null && result.truncated();
            permit.completed(truncated);
            audit.completed(result == null ? out.rowsWritten() : result.rows(), truncated);
        } catch (RuntimeException e) {
            if (out.started()) {
                permit.failed();
                audit.failed(out.rowsWritten());
            }
            throw e;
        } finally {
            out.close();
        }
    }
}

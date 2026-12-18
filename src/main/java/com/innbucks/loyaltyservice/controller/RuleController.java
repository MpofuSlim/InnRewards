package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.entity.Campaign;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.RuleAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import lombok.extern.slf4j.Slf4j;

import java.util.UUID;

@RestController
@Slf4j
@RequestMapping("/loyalty/rules")
@Tag(name = "Rules & Campaigns",
     description = "Earn-rate configuration. **Rules** define how many points are awarded per currency unit " +
                   "for each transaction type (PURCHASE, CARD_PAYMENT, QR_PAY, etc.) and may include caps " +
                   "and per-pocket targeting. **Campaigns** layer time-bound multipliers on top of rules " +
                   "(e.g. 2x weekend). Both are evaluated by RulesEngine on every transaction. Requires " +
                   "X-Tenant-Id.")
public class RuleController {

    private final RuleAdminService rules;
    private final TenantContext tenantContext;

    public RuleController(RuleAdminService rules, TenantContext tenantContext) {
        this.rules = rules;
        this.tenantContext = tenantContext;
    }

    @PostMapping
    @Operation(summary = "Create a loyalty rule",
            description = "Creates an earn-rate rule. **Two tiers of rules are supported — global and " +
                          "merchant-specific — and merchant-specific rules always win when both exist for " +
                          "the same transaction type.** " +
                          "With no `merchantId` the rule is the **tenant standard** (global baseline) that " +
                          "applies to every merchant in the tenant that has no override. The tenant's " +
                          "MERCHANT_ADMIN writes it — the tenant is the brand and its merchant admin runs every " +
                          "merchant under it — as may SUPER_ADMIN; a SHOP_ADMIN may not (`GLOBAL_RULE_ROLE`). With a " +
                          "`merchantId` (a SHOP_ADMIN's comes from its token) it is a **merchant-specific " +
                          "override** that supersedes the standard for that merchant only. `pointsPerUnit` × `multiplier` is applied to " +
                          "the transaction amount; `maxPointsPerTxn` caps the result if set.\n\n" +
                          "**Earning floor** — `minTransactionAmount` is the amount a transaction must reach " +
                          "before it earns anything: spend below it and the transaction still completes but " +
                          "awards ZERO points. A merchant rule that omits it inherits the global rule's floor.\n\n" +
                          "**Fees are set by InnBucks, not here.** `feeIssued` / `feeRedeemed` are what the " +
                          "merchant pays InnBucks, so only `loyalty-fees:manage` holders and SUPER_ADMIN may send " +
                          "them; anyone else gets `403 FEES_PLATFORM_ONLY`. Leave them out. InnBucks sets a " +
                          "tenant's default and a merchant's own fees through `/loyalty/fees`, and those beat any " +
                          "fee on a rule. A fee on a rule only applies while InnBucks has set neither: merchant " +
                          "rule → the merchant record's own fee → global rule → no fee. " +
                          "`GET /loyalty/merchants/fee-audit` lists every merchant issuing for free.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Rule created",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Rule created", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Rule created successfully",
                                      "data": {
                                        "id": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                        "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "transactionType": "PURCHASE",
                                        "pointsPerUnit": 1.000000,
                                        "multiplier": 1.0000,
                                        "maxPointsPerTxn": 500.0000,
                                        "pocket": "MAIN",
                                        "minTransactionAmount": 5.00,
                                        "feeIssuedType": "FIXED_PLUS_PERCENTAGE",
                                        "feeIssuedFixed": 0.300000,
                                        "feeIssuedPercentage": 2.5000,
                                        "feeRedeemedType": "FIXED",
                                        "feeRedeemedFixed": 0.150000,
                                        "feeRedeemedPercentage": 0.0000,
                                        "active": true,
                                        "startsAt": "2026-05-04T00:00:00Z",
                                        "endsAt": null,
                                        "createdAt": "2026-05-04T10:15:00Z"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation failure (missing required fields, negative earning floor, "
                            + "or an inconsistent fee schedule). Only when the host enforces the issuance type "
                            + "check (watch mode by default, which refuses nothing): EARN_TYPE_NOT_ALLOWED for a "
                            + "rule whose `transactionType` is TRANSFER, REDEMPTION or ADJUSTMENT.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Missing field", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "transactionType": "must not be null" }
                                            }
                                            """),
                                    @ExampleObject(name = "Rule for a type that can't earn (only when the host enforces it)",
                                            value = """
                                            {
                                              "code": "EARN_TYPE_NOT_ALLOWED",
                                              "message": "This transaction type can't earn points.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Negative earning floor", value = """
                                            {
                                              "code": "MIN_TXN_NEGATIVE",
                                              "message": "minTransactionAmount must be >= 0",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Inconsistent fee schedule", value = """
                                            {
                                              "code": "FEE_BOTH_REQUIRED",
                                              "message": "feeIssued: type=FIXED_PLUS_PERCENTAGE requires both fixed > 0 and percentage > 0",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "The tenant standard (no merchantId) is written by the tenant's merchant admin or a tenant-level role; a SHOP_ADMIN is refused (GLOBAL_RULE_ROLE). A merchant rule needs a merchant the caller administers (NOT_MERCHANT_OWNER). Fees on a rule need loyalty-fees:manage or SUPER_ADMIN (FEES_PLATFORM_ONLY).",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Tenant standard, not the tenant's merchant admin", value = """
                                            {
                                              "code": "GLOBAL_RULE_ROLE",
                                              "message": "Only the merchant admin who runs this tenant may create or change its tenant-wide (global) rule or campaign. Specify a merchantId to configure your own merchant instead.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Another business's merchant", value = """
                                            {
                                              "code": "NOT_MERCHANT_OWNER",
                                              "message": "You can only act on merchants you administer.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Fees sent by a merchant", value = """
                                            {
                                              "code": "FEES_PLATFORM_ONLY",
                                              "message": "Fees are set by InnBucks. Leave the fee fields out and InnBucks will set this merchant's fees.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "The scope (this merchant, or the tenant-wide standard) already has 20 active rules for "
                            + "this transaction type. Deactivate one first. SUPER_ADMIN is exempt.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Too many active rules", value = """
                                    {
                                      "code": "RULE_LIMIT_REACHED",
                                      "message": "This merchant already has 20 active rules for PURCHASE. Deactivate one before adding another.",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','TENANT_ADMIN','PLATFORM_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<LoyaltyRule>> create(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(mediaType = "application/json", examples = {
                            @ExampleObject(name = "Tenant standard (global rule)",
                                    description = "No merchantId — the baseline every merchant inherits: 1 point per "
                                            + "unit, no points under $5, and the standard voucher fees.",
                                    value = """
                                    {
                                      "transactionType": "PURCHASE",
                                      "pointsPerUnit": 1,
                                      "multiplier": 1,
                                      "pocket": "MAIN",
                                      "minTransactionAmount": 5.00,
                                      "feeIssued":   { "type": "FIXED_PLUS_PERCENTAGE", "fixed": 0.30, "percentage": 2.5 },
                                      "feeRedeemed": { "type": "FIXED",                 "fixed": 0.15, "percentage": 0 }
                                    }
                                    """),
                            @ExampleObject(name = "Merchant override",
                                    description = "Beats the global rule for this merchant only. Omitted fields keep "
                                            + "inheriting the standard — here the redeem fee does.",
                                    value = """
                                    {
                                      "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                      "transactionType": "PURCHASE",
                                      "pointsPerUnit": 2,
                                      "multiplier": 1,
                                      "maxPointsPerTxn": 500,
                                      "pocket": "MAIN",
                                      "minTransactionAmount": 2.00,
                                      "feeIssued": { "type": "PERCENTAGE", "fixed": 0, "percentage": 1 }
                                    }
                                    """),
                            @ExampleObject(name = "Earn rate only",
                                    description = "Pre-V29 shape — no floor, no fees, everything inherited.",
                                    value = """
                                    {
                                      "transactionType": "QR_PAY",
                                      "pointsPerUnit": 2,
                                      "multiplier": 1
                                    }
                                    """)
                    }))
            @Valid @RequestBody Dtos.RuleRequest req) {
        // Rule creation accepts a null merchantId (= tenant-wide global rule), so we
        // use the non-throwing helper instead of resolveMerchantId.
        UUID merchantId = CallerDetails.merchantIdOrBody(req.merchantId());
        LoyaltyRule data = rules.createRule(tenantContext.requireTenantId(), merchantId, req);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Rule created successfully", data));
    }

    @GetMapping
    @Operation(summary = "List rules for the current tenant",
            description = "Returns every rule belonging to the tenant — both merchant-specific and tenant-wide. " +
                          "Useful to audit which earn rates, earning floors and voucher fees are currently in " +
                          "effect. A null fee field means \"not configured at this level\": the merchant " +
                          "inherits the tenant-wide (global) rule's value."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Rules returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Paginated rules", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Rules retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "transactionType": "PURCHASE",
                                            "pointsPerUnit": 1.000000,
                                            "multiplier": 1.0000,
                                            "maxPointsPerTxn": 500.0000,
                                            "pocket": "MAIN",
                                            "minTransactionAmount": 5.00,
                                            "feeIssuedType": "FIXED_PLUS_PERCENTAGE",
                                            "feeIssuedFixed": 0.300000,
                                            "feeIssuedPercentage": 2.5000,
                                            "feeRedeemedType": "FIXED",
                                            "feeRedeemedFixed": 0.150000,
                                            "feeRedeemedPercentage": 0.0000,
                                            "active": true,
                                            "startsAt": "2026-05-01T00:00:00Z",
                                            "endsAt": null,
                                            "createdAt": "2026-05-01T08:00:00Z"
                                          },
                                          {
                                            "id": "e7f3a5b6-5678-9012-cdef-012345678901",
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "merchantId": null,
                                            "transactionType": "QR_PAY",
                                            "pointsPerUnit": 2.000000,
                                            "multiplier": 1.0000,
                                            "maxPointsPerTxn": null,
                                            "pocket": "MAIN",
                                            "minTransactionAmount": 2.00,
                                            "feeIssuedType": "PERCENTAGE",
                                            "feeIssuedFixed": 0.000000,
                                            "feeIssuedPercentage": 1.5000,
                                            "feeRedeemedType": null,
                                            "feeRedeemedFixed": null,
                                            "feeRedeemedPercentage": null,
                                            "active": true,
                                            "startsAt": null,
                                            "endsAt": null,
                                            "createdAt": "2026-04-30T12:00:00Z"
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
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','TENANT_ADMIN','PLATFORM_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    @NoResourceCheck(value = "TODO: tenant-wide. Lists every rule of the tenant, every merchant's, to a MERCHANT_ADMIN or SHOP_ADMIN; not narrowed to the caller's merchants (CLAUDE.md 2026-09-30).", knownGap = true)
    public ResponseEntity<ApiResult<PageResponse<LoyaltyRule>>> list(@ParameterObject Pageable pageable) {
        PageResponse<LoyaltyRule> data = PageResponse.from(
                rules.listRules(tenantContext.requireTenantId(), pageable));
        return ResponseEntity.ok(ApiResult.ok("Rules retrieved successfully", data));
    }

    @PostMapping("/{id}/deactivate")
    @Operation(summary = "Deactivate a rule",
            description = "Stops the rule from being applied to future transactions. Past transactions that " +
                          "earned points under this rule are unaffected. Use this rather than deletion so " +
                          "audit history (rule_id stamped on every transaction) remains valid. Only " +
                          "`active` changes: `endsAt` keeps whatever it held. " +
                          "The tenant's MERCHANT_ADMIN (or SUPER_ADMIN) can deactivate the tenant standard " +
                          "and the rules of merchants it administers; a SHOP_ADMIN only its own merchant's rules.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Rule deactivated",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Rule deactivated", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Rule deactivated successfully",
                                      "data": {
                                        "id": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                        "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "transactionType": "PURCHASE",
                                        "pointsPerUnit": 1.000000,
                                        "multiplier": 1.0000,
                                        "maxPointsPerTxn": 500.0000,
                                        "pocket": "MAIN",
                                        "minTransactionAmount": 5.00,
                                        "feeIssuedType": "FIXED_PLUS_PERCENTAGE",
                                        "feeIssuedFixed": 0.300000,
                                        "feeIssuedPercentage": 2.5000,
                                        "feeRedeemedType": "FIXED",
                                        "feeRedeemedFixed": 0.150000,
                                        "feeRedeemedPercentage": 0.0000,
                                        "active": false,
                                        "startsAt": "2026-05-01T00:00:00Z",
                                        "endsAt": null,
                                        "createdAt": "2026-05-01T08:00:00Z"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "No rule with this id",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "rule not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Deactivating the tenant standard needs the tenant's merchant admin or a tenant-level role (GLOBAL_RULE_ROLE); a merchant rule needs a merchant the caller administers (NOT_MERCHANT_OWNER); a rule of another tenant is CROSS_TENANT.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Tenant standard, not the tenant's merchant admin", value = """
                                            {
                                              "code": "GLOBAL_RULE_ROLE",
                                              "message": "Only the merchant admin who runs this tenant may create or change its tenant-wide (global) rule or campaign. Specify a merchantId to configure your own merchant instead.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Another business's merchant", value = """
                                            {
                                              "code": "NOT_MERCHANT_OWNER",
                                              "message": "You can only act on merchants you administer.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Another tenant's rule", value = """
                                            {
                                              "code": "CROSS_TENANT",
                                              "message": "wrong tenant",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','TENANT_ADMIN','PLATFORM_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<LoyaltyRule>> deactivate(@PathVariable UUID id) {
        // Scope authorization lives in the service now (keyed on the rule's own
        // scope + the caller's role), so it can't be bypassed by a MERCHANT_ADMIN
        // whose merchant claim is null.
        LoyaltyRule data = rules.deactivateRule(tenantContext.requireTenantId(), id);
        return ResponseEntity.ok(ApiResult.ok("Rule deactivated successfully", data));
    }

    @PostMapping("/campaigns")
    @Operation(summary = "Launch a time-bound campaign",
            description = "Creates a campaign that multiplies points earned during the [startsAt, endsAt] " +
                          "window. RulesEngine picks the highest-multiplier active campaign per transaction. " +
                          "Scope to a merchant (`merchantId` set) or the whole tenant.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Campaign created",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Campaign created", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Campaign created successfully",
                                      "data": {
                                        "id": "f8a4b6c7-6789-0123-def0-123456789012",
                                        "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "name": "Weekend 2x Points",
                                        "multiplier": 2.0000,
                                        "transactionType": "PURCHASE",
                                        "startsAt": "2026-05-04T00:00:00Z",
                                        "endsAt": "2026-05-31T23:59:59Z",
                                        "active": true,
                                        "matchedTransactions": 0,
                                        "createdAt": "2026-05-04T09:30:00Z"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Bean validation (a missing field; field detail in `data`), or BAD_DATES "
                            + "when `endsAt` is before `startsAt`. Only when the host enforces the issuance type "
                            + "check (watch mode by default, which refuses nothing): EARN_TYPE_NOT_ALLOWED for a "
                            + "campaign whose `transactionType` is TRANSFER, REDEMPTION or ADJUSTMENT (a campaign "
                            + "with no `transactionType` is never refused).",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Validation error", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Validation failed",
                                      "data": { "endsAt": "must not be null" }
                                    }
                                    """),
                                    @ExampleObject(name = "Window ends before it starts", value = """
                                    {
                                      "code": "BAD_DATES",
                                      "message": "endsAt must be after startsAt",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Campaign for a type that can't earn (only when the host enforces it)",
                                            value = """
                                    {
                                      "code": "EARN_TYPE_NOT_ALLOWED",
                                      "message": "This transaction type can't earn points.",
                                      "data": null
                                    }
                                    """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "A campaign with that name already exists for this (tenant, merchant) scope (case-insensitive), "
                            + "or the scope already has 20 campaigns that have not ended (SUPER_ADMIN is exempt)",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Name taken", value = """
                                    {
                                      "code": "CAMPAIGN_NAME_TAKEN",
                                      "message": "A campaign with that name already exists.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Too many campaigns", value = """
                                    {
                                      "code": "CAMPAIGN_LIMIT_REACHED",
                                      "message": "This merchant already has 20 campaigns that have not ended. Wait for one to end before adding another.",
                                      "data": null
                                    }
                                    """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "A tenant-wide campaign (no merchantId) is created by the tenant's merchant admin or a tenant-level role (GLOBAL_RULE_ROLE); a merchant campaign needs a merchant the caller administers (NOT_MERCHANT_OWNER).",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Tenant standard, not the tenant's merchant admin", value = """
                                            {
                                              "code": "GLOBAL_RULE_ROLE",
                                              "message": "Only the merchant admin who runs this tenant may create or change its tenant-wide (global) rule or campaign. Specify a merchantId to configure your own merchant instead.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Another business's merchant", value = """
                                            {
                                              "code": "NOT_MERCHANT_OWNER",
                                              "message": "You can only act on merchants you administer.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','TENANT_ADMIN','PLATFORM_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Campaign>> createCampaign(@Valid @RequestBody Dtos.CampaignRequest req) {
        // Campaigns, like rules, may be tenant-wide when no merchant scope is supplied.
        Campaign data = rules.createCampaign(tenantContext.requireTenantId(),
                CallerDetails.merchantIdOrBody(req.merchantId()), req);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Campaign created successfully", data));
    }

    @GetMapping("/campaigns")
    @Operation(summary = "List campaigns for the current tenant",
            description = "Returns past, current, and future campaigns. Filter client-side by " +
                          "`startsAt`/`endsAt` to find live ones."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Campaigns returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Paginated campaigns", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Campaigns retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "f8a4b6c7-6789-0123-def0-123456789012",
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "name": "Weekend 2x Points",
                                            "multiplier": 2.0000,
                                            "transactionType": "PURCHASE",
                                            "startsAt": "2026-05-04T00:00:00Z",
                                            "endsAt": "2026-05-31T23:59:59Z",
                                            "active": true,
                                            "matchedTransactions": 142,
                                            "createdAt": "2026-05-01T09:30:00Z"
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
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','TENANT_ADMIN','PLATFORM_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    @NoResourceCheck(value = "TODO: tenant-wide. Lists every campaign of the tenant, every merchant's, to a MERCHANT_ADMIN or SHOP_ADMIN; not narrowed to the caller's merchants (CLAUDE.md 2026-09-30).", knownGap = true)
    public ResponseEntity<ApiResult<PageResponse<Campaign>>> listCampaigns(@ParameterObject Pageable pageable) {
        PageResponse<Campaign> data = PageResponse.from(
                rules.listCampaigns(tenantContext.requireTenantId(), pageable));
        return ResponseEntity.ok(ApiResult.ok("Campaigns retrieved successfully", data));
    }
}

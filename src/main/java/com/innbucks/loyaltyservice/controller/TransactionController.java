package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.RedemptionService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.TransferService;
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

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@RestController
@Slf4j
@RequestMapping("/loyalty")
@Tag(name = "Transactions",
     description = "Points lifecycle: earn, redeem, adjust, reverse, transfer. Every successful transaction " +
                   "writes an immutable row to `points_ledger` and stamps the rule_id/campaign_id used, " +
                   "so balances can always be reconstructed from the ledger. Requires X-Tenant-Id.")
public class TransactionController {

    private final TransactionService transactions;
    private final TransferService transferService;
    private final RedemptionService redemptionService;
    private final TenantContext tenantContext;
    private final com.innbucks.loyaltyservice.service.UserService users;

    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz;
    private final com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral;
    private final com.innbucks.loyaltyservice.service.TillReversalGuard reversalGuard;
    private final com.innbucks.loyaltyservice.service.TillPresence tillPresence;

    public TransactionController(TransactionService transactions, TransferService transferService,
                                 RedemptionService redemptionService, TenantContext tenantContext,
                                 com.innbucks.loyaltyservice.service.UserService users,
                                 com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz,
                                 com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral,
                                 com.innbucks.loyaltyservice.service.TillReversalGuard reversalGuard,
                                 com.innbucks.loyaltyservice.service.TillPresence tillPresence) {
        this.tillPresence = tillPresence;
        this.eligibilityDeferral = eligibilityDeferral;
        this.reversalGuard = reversalGuard;
        this.transactions = transactions;
        this.transferService = transferService;
        this.redemptionService = redemptionService;
        this.tenantContext = tenantContext;
        this.users = users;
        this.merchantAuthz = merchantAuthz;
    }

    @PostMapping("/transactions")
    @Operation(summary = "Post an earn transaction",
            description = "Awards points for a customer purchase or QR pay. RulesEngine selects the most " +
                          "specific active rule + highest active campaign multiplier and writes one row to " +
                          "`points_ledger`. Idempotent on `(merchantId, reference)` — duplicate references " +
                          "return DUPLICATE_REFERENCE so POS retries can be safely repeated. Rejects with " +
                          "USER_BLOCKED if the loyalty user is blocked from the program.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Transaction posted",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Transaction posted", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Transaction posted successfully",
                                      "data": {
                                        "id": "11111111-2222-3333-4444-555555555555",
                                        "type": "PURCHASE",
                                        "amount": 100.00,
                                        "pointsDelta": 100.0000,
                                        "balanceAfter": 5100.0000,
                                        "ruleId": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                        "campaignId": "f8a4b6c7-6789-0123-def0-123456789012",
                                        "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                        "postedBy": "e9d3b7a2-6f10-4c58-9b21-7d4e8a5c3f01",
                                        "channel": "TYPED_PHONE",
                                        "reference": "POS-20260504-0001",
                                        "createdAt": "2026-05-04T11:00:00Z",
                                        "invoiceId": null,
                                        "currency": "USD",
                                        "baseAmount": 100.00
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation error, or REFERENCE_REQUIRED — staff-typed PURCHASE / "
                            + "CARD_PAYMENT earns must name the till's receipt reference so every sale "
                            + "earn reconciles against a receipt. Only when the host enforces the issuance "
                            + "limits (they run in watch mode by default, which refuses nothing): "
                            + "EARN_TYPE_NOT_ALLOWED (a TRANSFER, REDEMPTION or ADJUSTMENT earn), "
                            + "SALE_AMOUNT_TOO_LARGE (the sale's USD value is above the ceiling), EARN_TOO_LARGE "
                            + "(more points than one sale may earn) or EARN_RATE_TOO_HIGH (the rule and campaign "
                            + "rate is above the maximum). Nothing is written on any of them.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Validation error", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "userId": "must not be null" }
                                            }
                                            """),
                                    @ExampleObject(name = "Type that can't earn (only when the host enforces it)",
                                            value = """
                                            {
                                              "code": "EARN_TYPE_NOT_ALLOWED",
                                              "message": "This transaction type can't earn points.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Sale above the ceiling (only when the host enforces it)",
                                            value = """
                                            {
                                              "code": "SALE_AMOUNT_TOO_LARGE",
                                              "message": "This sale is above the largest amount that can earn points.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Too many points for one sale (only when the host enforces it)",
                                            value = """
                                            {
                                              "code": "EARN_TOO_LARGE",
                                              "message": "This sale earns more points than one sale may.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Points rate above the maximum (only when the host enforces it)",
                                            value = """
                                            {
                                              "code": "EARN_RATE_TOO_HIGH",
                                              "message": "The points rate for this sale is above the allowed maximum.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "DUPLICATE_REFERENCE — this (merchantId, reference) was already posted. "
                            + "Treat as success: the earn landed on the first attempt. Separately, 403 covers "
                            + "USER_BLOCKED, SELF_EARN (a staff member may not credit their own phone) and "
                            + "STAFF_RECIPIENT (nor any colleague's phone at the same merchant) — both "
                            + "refused AND fraud-logged — while MERCHANT_INACTIVE / "
                            + "RECIPIENT_REQUIRED / INVALID_AMOUNT return 400.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Duplicate reference", value = """
                                    {
                                      "code": "DUPLICATE_REFERENCE",
                                      "message": "transaction with this merchant reference already exists",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "ISSUANCE_LIMIT_REACHED, only when the host enforces the issuance budgets "
                            + "(they run in watch mode by default, which refuses nothing): the points issued in "
                            + "the rolling window (24 hours by default) by the same cashier or API key, the same "
                            + "shop or the same merchant, plus this earn, would pass that budget. Nothing was "
                            + "written; it is not a duplicate, so do not treat it as success. Try again later.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Issuance budget reached (only when the host enforces it)",
                                    value = """
                                    {
                                      "code": "ISSUANCE_LIMIT_REACHED",
                                      "message": "This shop has issued the most points allowed for now. Please try again later.",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('SHOP_USER','SHOP_ADMIN','MERCHANT_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Dtos.TransactionResponse>> post(@Valid @RequestBody Dtos.TransactionRequest req) {
        UUID tenantId = tenantContext.requireTenantId();
        UUID merchantId = CallerDetails.resolveMerchantId(req.merchantId());
        // Object-level merchant ownership (F05). A MERCHANT_ADMIN carries no
        // merchantId claim (V51), so resolveMerchantId takes the body value and
        // the earn used to land against any merchant the caller named in a
        // shared tenant. Bind it to a merchant the caller administers (SHOP_USER
        // / SHOP_ADMIN by their pinned claim, MERCHANT_ADMIN by organization,
        // SUPER_ADMIN exempt) before any points are minted. The S2S, guest-
        // checkout and QR earn paths run through other controllers and are
        // unaffected.
        merchantAuthz.requireCallerAdministersMerchant(tenantId, merchantId);
        // Load the STAFF_RECIPIENT snapshot before the earn's transaction opens,
        // so the guard inside it never waits on user-service. Never refuses.
        transactions.prewarmStaffRecipientGuard(tenantId, merchantId);
        // A refused earn's evidence (SELF_EARN, STAFF_RECIPIENT) is written after
        // the earn's transaction has ended, never inside it (FC-96).
        Dtos.TransactionResponse data = com.innbucks.loyaltyservice.service.FraudEvidence.run(() -> transactions.post(tenantId, merchantId, req,
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Transaction posted successfully", data));
    }

    @PostMapping("/transactions/{id}/reverse")
    @Operation(summary = "Reverse a transaction",
            description = "Issues a compensating ledger entry that negates the points originally awarded by " +
                          "transaction `{id}`. The original row is preserved (immutable ledger). Used for " +
                          "refunds and chargebacks. Optional JSON body: `{ \"reason\": \"...\" }`.\n\n" +
                          "Supervisors (SHOP_ADMIN, MERCHANT_ADMIN, SUPER_ADMIN) reverse any transaction of their " +
                          "merchant. A POS API key's till token reverses only the earns and points burns that same " +
                          "key posted, within 30 days (`loyalty.pos.reversal-window-days`). A cashier signed in as " +
                          "a person cannot reverse.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Transaction reversed",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Reversal posted", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Transaction reversed successfully",
                                      "data": {
                                        "id": "22222222-3333-4444-5555-666666666666",
                                        "type": "ADJUSTMENT",
                                        "amount": 100.00,
                                        "pointsDelta": -100.0000,
                                        "balanceAfter": 5000.0000,
                                        "ruleId": null,
                                        "campaignId": null,
                                        "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                        "postedBy": "f4a8c2d6-1e39-4b77-8c05-2a9d6e4b8f12",
                                        "channel": null,
                                        "reference": "REV-POS-20260504-0001",
                                        "createdAt": "2026-05-04T12:30:00Z",
                                        "invoiceId": null,
                                        "currency": "USD",
                                        "baseAmount": null
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Not allowed to reverse this transaction",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Cashier, not a supervisor", value = """
                                            {
                                              "code": "REVERSAL_NOT_PERMITTED",
                                              "message": "Only a supervisor can reverse a transaction.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "API key, not its own sale", value = """
                                            {
                                              "code": "REVERSAL_NOT_PERMITTED",
                                              "message": "This API key can only reverse sales it posted. Ask a supervisor to reverse this one.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "API key, sale too old", value = """
                                            {
                                              "code": "REVERSAL_WINDOW_PASSED",
                                              "message": "This sale is more than 30 days old. Ask a supervisor to reverse it.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Another merchant's transaction", value = """
                                            {
                                              "code": "NOT_MERCHANT_OWNER",
                                              "message": "You can only act on merchants you administer.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Original transaction not found",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "transaction not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "ALREADY_REVERSED — a compensating entry already exists. Treat as success; "
                            + "the original sale IS reversed. A cross-merchant or cross-tenant attempt returns 403.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Already reversed", value = """
                                    {
                                      "code": "ALREADY_REVERSED",
                                      "message": "This transaction has already been reversed.",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    // SHOP_USER is admitted only so a POS API key's till token reaches the
    // guard; the guard refuses every SHOP_USER that is a person.
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN','SHOP_USER')")
    public ResponseEntity<ApiResult<Dtos.TransactionResponse>> reverse(@PathVariable UUID id,
                                            @Valid @RequestBody(required = false) Dtos.PointsReverseRequestDTO body) {
        reversalGuard.requireMayReverse();
        String reason = body == null ? null : body.reason();
        UUID tenantId = tenantContext.requireTenantId();
        reversalGuard.check(tenantId, id);
        Dtos.TransactionResponse data = transactions.reverse(tenantId, id, reason);
        return ResponseEntity.ok(ApiResult.ok("Transaction reversed successfully", data));
    }

    @PostMapping("/transactions/adjust")
    @Operation(summary = "Manually adjust a user's points",
            description = "Operator escape hatch — credits or debits points outside the normal earn/redeem " +
                          "flow. Body: `{ userId, merchantId, points, reason }` where `points` may be " +
                          "positive (credit) or negative (debit). Always recorded in the ledger with " +
                          "type=ADJUSTMENT for audit.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Adjustment applied",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Adjustment applied", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Adjustment applied successfully",
                                      "data": {
                                        "id": "33333333-4444-5555-6666-777777777777",
                                        "type": "ADJUSTMENT",
                                        "amount": null,
                                        "pointsDelta": 250.0000,
                                        "balanceAfter": 5250.0000,
                                        "ruleId": null,
                                        "campaignId": null,
                                        "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                        "postedBy": "f4a8c2d6-1e39-4b77-8c05-2a9d6e4b8f12",
                                        "channel": null,
                                        "reference": "Goodwill credit",
                                        "createdAt": "2026-05-04T13:15:00Z",
                                        "invoiceId": null,
                                        "currency": "USD",
                                        "baseAmount": null
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Malformed body (bad UUID / non-numeric points). The Jackson cause is "
                            + "logged, never echoed, so the message is always the fixed one below. A body "
                            + "that parses but fails bean validation is a different 400: "
                            + "`\"message\": \"Validation failed\"` with the offending field in `data`. "
                            + "Since 2026-12-16 `points` is a WHOLE number other than 0: 0 is "
                            + "`ADJUSTMENT_ZERO`, a fraction `ADJUSTMENT_WHOLE_POINTS_ONLY`; nothing is posted.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Bad request", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Malformed or unreadable request body.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Zero points", value = """
                                            {
                                              "code": "ADJUSTMENT_ZERO",
                                              "message": "An adjustment must move at least 1 point.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "A fraction of a point", value = """
                                            {
                                              "code": "ADJUSTMENT_WHOLE_POINTS_ONLY",
                                              "message": "Points can only be adjusted in whole numbers.",
                                              "data": null
                                            }
                                            """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "User or merchant not found",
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
                    description = "ADJUSTMENT_LIMIT_EXCEEDED (one adjustment larger than the operator's "
                            + "per-adjustment ceiling) or ADJUSTMENT_DAILY_LIMIT_EXCEEDED (the operator's "
                            + "adjustments in the last 24 hours would pass their daily ceiling): nothing is "
                            + "posted, the refusal is recorded, and a SUPER_ADMIN (no ceiling on this endpoint) "
                            + "can post it. Since 2026-12-16 also by COUNT, each refused the same way: "
                            + "ADJUSTMENT_COUNT_LIMIT_EXCEEDED (the operator posted "
                            + "`loyalty.adjustment.max-count-per-operator`, default 200, in the last 24 hours) "
                            + "and ADJUSTMENT_CUSTOMER_LIMIT_EXCEEDED (the customer account received "
                            + "`max-count-per-customer`, default 10). NOT_MERCHANT_OWNER for a merchant the "
                            + "caller does not administer; the generic 403 for a role that may not adjust.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Over the per-adjustment ceiling", value = """
                                            {
                                              "code": "ADJUSTMENT_LIMIT_EXCEEDED",
                                              "message": "That adjustment is larger than you're allowed to post. Ask a super admin to make it.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Over the daily ceiling", value = """
                                            {
                                              "code": "ADJUSTMENT_DAILY_LIMIT_EXCEEDED",
                                              "message": "You've reached your daily adjustment limit. Ask a super admin to make this one.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Too many adjustments by this operator", value = """
                                            {
                                              "code": "ADJUSTMENT_COUNT_LIMIT_EXCEEDED",
                                              "message": "You've posted the most adjustments allowed in 24 hours. Ask a super admin to make this one.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Too many adjustments for this customer", value = """
                                            {
                                              "code": "ADJUSTMENT_CUSTOMER_LIMIT_EXCEEDED",
                                              "message": "This customer has had the most adjustments allowed in 24 hours. Ask a super admin to make this one.",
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
                                    @ExampleObject(name = "Role may not adjust", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "You don't have permission to do that.",
                                              "data": null
                                            }
                                            """)}
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Dtos.TransactionResponse>> adjust(@Valid @RequestBody Dtos.PointsAdjustRequestDTO body) {
        UUID tenantId = tenantContext.requireTenantId();
        // Resolve the effective merchant (SHOP_ADMIN → JWT claim, MERCHANT_ADMIN →
        // body) and enforce the caller administers it, so a merchant admin can't
        // adjust points against another merchant in the tenant.
        UUID merchantId = CallerDetails.resolveMerchantId(body.merchantId());
        merchantAuthz.requireCallerAdministersMerchant(tenantId, merchantId);
        // A refused adjustment's evidence is written after its transaction (FC-96).
        Dtos.TransactionResponse data = com.innbucks.loyaltyservice.service.FraudEvidence.run(() -> transactions.adjust(tenantId,
                body.userId(), merchantId, body.points(), body.reason()));
        return ResponseEntity.ok(ApiResult.ok("Adjustment applied successfully", data));
    }

    @GetMapping("/users/{id}/transactions")
    @Operation(summary = "Get a user's recent transactions",
            description = "Returns the most recent transactions for the loyalty user `{id}` (the LoyaltyUser " +
                          "UUID, not the user-service userId). Powers the SuperApp activity feed. `balanceAfter` " +
                          "is always null on this list (the running balance is recorded only on write paths); " +
                          "read the wallet for the current balance. `channel` is set on earns only.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Transactions returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Paginated transactions", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Transactions retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "11111111-2222-3333-4444-555555555555",
                                            "type": "PURCHASE",
                                            "amount": 100.00,
                                            "pointsDelta": 100.0000,
                                            "balanceAfter": null,
                                            "ruleId": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                            "campaignId": null,
                                            "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                            "postedBy": "e9d3b7a2-6f10-4c58-9b21-7d4e8a5c3f01",
                                            "channel": "TYPED_PHONE",
                                            "reference": "POS-20260504-0001",
                                            "createdAt": "2026-05-04T11:00:00Z",
                                            "invoiceId": "9c1f0b8e-3a25-4d76-8f19-6b0c2e4a7d53",
                                            "currency": "USD",
                                            "baseAmount": 100.00
                                          },
                                          {
                                            "id": "22222222-3333-4444-5555-666666666666",
                                            "type": "REDEMPTION",
                                            "amount": 5.00,
                                            "pointsDelta": -500.0000,
                                            "balanceAfter": null,
                                            "ruleId": null,
                                            "campaignId": null,
                                            "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                            "postedBy": "e9d3b7a2-6f10-4c58-9b21-7d4e8a5c3f01",
                                            "channel": null,
                                            "reference": "POS-20260504-0002",
                                            "createdAt": "2026-05-04T12:00:00Z",
                                            "invoiceId": null,
                                            "currency": "USD",
                                            "baseAmount": 5.00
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
    @PreAuthorize("hasAnyRole('CUSTOMER','MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<PageResponse<Dtos.TransactionResponse>>> recent(@PathVariable UUID id,
                                                                                    @ParameterObject Pageable pageable) {
        // Gate 1 — tenant scope. Every other tenant-scoped endpoint requires
        // this header; this one used to be the exception and returned data
        // across tenants. Closes that gap.
        UUID tenantId = tenantContext.requireTenantId();
        // Gate 2 — cross-tenant guard. users.require throws CROSS_TENANT if
        // the target user belongs to a different tenant than the header. After
        // this line we know the LoyaltyUser is genuinely in this tenant.
        var target = users.require(tenantId, id);
        // Gate 3 — identity. A plain CUSTOMER can only read their own ledger.
        // Admin roles (SUPER_ADMIN, MERCHANT_ADMIN, SHOP_ADMIN) bypass — they're
        // explicitly allowed to inspect any user in their tenant for support/ops.
        users.requireCallerOwnsOrIsAdmin(target);
        PageResponse<Dtos.TransactionResponse> data = PageResponse.from(transactions.recentForUser(id, pageable));
        return ResponseEntity.ok(ApiResult.ok("Transactions retrieved successfully", data));
    }

    @GetMapping("/transactions/my-shop")
    @Operation(summary = "Get this shop's transactions",
            description = "Returns every loyalty transaction stamped with the caller's shopId, most " +
                          "recent first. For shop staff the shopId comes from the authenticated JWT " +
                          "(SHOP_USER and SHOP_ADMIN tokens carry it) and `shopId` is ignored, so a " +
                          "cashier sees only their own outlet's earn / redemption / reversal feed. " +
                          "SUPER_ADMIN has no shop on its token and passes `?shopId=` to read any " +
                          "shop's feed in the X-Tenant-Id tenant."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Transactions returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Paginated transactions", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Transactions retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "11111111-2222-3333-4444-555555555555",
                                            "type": "PURCHASE",
                                            "amount": 100.00,
                                            "pointsDelta": 100.0000,
                                            "balanceAfter": null,
                                            "ruleId": "d6e2f4a5-4567-8901-bcde-f01234567890",
                                            "campaignId": null,
                                            "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                            "postedBy": "e9d3b7a2-6f10-4c58-9b21-7d4e8a5c3f01",
                                            "channel": "TYPED_PHONE",
                                            "reference": "POS-20260504-0001",
                                            "createdAt": "2026-05-04T11:00:00Z",
                                            "invoiceId": "9c1f0b8e-3a25-4d76-8f19-6b0c2e4a7d53",
                                            "currency": "USD",
                                            "baseAmount": 100.00
                                          },
                                          {
                                            "id": "22222222-3333-4444-5555-666666666666",
                                            "type": "REDEMPTION",
                                            "amount": 5.00,
                                            "pointsDelta": -500.0000,
                                            "balanceAfter": null,
                                            "ruleId": null,
                                            "campaignId": null,
                                            "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                            "postedBy": "e9d3b7a2-6f10-4c58-9b21-7d4e8a5c3f01",
                                            "channel": "TYPED_PHONE",
                                            "reference": "VOUCHER:4829137605128368",
                                            "createdAt": "2026-05-04T12:00:00Z",
                                            "invoiceId": null,
                                            "currency": "USD",
                                            "baseAmount": 5.00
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
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "No shop to read: the JWT carries no shopId and no `shopId` was passed",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "No shop scope", value = """
                                    {
                                      "code": "SHOP_REQUIRED",
                                      "message": "Choose a shop: pass shopId, or sign in as that shop's staff.",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Missing or invalid bearer token",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Unauthenticated", value = """
                                    {
                                      "code": "INVALID_TOKEN",
                                      "message": "Token is invalid or expired",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('SHOP_USER','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<PageResponse<Dtos.TransactionResponse>>> myShop(
            @RequestParam(value = "shopId", required = false) UUID requestedShopId,
            @ParameterObject Pageable pageable) {
        UUID tenantId = tenantContext.requireTenantId();
        // Shop staff are pinned to the shop on their token; a shopId they send is
        // ignored. SUPER_ADMIN oversees every shop and has none on its token, so
        // it names one — still bounded to the X-Tenant-Id tenant by MerchantAuthz.
        // Read-only platform access names one the same way.
        UUID shopId = CallerDetails.currentShopId();
        if (shopId == null && requestedShopId != null
                && com.innbucks.loyaltyservice.security.AccessPolicy.namesAnyShop()) {
            merchantAuthz.requireCallerMayReadShop(tenantId, requestedShopId);
            shopId = requestedShopId;
        }
        if (shopId == null) {
            throw com.innbucks.loyaltyservice.exception.LoyaltyException.badRequest(
                    "SHOP_REQUIRED",
                    "Choose a shop: pass shopId, or sign in as that shop's staff.");
        }
        PageResponse<Dtos.TransactionResponse> data = PageResponse.from(
                transactions.recentForShop(tenantId, shopId, pageable));
        return ResponseEntity.ok(ApiResult.ok("Transactions retrieved successfully", data));
    }

    @PostMapping("/transfer")
    @Operation(summary = "Transfer points between users (P2P)",
            description = "Moves points from `fromUserId` to `toUserId` atomically using canonical-order " +
                          "wallet locking to avoid deadlocks. Both must belong to the current tenant. " +
                          "Returns the sender's new balance.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Transfer completed",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Transfer ok", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Transfer completed successfully",
                                      "data": {
                                        "status": "OK",
                                        "newSenderBalance": 4500.0000
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Bean validation on the body (e.g. `reason` over 100 characters), or one of "
                            + "INSUFFICIENT_FUNDS (the sender's "
                            + "wallet cannot cover it), BAD_AMOUNT, SELF_TRANSFER, RECIPIENT_REQUIRED, "
                            + "NO_MERCHANT_CONTEXT, TRANSFER_WHOLE_POINTS_ONLY (points must be a whole number), "
                            + "TRANSFER_BELOW_MINIMUM (under the cell's minimum, 1 point by default), BAD_PHONE "
                            + "(`toPhone` is not a phone number) or RECIPIENT_NOT_LOCAL_MOBILE (`toPhone` is a "
                            + "landline or another country's number). Only when the host enforces the transfer "
                            + "value limits (watch mode by default, which refuses nothing): "
                            + "TRANSFER_ABOVE_MAXIMUM (more points than one transfer may move, 50000 by default). "
                            + "A cross-tenant sender or recipient returns 403. "
                            + "Branch on `code`: bean validation is the status-format \"400 BAD_REQUEST\" "
                            + "with the offending field in `data`, while the rest keep their domain code "
                            + "and a `data` of null.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Validation error", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "points": "must be greater than 0" }
                                            }
                                            """),
                                    @ExampleObject(name = "Note too long", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "reason": "size must be between 0 and 100" }
                                            }
                                            """),
                                    @ExampleObject(name = "Insufficient funds", value = """
                                            {
                                              "code": "INSUFFICIENT_FUNDS",
                                              "message": "You don't have enough loyalty points for this.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "A fraction of a point", value = """
                                            {
                                              "code": "TRANSFER_WHOLE_POINTS_ONLY",
                                              "message": "Points can only be transferred in whole numbers.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Under the minimum", value = """
                                            {
                                              "code": "TRANSFER_BELOW_MINIMUM",
                                              "message": "You can transfer at least 1 point.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Not a local mobile number", value = """
                                            {
                                              "code": "RECIPIENT_NOT_LOCAL_MOBILE",
                                              "message": "Points can only be sent to a local mobile number.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Above the per-transfer maximum (only when the host enforces it)",
                                            value = """
                                            {
                                              "code": "TRANSFER_ABOVE_MAXIMUM",
                                              "message": "You can transfer at most 50000 points at a time.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "TRANSFER_LIMIT_REACHED: the sender has made the cell's maximum number of "
                            + "transfers in the window (by default 20 in 24 hours, across every tenant, since "
                            + "the wallet is the phone's). Nothing moved; try again later. "
                            + "TRANSFER_VALUE_LIMIT_REACHED, only when the host enforces the transfer value "
                            + "limits (they run in watch mode by default, which refuses nothing): the points the "
                            + "sender's wallet sent in the window, plus this transfer, would pass the cell's "
                            + "maximum (by default 100000 in 24 hours). Nothing moved. The numbers in the "
                            + "messages are the cell's.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Sender's limit reached", value = """
                                            {
                                              "code": "TRANSFER_LIMIT_REACHED",
                                              "message": "You've made 20 transfers in the last 24 hours. Please try again later.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Sender's value limit reached (only when the host enforces it)",
                                            value = """
                                            {
                                              "code": "TRANSFER_VALUE_LIMIT_REACHED",
                                              "message": "You can transfer at most 100000 points in 24 hours.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            )
    })
    @PreAuthorize("hasAnyRole('CUSTOMER','MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Map<String, Object>>> transfer(@Valid @RequestBody Dtos.TransferRequest req) {
        // A spend: the V44 eligibility check runs outside its transaction
        // (EligibilityDeferral), so the gate never holds a connection across it.
        UUID tenantId = tenantContext.requireTenantId();
        BigDecimal balance = eligibilityDeferral.run(() -> transferService.transfer(tenantId, req));
        Map<String, Object> data = Map.of("status", "OK", "newSenderBalance", balance);
        return ResponseEntity.ok(ApiResult.ok("Transfer completed successfully", data));
    }

    @PostMapping("/redeem")
    @Operation(summary = "Redeem points (raw, non-voucher)",
            description = "Burns points from the user's main wallet at the merchant's redeem rate without " +
                          "going through a voucher. Used by checkout flows that apply a points discount " +
                          "directly. For voucher-based redemption, use `POST /loyalty/vouchers/redeem`.\n\n" +
                          "**Who may burn whose points.** A CUSTOMER burns only their OWN wallet. Staff burn a " +
                          "customer's points on their behalf — the till's cashier (SHOP_USER) included — but only " +
                          "at a merchant they work for: SHOP_ADMIN / SHOP_USER at the merchant in their token " +
                          "(a body `merchantId` is ignored for them), MERCHANT_ADMIN at its organization's " +
                          "merchants, SUPER_ADMIN anywhere. A shop-staff burn is stamped with the caller's " +
                          "`shopId`, so it appears in `GET /loyalty/transactions/my-shop`.\n\n" +
                          "**Whose points: exactly one of `userId` / `assigneePhone`.** A till holds the " +
                          "customer's phone, not their loyalty id, so it sends `assigneePhone` — any common " +
                          "spelling (`0771234567`, `+263771234567`). Both or neither is 400 " +
                          "RECIPIENT_REQUIRED (a blank phone counts as absent). The phone is resolved to the " +
                          "customer's EXISTING account in the X-Tenant-Id tenant: an unknown phone is 404 and " +
                          "a burn never creates an account; an unparseable one is 400 BAD_PHONE. Every rule " +
                          "above then applies to the resolved account exactly as to a `userId`. A CUSTOMER " +
                          "naming any phone but their own is 403 NOT_WALLET_OWNER, whether or not that number " +
                          "has an account.\n\n" +
                          "**`reference` is an idempotency key, bound to its customer and to the till that " +
                          "wrote it.** A repeat with the same (merchant, reference) for the SAME customer — by " +
                          "`userId` or by phone — replays the original `transactionId` with the current balance " +
                          "and debits nothing when it comes from the caller that posted it, from another API key " +
                          "or login of the same shop, or, for a token that names no shop (a merchant-wide key " +
                          "that named none, a merchant admin), when a till or staff member posted it. The same " +
                          "reference for a DIFFERENT customer, or one a customer or another shop's till posted, " +
                          "is 409 DUPLICATE_REFERENCE: nothing moves and no balance is returned.\n\n" +
                          "**A CUSTOMER's own `reference` is theirs, never the merchant's.** It is stored as " +
                          "`C:<their loyalty user id>:<reference>` (a value over 61 characters as `C:<id>:#` and " +
                          "its SHA-256), and so is `reason` when it is stored in place of a missing reference. " +
                          "The customer's own retry still replays; a till's receipt number is never claimed.\n\n" +
                          "**Presence code (2026-12-09), tills only.** Instead of `userId` / `assigneePhone`, a " +
                          "till sends the `presenceCode` the customer shows in their InnBucks app (the QR payload " +
                          "or the 6 digits they read out): it proves the customer is at the counter. Exactly one " +
                          "of the three. The code is used up when the burn succeeds; a refused burn leaves it with " +
                          "this till for a retry, and the same till resending the same `reference` afterwards " +
                          "replays as above. A wrong, expired, used or another till's code is 403 " +
                          "PRESENCE_CODE_INVALID; too many of them lock this till (or its shop) out of codes with " +
                          "429 PRESENCE_ATTEMPTS_LOCKED. A CUSTOMER cannot send one (403 PRESENCE_CODE_TILL_ONLY). " +
                          "Once a cell turns presence on, a till's burn by `userId` or `assigneePhone` is 400 " +
                          "PRESENCE_CODE_REQUIRED; a customer's own burn is unaffected.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Points redeemed — or, for a repeated (merchant, reference) naming the SAME "
                            + "customer, the original redemption replayed: its `transactionId`, the current "
                            + "balance, and no second debit. A replay compares neither the amount nor whether "
                            + "the original was since reversed: a resend asking for a different amount, or "
                            + "of a burn an admin has reversed, still answers this 200 with nothing debited — "
                            + "never reuse a reference for a second burn.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Points redeemed", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points redeemed successfully",
                                      "data": {
                                        "status": "OK",
                                        "transactionId": "44444444-5555-6666-7777-888888888888",
                                        "newBalance": 4500.0000
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Bean validation on the body (status-format \"400 BAD_REQUEST\" with the "
                            + "offending field in `data`), or a domain code with `data` null: "
                            + "RECIPIENT_REQUIRED (both or neither of `userId` / `assigneePhone`), BAD_PHONE "
                            + "(`assigneePhone` is not a phone number), BAD_AMOUNT (neither points nor amount "
                            + "sent — a zero or negative value is the bean-validation 400 — or an amount worth "
                            + "less than one point, which would debit nothing), MERCHANT_REQUIRED "
                            + "(no `merchantId` in the body and none on the token), UNSUPPORTED_CURRENCY, "
                            + "NO_FX_RATE (a non-USD currency with no in-force exchange rate), RATE_MISMATCH, "
                            + "WALLET_LOCKED, INSUFFICIENT_FUNDS when the wallet cannot cover the debit, or "
                            + "PRESENCE_CODE_REQUIRED (a till's burn without a presence code, once presence is "
                            + "required on the cell). A CUSTOMER spending their own points in the app also "
                            + "gets REDEEM_WHOLE_POINTS_ONLY for a fraction of a point (2026-12-16); a till's "
                            + "burn is unchanged. "
                            + "Branch on `code`.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "A customer's fraction of a point", value = """
                                    {
                                      "code": "REDEEM_WHOLE_POINTS_ONLY",
                                      "message": "Points can only be spent in whole numbers.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Insufficient funds", value = """
                                    {
                                      "code": "INSUFFICIENT_FUNDS",
                                      "message": "You don't have enough loyalty points for this.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Both or neither of userId / assigneePhone", value = """
                                    {
                                      "code": "RECIPIENT_REQUIRED",
                                      "message": "supply exactly one of userId or assigneePhone",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Presence code sent with userId or assigneePhone", value = """
                                    {
                                      "code": "RECIPIENT_REQUIRED",
                                      "message": "supply exactly one of userId, assigneePhone or presenceCode",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Presence code required (switch on)", value = """
                                    {
                                      "code": "PRESENCE_CODE_REQUIRED",
                                      "message": "Ask the customer to show the presence code from their InnBucks app, and send it as presenceCode.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "assigneePhone is not a phone number", value = """
                                    {
                                      "code": "BAD_PHONE",
                                      "message": "Invalid phone number: 0771-23",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Amount worth less than one point", value = """
                                    {
                                      "code": "BAD_AMOUNT",
                                      "message": "This amount is worth less than one point. Enter a larger amount.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Validation error", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Validation failed",
                                      "data": { "points": "must be greater than 0" }
                                    }
                                    """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "The account can't spend right now: USER_PENDING (the phone hasn't been "
                            + "proved yet — the account keeps EARNING, it just can't spend), USER_BLOCKED "
                            + "(fraud hold; cleared only by POST /loyalty/users/{userId}/unblock) or "
                            + "USER_INACTIVE. Also NOT_WALLET_OWNER when a CUSTOMER names an account — or "
                            + "a phone, enrolled or not — that isn't theirs, NOT_MERCHANT_OWNER when a staff "
                            + "caller (cashier, shop admin, "
                            + "merchant admin) burns at a merchant it does not work for, and CROSS_TENANT "
                            + "when the user or merchant belongs to another tenant. The merchant check runs "
                            + "BEFORE the spend gate, so a refused staff caller never learns the holder's "
                            + "state. `message` on the USER_* codes is customer-safe — render it verbatim. "
                            + "USER_PENDING is the one a customer app meets most: branch on it rather than "
                            + "on the 403 alone. A till's presence code that is wrong, expired, used or "
                            + "another till's is PRESENCE_CODE_INVALID; a CUSTOMER sending one is "
                            + "PRESENCE_CODE_TILL_ONLY.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Account not spendable yet", value = """
                                    {
                                      "code": "USER_PENDING",
                                      "message": "Your rewards account is still being set up, so these points can't be spent yet. You'll keep earning in the meantime.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Customer named another wallet", value = """
                                    {
                                      "code": "NOT_WALLET_OWNER",
                                      "message": "you can only act on your own loyalty account",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Staff burning at a merchant they don't work for", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Account suspended", value = """
                                    {
                                      "code": "USER_BLOCKED",
                                      "message": "Your account is currently suspended. Please contact support.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Wrong, expired or used presence code", value = """
                                    {
                                      "code": "PRESENCE_CODE_INVALID",
                                      "message": "This presence code is not valid. Ask the customer to show a new one.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "A customer sent a presence code", value = """
                                    {
                                      "code": "PRESENCE_CODE_TILL_ONLY",
                                      "message": "A presence code is presented at a till, not by the customer.",
                                      "data": null
                                    }
                                    """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "DUPLICATE_REFERENCE — the reference can't be used for THIS redemption: it "
                            + "is already tied to a NON-redemption transaction (e.g. an earn), to ANOTHER "
                            + "customer's redemption at this merchant, or to a redemption a customer or another "
                            + "shop's till posted. Nothing is debited and no balance is "
                            + "returned. A genuine duplicate redeem for the same customer does NOT reach here: "
                            + "a sequential retry AND a concurrent double-tap both return 200 with the original "
                            + "result and no second debit (the double-tap is retried server-side into that "
                            + "replay). On this 409, do NOT reuse the reference and do NOT treat it as a "
                            + "redemption — use a fresh reference for this customer's burn.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Reference used by a non-redemption transaction", value = """
                                    {
                                      "code": "DUPLICATE_REFERENCE",
                                      "message": "This reference is already used by a non-redemption transaction.",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Reference used by another customer's redemption", value = """
                                    {
                                      "code": "DUPLICATE_REFERENCE",
                                      "message": "transaction with this merchant reference already exists",
                                      "data": null
                                    }
                                    """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "The `userId`, the `assigneePhone` or the merchant does not exist. A phone "
                            + "is looked up in the X-Tenant-Id tenant only (a number enrolled elsewhere is "
                            + "the same 404), and is never enrolled by a burn — earn to it first.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Unknown user", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "user not found",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "No account for this phone", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "user not found",
                                      "data": null
                                    }
                                    """),
                                    @ExampleObject(name = "Unknown merchant", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "merchant not found",
                                      "data": null
                                    }
                                    """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "Too many wrong presence codes from this till, or at its shop (or merchant): "
                            + "presence codes are locked there for a while",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Presence codes locked", value = """
                                    {
                                      "code": "PRESENCE_ATTEMPTS_LOCKED",
                                      "message": "Too many incorrect presence codes were tried. Please wait and try again later.",
                                      "data": { "retryAfterSeconds": 1800 }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "A presence code was sent and could not be checked (Redis unavailable)",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Presence codes unavailable", value = """
                                    {
                                      "code": "PRESENCE_UNAVAILABLE",
                                      "message": "Presence codes are unavailable right now. Please try again shortly.",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('CUSTOMER','SHOP_USER','SHOP_ADMIN','MERCHANT_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Map<String, Object>>> redeem(@Valid @RequestBody Dtos.RedemptionRequest req) {
        // enforceCallerOwnership=true: a CUSTOMER may only redeem their own
        // wallet; staff (the cashier included) act on behalf, pinned to their
        // merchant by MerchantAuthz. merchantId: the token's claim wins for
        // shop staff, so a body merchantId cannot move a cashier's burn
        // elsewhere. The S2S callers use the 3-arg form.
        // Idempotent variant: a concurrent double-tap replays to a clean 200
        // instead of surfacing a 409 for a redemption that actually went through.
        // A spend: the V44 eligibility check runs outside its transaction
        // (EligibilityDeferral), so the gate never holds a connection across it.
        UUID tenantId = tenantContext.requireTenantId();
        UUID merchantId = CallerDetails.resolveMerchantId(req.merchantId());
        // The customer: userId / assigneePhone (POS guide v2.6, unchanged), or
        // the presence code a till's customer showed (2026-12-09), resolved to
        // their phone and held for this burn. The code is used up only when the
        // burn succeeds; every check below runs on the resolved phone exactly as
        // on assigneePhone.
        com.innbucks.loyaltyservice.service.TillPresence.Claim claim = null;
        Dtos.RedemptionRequest named = req;
        if (req.hasPresenceCode()) {
            if (req.userId() != null || (req.assigneePhone() != null && !req.assigneePhone().isBlank())) {
                throw com.innbucks.loyaltyservice.exception.LoyaltyException.badRequest("RECIPIENT_REQUIRED",
                        "supply exactly one of userId, assigneePhone or presenceCode");
            }
            claim = tillPresence.claimForSpend(tenantId, req.presenceCode(),
                    com.innbucks.loyaltyservice.service.TillPresence.outletOf(merchantId), req.reference());
            named = req.withResolvedPhone(claim.phone());
        } else if (com.innbucks.loyaltyservice.security.AccessPolicy.mayPresentPresenceCode()) {
            // A till naming the customer by id or phone: counted, and refused
            // once the cell requires presence. A customer's own burn is not.
            tillPresence.phoneForm(com.innbucks.loyaltyservice.config.LoyaltyMetrics.TILL_REDEEM);
        }
        Dtos.RedemptionRequest effective = named;
        RedemptionService.RedemptionResult result;
        try {
            result = eligibilityDeferral.run(() ->
                    redemptionService.redeemPointsIdempotent(tenantId, merchantId, effective, true));
        } catch (RuntimeException refused) {
            tillPresence.release(claim);
            throw refused;
        }
        tillPresence.spent(claim);
        Map<String, Object> data = Map.of(
                "status", "OK",
                "transactionId", result.transactionId(),
                "newBalance", result.balance());
        return ResponseEntity.ok(ApiResult.ok("Points redeemed successfully", data));
    }

    @PostMapping("/convert-to-airtime")
    @Operation(summary = "Convert points to airtime (disabled)",
            description = "Placeholder for the M-Pesa/airtime integration. Returns NOT_ENABLED in this build. " +
                          "Kept on the API surface so client apps can detect feature availability without " +
                          "version sniffing.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Feature flag response",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not enabled", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Airtime conversion not enabled",
                                      "data": {
                                        "status": "NOT_ENABLED",
                                        "message": "M-Pesa / airtime conversion is not enabled in this build."
                                      }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('CUSTOMER','MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    @NoResourceCheck("Stub: answers NOT_ENABLED to everyone and reads or changes nothing.")
    public ResponseEntity<ApiResult<Map<String, Object>>> convertToAirtime() {
        Map<String, Object> data = Map.of(
                "status", "NOT_ENABLED",
                "message", "M-Pesa / airtime conversion is not enabled in this build."
        );
        return ResponseEntity.ok(ApiResult.ok("Airtime conversion not enabled", data));
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.security.FeesPermissions;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.InvoicingService;
import com.innbucks.loyaltyservice.service.MerchantService;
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

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

@RestController
@Slf4j
@RequestMapping("/loyalty/invoices")
@Tag(name = "Invoicing",
     description = "Per-merchant periodic billing. The nightly InvoiceScheduler bills each active " +
                   "merchant's closed periods; this controller exposes listing (the merchant reads its own), " +
                   "and manual generation and mark-as-paid (InnBucks only: SUPER_ADMIN or loyalty-fees:manage). The invoice total is the sum of per-voucher fees computed from " +
                   "the merchant's `feeIssued` / `feeRedeemed` schedules (FIXED / PERCENTAGE / " +
                   "FIXED_PLUS_PERCENTAGE — see `POST /loyalty/merchants` for details). Loyalty points " +
                   "carry no per-point fee. Requires X-Tenant-Id.")
public class InvoiceController {

    private final InvoicingService invoicing;
    private final MerchantService merchants;
    private final TenantContext tenantContext;
    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz;

    public InvoiceController(InvoicingService invoicing, MerchantService merchants,
                             TenantContext tenantContext,
                             com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz) {
        this.invoicing = invoicing;
        this.merchants = merchants;
        this.tenantContext = tenantContext;
        this.merchantAuthz = merchantAuthz;
    }

    @GetMapping("/merchant/{merchantId}")
    @Operation(summary = "List invoices for a merchant",
            description = "Returns every invoice ever generated for the merchant, most recent first. " +
                          "Includes paid, pending, and overdue. Used by the merchant billing dashboard."
                    + ReportsPermissions.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Invoices returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Paginated invoices", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Invoices retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "1a2b3c4d-5e6f-7081-9293-a4b5c6d7e8f9",
                                            "invoiceNumber": "INV-202604-0001",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "periodStart": "2026-04-01",
                                            "periodEnd": "2026-04-30",
                                            "pointsIssued": 12500.0000,
                                            "pointsRedeemed": 4300.0000,
                                            "vouchersIssued": 220,
                                            "vouchersRedeemed": 138,
                                            "totalAmount": 245.50,
                                            "currency": "USD",
                                            "status": "PAID",
                                            "paidAt": "2026-05-02T09:15:00Z"
                                          },
                                          {
                                            "id": "2b3c4d5e-6f70-8192-a3b4-c5d6e7f80910",
                                            "invoiceNumber": "INV-202605-0001",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "periodStart": "2026-05-01",
                                            "periodEnd": "2026-05-31",
                                            "pointsIssued": 4100.0000,
                                            "pointsRedeemed": 1200.0000,
                                            "vouchersIssued": 70,
                                            "vouchersRedeemed": 38,
                                            "totalAmount": 82.40,
                                            "currency": "USD",
                                            "status": "PENDING",
                                            "paidAt": null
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
                    responseCode = "404",
                    description = "Merchant not found in this tenant",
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
    public ResponseEntity<ApiResult<PageResponse<Dtos.InvoiceResponse>>> listForMerchant(@PathVariable UUID merchantId,
                                                                                          @ParameterObject Pageable pageable) {
        UUID tenantId = tenantContext.requireTenantId();
        merchantAuthz.requireCallerMayReadMerchant(tenantId, merchantId);
        PageResponse<Dtos.InvoiceResponse> data = PageResponse.from(
                invoicing.listForMerchant(tenantId, merchantId, pageable));
        return ResponseEntity.ok(ApiResult.ok("Invoices retrieved successfully", data));
    }

    @PostMapping("/generate")
    @Operation(summary = "Manually generate an invoice (InnBucks only)",
            description = "Operator escape hatch — usually unnecessary because InvoiceScheduler runs nightly "
                    + "and bills every closed period it missed within its look-back. Body: "
                    + "`{ merchantId, periodStart, periodEnd }` (ISO dates, both inclusive, UTC days). "
                    + "Aggregates points issued + vouchers issued/redeemed within the period and applies "
                    + "the merchant's fee schedule.\n\n"
                    + "**Who:** SUPER_ADMIN or a holder of `loyalty-fees:manage` (FC-80). A merchant's own "
                    + "MERCHANT_ADMIN / SHOP_ADMIN is refused: an invoice is what the merchant owes "
                    + "InnBucks. Needs `X-Tenant-Id` (the merchant's tenant); fee authority stands in for "
                    + "tenant membership.\n\n"
                    + "**Only a period that is over.** `periodEnd` must be before today (UTC); a period "
                    + "still running is `400 INVOICE_PERIOD_NOT_ENDED`, because the nightly run treats an "
                    + "invoiced period as billed and would never bill the rest of it. The exact same "
                    + "period again is `409 INVOICE_EXISTS`; a period sharing any day with another of "
                    + "the merchant's invoices is `409 INVOICE_PERIOD_OVERLAPS`, so no day is billed twice.\n\n"
                    + "**No-op on zero billing**: if the merchant had no billable activity in the period "
                    + "(no vouchers issued, no vouchers redeemed), no invoice is created and the response "
                    + "is `200 OK` with `data: null` and an explanatory message.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Invoice generated",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Generated", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Invoice generated successfully",
                                      "data": {
                                        "id": "2b3c4d5e-6f70-8192-a3b4-c5d6e7f80910",
                                        "invoiceNumber": "INV-202605-0001",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "periodStart": "2026-05-01",
                                        "periodEnd": "2026-05-31",
                                        "pointsIssued": 4100.0000,
                                        "pointsRedeemed": 1200.0000,
                                        "vouchersIssued": 70,
                                        "vouchersRedeemed": 38,
                                        "totalAmount": 82.40,
                                        "currency": "USD",
                                        "status": "PENDING",
                                        "paidAt": null
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Nothing to bill — no invoice created",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "No billable activity", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "No billable activity in this period; no invoice created",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "The period has not ended yet, starts after it ends, a field is missing, "
                            + "or the body is unreadable",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Period not over", value = """
                                            {
                                              "code": "INVOICE_PERIOD_NOT_ENDED",
                                              "message": "This billing period ends on 2026-12-31 and has not ended yet. Invoice it from 2027-01-01.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Start after end", value = """
                                            {
                                              "code": "INVOICE_PERIOD_INVALID",
                                              "message": "periodStart must be on or before periodEnd.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Missing field", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "periodEnd": "must not be null" }
                                            }
                                            """),
                                    @ExampleObject(name = "Unreadable body", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Malformed or unreadable request body.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "The caller is not InnBucks (a merchant's own admin included), or the merchant "
                            + "belongs to another tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Not InnBucks", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "You don't have permission to do that.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Wrong tenant", value = """
                                            {
                                              "code": "CROSS_TENANT",
                                              "message": "merchant belongs to a different tenant",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Merchant not found",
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
                    responseCode = "409",
                    description = "The merchant already has an invoice for this period, or for some of its days. "
                            + "Two generates racing for one period: the second gets INVOICE_EXISTS.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Already invoiced", value = """
                                            {
                                              "code": "INVOICE_EXISTS",
                                              "message": "invoice already exists for this merchant + period",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Some days already invoiced", value = """
                                            {
                                              "code": "INVOICE_PERIOD_OVERLAPS",
                                              "message": "Invoice INV-1764979200000-4821 already covers 2026-05-01 to 2026-05-15. Choose days no invoice covers.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            )
    })
    @PreAuthorize(FeesPermissions.HAS_MANAGE)
    public ResponseEntity<ApiResult<Dtos.InvoiceResponse>> generate(@Valid @RequestBody Dtos.InvoiceGenerateRequestDTO body) {
        UUID tenantId = tenantContext.requireTenantIdForBilling();
        var m = merchants.requireMerchant(tenantId, body.merchantId());
        return invoicing.generateClosedPeriod(m, body.periodStart(), body.periodEnd(), LocalDate.now(ZoneOffset.UTC))
                .map(inv -> ResponseEntity.status(HttpStatus.CREATED)
                        .body(ApiResult.created("Invoice generated successfully", InvoicingService.toResponse(inv))))
                .orElseGet(() -> ResponseEntity.ok(ApiResult.<Dtos.InvoiceResponse>ok(
                        "No billable activity in this period; no invoice created", null)));
    }

    @PostMapping("/{id}/pay")
    @Operation(summary = "Mark an invoice as paid (InnBucks only)",
            description = "Records that InnBucks has been paid (timestamps `paidAt`). Loyalty-service does not "
                    + "collect payments itself: InnBucks finance calls this once funds clear.\n\n"
                    + "**Who:** SUPER_ADMIN or a holder of `loyalty-fees:manage` (FC-80). A merchant's own "
                    + "MERCHANT_ADMIN / SHOP_ADMIN is refused: they could mark their own bill paid without "
                    + "paying it. Merchants keep reading their invoices through `GET /merchant/{merchantId}`. "
                    + "Needs `X-Tenant-Id` (the invoice's tenant); fee authority stands in for membership. "
                    + "Paying an invoice that is ALREADY PAID is not an error: 200 with the unchanged invoice.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Invoice marked paid",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Paid", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Invoice marked as paid",
                                      "data": {
                                        "id": "2b3c4d5e-6f70-8192-a3b4-c5d6e7f80910",
                                        "invoiceNumber": "INV-202605-0001",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "periodStart": "2026-05-01",
                                        "periodEnd": "2026-05-31",
                                        "pointsIssued": 4100.0000,
                                        "pointsRedeemed": 1200.0000,
                                        "vouchersIssued": 70,
                                        "vouchersRedeemed": 38,
                                        "totalAmount": 82.40,
                                        "currency": "USD",
                                        "status": "PAID",
                                        "paidAt": "2026-06-04T16:45:00Z"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Invoice not found",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "invoice not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "The caller is not InnBucks (a merchant's own admin included), or the invoice "
                            + "belongs to another tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Not InnBucks", value = """
                                            {
                                              "code": "403 FORBIDDEN",
                                              "message": "You don't have permission to do that.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Wrong tenant", value = """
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
    @PreAuthorize(FeesPermissions.HAS_MANAGE)
    public ResponseEntity<ApiResult<Dtos.InvoiceResponse>> pay(@PathVariable UUID id) {
        Dtos.InvoiceResponse data = InvoicingService.toResponse(
                invoicing.markPaid(tenantContext.requireTenantIdForBilling(), id));
        return ResponseEntity.ok(ApiResult.ok("Invoice marked as paid", data));
    }
}

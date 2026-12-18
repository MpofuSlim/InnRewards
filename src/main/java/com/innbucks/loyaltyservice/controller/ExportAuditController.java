package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.ExportAuditDtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.service.ExportAuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Who exported what (V87, "Every export is on the record" in CLAUDE.md): the
 * record of every CSV export attempt, newest first. SUPER_ADMIN only, not
 * {@code loyalty-reports:read}: the record is oversight OF the people who hold
 * export access (read-only holders included), with their logins and addresses,
 * not a loyalty report. No {@code X-Tenant-Id}: the record is cell-wide.
 */
@NoResourceCheck(NoResourceCheck.PLATFORM_ONLY)
@RestController
@RequestMapping("/loyalty/reports/exports")
@PreAuthorize("hasRole('SUPER_ADMIN')")
@Tag(name = "Export audit", description = "SUPER_ADMIN only. Who exported which CSV, when, from where, and how it ended.")
public class ExportAuditController {

    static final String ROW_COMPLETED = """
            {
                "id": 412,
                "kind": "vouchers",
                "outcome": "completed",
                "callerKind": "MERCHANT_ADMIN",
                "callerUserId": "77777777-7777-7777-7777-777777777777",
                "callerSubject": "admin@westgate.co.zw",
                "scopeLevel": "MERCHANT",
                "tenantId": "11111111-1111-1111-1111-111111111111",
                "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                "shopId": null,
                "filters": { "status": "ISSUED", "from": "2026-12-01", "to": "2026-12-17",
                             "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789", "phone": "****4008" },
                "clientIp": "196.27.110.14",
                "startedAt": "2026-12-18T10:02:11.481203Z",
                "finishedAt": "2026-12-18T10:02:14.102938Z",
                "rowsWritten": 1834
            }""";
    static final String ROW_BUSY = """
            {
                "id": 411,
                "kind": "vouchers_operator",
                "outcome": "refused_busy",
                "callerKind": "SUPER_ADMIN",
                "callerUserId": "99999999-9999-9999-9999-999999999999",
                "callerSubject": "ops@innbucks.co.zw",
                "scopeLevel": "OPERATOR",
                "tenantId": null,
                "merchantId": null,
                "shopId": null,
                "filters": { "from": "2026-01-01", "to": "2026-12-17" },
                "clientIp": "41.190.32.7",
                "startedAt": "2026-12-18T10:01:58.000114Z",
                "finishedAt": "2026-12-18T10:01:58.000903Z",
                "rowsWritten": 0
            }""";
    static final String PAGE = "{ \"code\": \"200 OK\", \"message\": \"Export audit retrieved successfully\", "
            + "\"data\": { \"content\": [" + ROW_COMPLETED + ", " + ROW_BUSY + "], \"page\": 0, \"size\": 20, "
            + "\"totalElements\": 2, \"totalPages\": 1, \"first\": true, \"last\": true } }";
    static final String RANGE_INVERTED = """
            {
              "code": "RANGE_INVERTED",
              "message": "from must not be after to",
              "data": null
            }""";
    static final String UNKNOWN_KIND = """
            {
              "code": "UNKNOWN_EXPORT_KIND",
              "message": "kind must be one of transactions, vouchers, vouchers_operator",
              "data": null
            }""";
    static final String UNKNOWN_OUTCOME = """
            {
              "code": "UNKNOWN_EXPORT_OUTCOME",
              "message": "outcome must be one of completed, truncated, failed, refused, refused_busy, paused",
              "data": null
            }""";
    static final String FORBIDDEN = """
            {
              "code": "403 FORBIDDEN",
              "message": "You don't have permission to do that.",
              "data": null
            }""";

    private final ExportAuditService service;

    public ExportAuditController(ExportAuditService service) {
        this.service = service;
    }

    @GetMapping("/audit")
    @Operation(summary = "Every CSV export attempt, newest first",
            description = "One row per attempt at /loyalty/reports/transactions/export, /reports/vouchers/export "
                    + "or /reports/vouchers/export/operator, written when the attempt ended: completed, truncated "
                    + "(stopped at the 100,000-row cap), failed, refused (a merchant or shop not the caller's, a "
                    + "bad range), refused_busy (429 EXPORT_BUSY) or paused (503 FEATURE_PAUSED). A request "
                    + "refused before it reached the export (no token, a role that may not export) is not "
                    + "recorded. Customer phones are never stored whole: the phone and q filters show their "
                    + "last four. Every filter is Optional and they combine with AND. Rows are kept for good.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A page of the record",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = PAGE))),
            @ApiResponse(responseCode = "400", description = "An inverted range, or an unknown kind or outcome",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Inverted range", value = RANGE_INVERTED),
                                    @ExampleObject(name = "Unknown kind", value = UNKNOWN_KIND),
                                    @ExampleObject(name = "Unknown outcome", value = UNKNOWN_OUTCOME)})),
            @ApiResponse(responseCode = "403", description = "Not a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = FORBIDDEN)))
    })
    public ResponseEntity<ApiResult<PageResponse<ExportAuditDtos.ExportAuditView>>> audit(
            @Parameter(description = "Optional. Attempts started on or after this day (UTC).", example = "2026-12-01")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Optional. Attempts started on or before this day (UTC), the whole day.",
                    example = "2026-12-18")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "Optional. One caller's account (callerUserId).",
                    example = "77777777-7777-7777-7777-777777777777")
            @RequestParam(required = false) UUID callerId,
            @Parameter(description = "Optional. transactions, vouchers or vouchers_operator.", example = "vouchers")
            @RequestParam(required = false) String kind,
            @Parameter(description = "Optional. One tenant's exports (a platform-wide export has none).",
                    example = "11111111-1111-1111-1111-111111111111")
            @RequestParam(required = false) UUID tenantId,
            @Parameter(description = "Optional. completed, truncated, failed, refused, refused_busy or paused.",
                    example = "refused")
            @RequestParam(required = false) String outcome,
            @Parameter(description = "Optional, default 0. A negative page is the first.")
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Optional, default 20, at most 100 (larger is lowered to 100).")
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Export audit retrieved successfully",
                        service.search(from, to, callerId, kind, tenantId, outcome, page, size)));
    }
}

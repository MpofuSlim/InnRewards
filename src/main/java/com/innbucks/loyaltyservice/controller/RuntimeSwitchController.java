package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.RuntimeSwitchDtos;
import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.service.RuntimeSwitchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * SUPER_ADMIN's runtime off-switches (V86, "Kill switches that act" in
 * CLAUDE.md): pause transfers, adjustments, exports, voucher issue or customer
 * messages without a restart, with a reason, and read who did what. No
 * {@code X-Tenant-Id}: a switch is cell-wide.
 */
@NoResourceCheck(NoResourceCheck.PLATFORM_ONLY)
@RestController
@RequestMapping("/loyalty/admin/switches")
@PreAuthorize("hasRole('SUPER_ADMIN')")
@Tag(name = "Runtime switches", description = "SUPER_ADMIN only. Pause a feature cell-wide during an abuse wave.")
public class RuntimeSwitchController {

    static final String SWITCH_OFF = """
            {
                "name": "transfers",
                "enabled": false,
                "pauses": "Points transfers: POST /loyalty/transfer, transfer QR issue and consume, the public test send.",
                "reason": "Bot wave on transfers from new accounts; pausing while we block the phones.",
                "changedBy": "ops@innbucks.co.zw",
                "changedAt": "2026-12-18T09:15:02.123456Z"
            }""";
    static final String SWITCH_NEVER_CHANGED = """
            {
                "name": "exports",
                "enabled": true,
                "pauses": "CSV exports: /loyalty/reports/transactions/export, /reports/vouchers/export and /export/operator.",
                "reason": null,
                "changedBy": null,
                "changedAt": null
            }""";
    static final String LIST = "{ \"code\": \"200 OK\", \"message\": \"Runtime switches\", \"data\": ["
            + SWITCH_OFF + ", " + SWITCH_NEVER_CHANGED + "] }";
    static final String SET = "{ \"code\": \"200 OK\", \"message\": \"Switch changed\", \"data\": " + SWITCH_OFF + " }";
    static final String HISTORY = """
            {
              "code": "200 OK",
              "message": "Switch changes",
              "data": [
                { "id": 17, "name": "transfers", "enabled": false,
                  "reason": "Bot wave on transfers from new accounts; pausing while we block the phones.",
                  "changedBy": "ops@innbucks.co.zw", "changedAt": "2026-12-18T09:15:02.123456Z" }
              ]
            }""";
    static final String UNKNOWN = """
            {
              "code": "UNKNOWN_SWITCH",
              "message": "No such switch. Use one of: transfers, adjustments, exports, voucherIssue, customerMessages.",
              "data": null
            }""";
    static final String NO_REASON = """
            {
              "code": "REASON_REQUIRED",
              "message": "Say why the switch is changed.",
              "data": null
            }""";
    static final String INVALID = """
            {
              "code": "400 BAD_REQUEST",
              "message": "Validation failed",
              "data": { "enabled": "must not be null" }
            }""";
    static final String FORBIDDEN = """
            {
              "code": "403 FORBIDDEN",
              "message": "You don't have permission to do that.",
              "data": null
            }""";

    private final RuntimeSwitchService service;

    public RuntimeSwitchController(RuntimeSwitchService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "Every runtime off-switch and its state",
            description = "Five switches, always all five: transfers, adjustments, exports, voucherIssue, "
                    + "customerMessages. A switch never changed is ON with reason, changedBy and changedAt null. "
                    + "While OFF, the paused feature answers 503 FEATURE_PAUSED to every caller (customer "
                    + "messages are skipped instead). Other replicas see a change within 5 seconds.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The switches",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = LIST))),
            @ApiResponse(responseCode = "403", description = "Not a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = FORBIDDEN)))
    })
    public ResponseEntity<ApiResult<List<RuntimeSwitchDtos.SwitchView>>> list() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Runtime switches", service.list()));
    }

    @PutMapping("/{name}")
    @Operation(summary = "Turn a runtime off-switch ON or OFF, with a reason",
            description = "Recorded for good (who, when, why: GET /loyalty/admin/switches/history). Takes effect "
                    + "at once on the replica that answers, within 5 seconds on the others. Setting a switch to "
                    + "the state it is already in is recorded too.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Changed",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = SET))),
            @ApiResponse(responseCode = "400", description = "Unknown switch, no reason, or an invalid body",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Unknown switch", value = UNKNOWN),
                                    @ExampleObject(name = "No reason", value = NO_REASON),
                                    @ExampleObject(name = "Invalid body", value = INVALID)})),
            @ApiResponse(responseCode = "403", description = "Not a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = FORBIDDEN)))
    })
    public ResponseEntity<ApiResult<RuntimeSwitchDtos.SwitchView>> set(
            @PathVariable String name, @Valid @RequestBody RuntimeSwitchDtos.SetSwitchRequest req) {
        return ResponseEntity.ok(ApiResult.ok("Switch changed", service.set(name, req.enabled(), req.reason())));
    }

    @GetMapping("/history")
    @Operation(summary = "Recorded switch changes, newest first",
            description = "name (Optional): one switch's changes; default every switch. limit (Optional, default "
                    + "50, at most 200).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The changes",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = HISTORY))),
            @ApiResponse(responseCode = "400", description = "Unknown switch",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = UNKNOWN))),
            @ApiResponse(responseCode = "403", description = "Not a SUPER_ADMIN",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = FORBIDDEN)))
    })
    public ResponseEntity<ApiResult<List<RuntimeSwitchDtos.SwitchChangeView>>> history(
            @RequestParam(required = false) String name,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Switch changes", service.history(name, limit)));
    }
}

package com.innbucks.loyaltyservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Response shape of {@code GET /loyalty/reports/exports/audit} (V87). */
public final class ExportAuditDtos {

    private ExportAuditDtos() {
    }

    @Schema(description = "One CSV export attempt, as recorded when it ended.")
    public record ExportAuditView(
            @Schema(example = "412") Long id,
            @Schema(description = "Which export.", example = "vouchers",
                    allowableValues = {"transactions", "vouchers", "vouchers_operator"}) String kind,
            @Schema(description = "How it ended. completed / truncated (stopped at the row cap): the file went "
                    + "out. failed: cut short after its first byte, or a server error before it. refused: refused "
                    + "before the first byte for a reason of the request (a merchant or shop not the caller's, a "
                    + "bad range or scope). refused_busy: 429 EXPORT_BUSY. paused: 503 FEATURE_PAUSED.",
                    example = "completed", allowableValues = {"completed", "truncated", "failed", "refused",
                    "refused_busy", "paused"}) String outcome,
            @Schema(description = "What the caller's token was.", example = "MERCHANT_ADMIN",
                    allowableValues = {"SUPER_ADMIN", "REPORTS_READER", "MERCHANT_ADMIN", "SHOP_ADMIN", "OTHER"})
            String callerKind,
            @Schema(description = "The caller's account (the token's userUuid); null for a token without one.",
                    example = "77777777-7777-7777-7777-777777777777", nullable = true) UUID callerUserId,
            @Schema(description = "The caller's login (the token's subject). A phone-shaped login is shown "
                    + "masked.", example = "admin@westgate.co.zw", nullable = true) String callerSubject,
            @Schema(description = "OPERATOR (platform-wide), TENANT, MERCHANT or SHOP; null when the attempt "
                    + "ended before its scope was known (paused).", example = "MERCHANT", nullable = true)
            String scopeLevel,
            @Schema(example = "11111111-1111-1111-1111-111111111111", nullable = true) UUID tenantId,
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true) UUID merchantId,
            @Schema(nullable = true) UUID shopId,
            @Schema(description = "The filters the caller set. `phone` and `q` are shown as their last four "
                    + "behind asterisks; nothing here is ever a whole customer phone.")
            Map<String, Object> filters,
            @Schema(description = "The client address nginx reported (X-Real-IP); null when missing.",
                    example = "196.27.110.14", nullable = true) String clientIp,
            @Schema(example = "2026-12-18T10:02:11.481203Z") Instant startedAt,
            @Schema(example = "2026-12-18T10:02:14.102938Z") Instant finishedAt,
            @Schema(description = "Data rows that reached the client (the header line not counted); 0 for a "
                    + "refusal.", example = "1834") Long rowsWritten) {
    }
}

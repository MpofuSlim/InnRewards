package com.innbucks.loyaltyservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response shapes of voucher lists (V73, FC-64). No shape here ever carries a voucher code. */
public final class VoucherListDtos {

    private VoucherListDtos() {
    }

    /** The issue terms a list upload carries next to its file; every line shares them. */
    public record ListTermsRequest(UUID merchantId, String reference, String currency,
                                   String senderName, String senderPhone) {
    }

    @Schema(description = "A voucher list: the upload, and every line with its voucher and its message's state. "
            + "Never carries a voucher code.")
    public record VoucherListResponse(
            @Schema(example = "6f1c2a90-3b4d-4e5f-8a9b-0c1d2e3f4a5b") UUID id,
            @Schema(example = "staff-bonus-2026-12", description = "The upload's reference, unique per merchant.")
            String reference,
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789") UUID merchantId,
            @Schema(example = "USD") String currency,
            @Schema(example = "Pizza Inn Head Office", nullable = true) String senderName,
            @Schema(example = "+263782608767", nullable = true) String senderPhone,
            @Schema(example = "2") int rowCount,
            @Schema(example = "45.00", description = "Sum of every line's amount, in `currency`.") BigDecimal totalValue,
            @Schema(example = "2026-12-08T09:15:00Z") Instant createdAt,
            @Schema(example = "false", description = "True when this answers an upload whose reference was "
                    + "already used: nothing new was issued, and this is the first upload's list.")
            boolean replayed,
            Counts counts,
            List<Row> rows) {
    }

    @Schema(description = "How many lines are in each delivery state.")
    public record Counts(@Schema(example = "0") int queued,
                         @Schema(example = "1") int sent,
                         @Schema(example = "1") int failed) {
    }

    @Schema(description = "One line of the list.")
    public record Row(
            @Schema(example = "2", description = "The line of the uploaded file (the header is line 1).") int line,
            @Schema(example = "+263771234567") String phone,
            @Schema(example = "Tendai Moyo", nullable = true) String name,
            @Schema(example = "25.00") BigDecimal amount,
            @Schema(example = "c1b7e9f0-9012-3456-0123-456789012345",
                    description = "The voucher issued for this line.") UUID voucherId,
            @Schema(example = "SENT", allowableValues = {"QUEUED", "SENT", "FAILED"}) String status,
            @Schema(example = "WHATSAPP", nullable = true, allowableValues = {"WHATSAPP", "SMS"},
                    description = "The channel that accepted the message; null until it is SENT.") String channel,
            @Schema(example = "1", description = "Send attempts so far.") int attempts,
            @Schema(example = "null", nullable = true,
                    description = "When a QUEUED line is next tried.") Instant nextAttemptAt,
            @Schema(example = "2026-12-08T09:15:20Z", nullable = true) Instant sentAt,
            @Schema(example = "null", nullable = true,
                    allowableValues = {"DELIVERY_FAILED", "VOUCHER_NOT_LIVE", "VOUCHER_MOVED"},
                    description = "Why a line FAILED. Only DELIVERY_FAILED lines are sent again by resend.")
            String failureCode,
            @Schema(example = "null", nullable = true,
                    description = "What went wrong, in words. On a QUEUED line, the last attempt's error.")
            String failureReason,
            @Schema(example = "false", description = "Whether resend would queue this line again.")
            boolean resendable) {
    }

    @Schema(description = "The result of a resend: how many failed lines went back in the queue, and the list.")
    public record ResendResponse(@Schema(example = "1") int requeued, VoucherListResponse list) {
    }
}

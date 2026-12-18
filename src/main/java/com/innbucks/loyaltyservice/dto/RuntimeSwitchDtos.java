package com.innbucks.loyaltyservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/** Request and response shapes of {@code /loyalty/admin/switches} (V86). */
public final class RuntimeSwitchDtos {

    private RuntimeSwitchDtos() {
    }

    @Schema(description = "Turn a runtime off-switch ON or OFF.")
    public record SetSwitchRequest(
            @Schema(description = "Required. true = the feature runs; false = it is paused (503 FEATURE_PAUSED).",
                    example = "false", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotNull Boolean enabled,
            @Schema(description = "Required. Why, in words; kept with the change for good. 3 to 500 characters.",
                    example = "Bot wave on transfers from new accounts; pausing while we block the phones.",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank @Size(min = 3, max = 500) String reason) {
    }

    @Schema(description = "A runtime off-switch as it is now. A switch never changed is ON with no change recorded.")
    public record SwitchView(
            @Schema(example = "transfers", allowableValues = {"transfers", "adjustments", "exports", "voucherIssue",
                    "customerMessages"}) String name,
            @Schema(example = "false") boolean enabled,
            @Schema(description = "What is refused (or not sent) while OFF.") String pauses,
            @Schema(description = "The last change's reason; null when never changed.") String reason,
            @Schema(description = "Who made the last change; null when never changed.",
                    example = "ops@innbucks.co.zw") String changedBy,
            @Schema(description = "When; null when never changed.") Instant changedAt) {
    }

    @Schema(description = "One recorded change of a runtime off-switch.")
    public record SwitchChangeView(
            @Schema(example = "17") long id,
            @Schema(example = "transfers") String name,
            @Schema(example = "false") boolean enabled,
            String reason,
            @Schema(example = "ops@innbucks.co.zw") String changedBy,
            Instant changedAt) {
    }
}

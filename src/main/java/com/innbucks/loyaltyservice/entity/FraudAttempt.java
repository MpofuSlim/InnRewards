package com.innbucks.loyaltyservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "fraud_attempts", indexes = {
        @Index(name = "idx_fraud_voucher_code", columnList = "voucher_code"),
        @Index(name = "idx_fraud_device", columnList = "device_fingerprint"),
        @Index(name = "idx_fraud_created_at", columnList = "created_at")
})
@Getter
@Setter
@NoArgsConstructor
public class FraudAttempt {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(name = "voucher_code", length = 64)
    private String voucherCode;

    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "merchant_id")
    private UUID merchantId;

    @Column(name = "device_fingerprint", length = 128)
    private String deviceFingerprint;

    @Column(name = "ip_address", length = 64)
    private String ipAddress;

    /**
     * The PROVEN phone of the plain customer whose request was refused
     * ({@code CallerDetails.currentProvenPhone()}), or null for staff, POS keys,
     * S2S and rows before V79. Unlike {@link #userId} this is never taken from a
     * request: it is what the fraud auto-block counts by.
     */
    @Column(name = "caller_phone", length = 32)
    private String callerPhone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Reason reason;

    @Column(length = 500)
    private String detail;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public enum Reason {
        INVALID_CODE,
        BAD_SIGNATURE,
        EXPIRED,
        ALREADY_REDEEMED,
        USAGE_EXCEEDED,
        WRONG_MERCHANT,
        /** Redeem-integrity: a genuine CUSTOMER attempted to redeem a voucher that
         *  is NOT assigned to their phone — e.g. redeeming a code they transferred
         *  away (whose old code they still remember) straight from their own app.
         *  Refused AND logged; staff/S2S bearer redemptions are exempt. */
        NOT_ASSIGNEE,
        BLOCKED_DEVICE,
        BLOCKED_USER,
        QR_REUSED,
        QR_EXPIRED,
        QR_BAD_SIGNATURE,
        /** Earn-integrity: staff attempted to credit their own phone via a
         *  typed-phone earn. The attempt is refused AND logged. */
        SELF_EARN,
        /** Earn-integrity: staff attempted a typed-phone earn to a phone
         *  belonging to a staff member of the SAME merchant (colleague
         *  crediting). Refused AND logged. */
        STAFF_RECIPIENT,
        /** Adjustment-integrity: an operator attempted a manual point
         *  adjustment above their per-adjustment or rolling-24h ceiling.
         *  Refused AND logged — adjustment is the only path that mints points
         *  from nothing, so a refused one is exactly what an operator review
         *  wants to see. */
        ADJUSTMENT_LIMIT,
        /** A QR consume of a token that does not exist (V80, 2026-12-14). It
         *  was recorded as {@code INVALID_CODE}, the voucher redeem's unknown
         *  code, and so counted toward the fraud auto-block like a guessed
         *  voucher code. A QR token is 192 random bits: nothing to guess, and
         *  QR refusals never block. Recorded, never counted. */
        QR_NOT_FOUND
    }
}

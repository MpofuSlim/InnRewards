package com.innbucks.loyaltyservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * A fraud hold on a PHONE (V82): while the row exists, nothing spends from the
 * phone's wallet or vouchers in any tenant. See {@code service/PhoneHoldService}.
 */
@Entity
@Table(name = "phone_holds")
@Getter
@Setter
@NoArgsConstructor
public class PhoneHold {

    /** How the hold was placed. Adding a value needs V82's CHECK widened. */
    public enum Kind {
        /** The velocity rule, on the caller's own proven phone ({@code FraudService}). */
        AUTOMATIC,
        /** InnBucks support or a SUPER_ADMIN, with a reason. */
        MANUAL
    }

    @Id
    @Column(name = "phone_number", length = 32)
    private String phoneNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Kind kind;

    @Column(name = "held_at", nullable = false)
    private Instant heldAt;

    /** The agent's login or the SUPER_ADMIN's email; null for an automatic hold. */
    @Column(name = "held_by", length = 254)
    private String heldBy;

    /** The tenant of the attempt that tripped an automatic hold; null for a manual one. */
    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(length = 500)
    private String note;
}

package com.innbucks.loyaltyservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

/**
 * One change of a runtime off-switch (V86, "Kill switches that act" in
 * CLAUDE.md): which switch, ON or OFF, why, who and when. The latest row of a
 * switch is its state; a switch with no row is ON. Append-only by shape
 * ({@link Immutable}, a repository with no update or delete) and by trigger.
 */
@Entity
@Immutable
@Table(name = "runtime_switch_changes")
@Getter
@Setter
@NoArgsConstructor
public class RuntimeSwitchChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "switch_name", nullable = false, length = 40)
    private String switchName;

    @Column(nullable = false)
    private boolean enabled;

    @Column(nullable = false, length = 500)
    private String reason;

    /** The SUPER_ADMIN's login (the token's subject). */
    @Column(name = "changed_by", nullable = false, length = 200)
    private String changedBy;

    /** The SUPER_ADMIN's account uuid, when the token carries one. */
    @Column(name = "changed_by_id")
    private UUID changedById;

    @Column(name = "changed_at", nullable = false)
    private Instant changedAt;
}

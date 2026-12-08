package com.innbucks.loyaltyservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One line of a voucher list (V73, FC-64): the person, the voucher issued to
 * them, and that voucher's message as the delivery queue last left it.
 *
 * <p>The voucher CODE is never stored here. The sender reads it from the
 * voucher at send time, so a voucher that was transferred or revoked before
 * its message went out is caught then, and the code never sits in a second
 * table.
 *
 * <p>NOTE {@link Status} and {@link Channel} are {@code @Enumerated(STRING)}
 * and pinned by CHECKs: removing a value is a DATA migration, never a code
 * change.
 */
@Entity
@Table(name = "voucher_list_rows")
@Getter
@Setter
@NoArgsConstructor
public class VoucherListRow {

    /** Where a line's message stands. */
    public enum Status {
        /** Waiting for the sender (first try, or a retry after a failed attempt). */
        QUEUED,
        /** WhatsApp or SMS accepted it. */
        SENT,
        /** Every attempt failed, or the voucher could no longer be sent. */
        FAILED
    }

    /** The channel that accepted the message. */
    public enum Channel { WHATSAPP, SMS }

    /** Why a line is FAILED. Only {@link #DELIVERY_FAILED} is resendable. */
    public static final String DELIVERY_FAILED = "DELIVERY_FAILED";
    public static final String VOUCHER_NOT_LIVE = "VOUCHER_NOT_LIVE";
    public static final String VOUCHER_MOVED = "VOUCHER_MOVED";

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "list_id", nullable = false)
    private UUID listId;

    @Column(name = "line_number", nullable = false)
    private int lineNumber;

    @Column(nullable = false, length = 32)
    private String phone;

    @Column(length = 200)
    private String name;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "voucher_id", nullable = false)
    private UUID voucherId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.QUEUED;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private Channel channel;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "failure_code", length = 32)
    private String failureCode;

    @Column(name = "failure_reason", length = 300)
    private String failureReason;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}

package com.innbucks.loyaltyservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * One upload of a voucher list (V73, FC-64): a CSV of named people, each of
 * whom got one voucher. {@code (tenantId, merchantId, reference)} is unique:
 * the reference is the upload's idempotency key, so the same reference from the
 * same merchant returns this list and issues nothing new.
 */
@Entity
@Table(name = "voucher_lists")
@Getter
@Setter
@NoArgsConstructor
public class VoucherList {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    @Column(nullable = false, length = 100)
    private String reference;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(name = "sender_name", length = 200)
    private String senderName;

    @Column(name = "sender_phone", length = 32)
    private String senderPhone;

    @Column(name = "row_count", nullable = false)
    private int rowCount;

    @Column(name = "total_value", nullable = false, precision = 19, scale = 4)
    private BigDecimal totalValue;

    @Column(name = "created_by_user_id")
    private UUID createdByUserId;

    @Column(name = "created_by_phone", length = 32)
    private String createdByPhone;

    @Column(name = "created_by_email", length = 254)
    private String createdByEmail;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}

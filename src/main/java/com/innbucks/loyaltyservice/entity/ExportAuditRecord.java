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
 * One CSV export attempt (V87, "Every export is on the record" in CLAUDE.md):
 * which export, who asked, for which scope and filters, from where, when, how it
 * ended and how many rows it wrote. Written once, when the attempt ends.
 * Append-only by shape ({@link Immutable}, a repository with no update or
 * delete) and by trigger.
 */
@Entity
@Immutable
@Table(name = "export_audit")
@Getter
@Setter
@NoArgsConstructor
public class ExportAuditRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code transactions}, {@code vouchers} or {@code vouchers_operator}. */
    @Column(name = "export_kind", nullable = false, length = 30)
    private String exportKind;

    /** {@code completed}, {@code truncated}, {@code failed}, {@code refused}, {@code refused_busy}, {@code paused}. */
    @Column(nullable = false, length = 20)
    private String outcome;

    /** SUPER_ADMIN, REPORTS_READER, MERCHANT_ADMIN, SHOP_ADMIN or OTHER: what the token was. */
    @Column(name = "caller_kind", nullable = false, length = 30)
    private String callerKind;

    /** The token's {@code userUuid} claim (the account), when it carries one. */
    @Column(name = "caller_user_id")
    private UUID callerUserId;

    /** The token's subject (the staff login / email); a phone-shaped subject is stored masked. */
    @Column(name = "caller_subject", length = 200)
    private String callerSubject;

    /** OPERATOR, TENANT, MERCHANT or SHOP; null when the attempt ended before its scope was known. */
    @Column(name = "scope_level", length = 10)
    private String scopeLevel;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(name = "merchant_id")
    private UUID merchantId;

    @Column(name = "shop_id")
    private UUID shopId;

    /** The filters as compact JSON; a phone or free-text filter is stored masked to its last four. */
    @Column(length = 2000)
    private String filters;

    /** nginx's {@code X-Real-IP}, parsed as a literal (never resolved); null when missing or not one. */
    @Column(name = "client_ip", length = 45)
    private String clientIp;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at", nullable = false)
    private Instant finishedAt;

    /** Data rows handed to the client (the header not counted); 0 for a refusal. */
    @Column(name = "rows_written")
    private Long rowsWritten;
}

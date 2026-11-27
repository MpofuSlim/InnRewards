package com.innbucks.loyaltyservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

@Entity
@Table(name = "tenants")
@Getter
@Setter
@NoArgsConstructor
public class Tenant extends Auditable {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(nullable = false, length = 50)
    private String code;

    @Column(nullable = false, length = 200)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.ACTIVE;

    /**
     * Email of the user (from user-service) who created/owns this tenant.
     * Used by {@code TenantContext} to enforce that only the owner — or a
     * SUPER_ADMIN — can act on this tenant. Nullable for legacy rows created
     * before the ownership column existed.
     */
    @Column(name = "owner_email", length = 200)
    private String ownerEmail;

    /**
     * The organization (user-service V39) that created this program. Its
     * OWNERs and ADMINs are members without a tenant_members row, so a
     * colleague added through the organization can work in it. Null on a
     * pre-V51 tenant until an operator stamps it.
     */
    @Column(name = "organization_id")
    private UUID organizationId;

    /**
     * Whether a voucher issued by one of this brand's merchants may be spent at
     * the others (V72). BRAND for tenants created after V72; every tenant that
     * existed then was set to MERCHANT by the migration, so no voucher in
     * circulation changed reach, and a brand is switched over deliberately.
     *
     * <p>The FIELD default has to match the column default, and it is the one
     * that actually decides. JPA names every column in its INSERT, so a tenant
     * created through the API never takes the database default at all — it
     * takes this. With the two out of step, V72's "new tenants are BRAND" held
     * only for a row inserted by hand in SQL, which is nothing the application
     * ever does.
     *
     * <p>Read ONCE per issue and stamped onto the voucher
     * ({@code vouchers.redeem_scope}) — never consulted at redeem, so turning
     * this back to MERCHANT narrows new vouchers only.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "voucher_redeem_scope", nullable = false, length = 16)
    private VoucherRedeemScope voucherRedeemScope = VoucherRedeemScope.BRAND;

    public enum Status { ACTIVE, SUSPENDED, INACTIVE }
}

package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.config.CapacityProperties;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public interface LoyaltyRuleRepository extends JpaRepository<LoyaltyRule, UUID> {

    /**
     * The rules an earn may apply, most specific first: the merchant's own,
     * newest first, then the tenant-wide ones, newest first.
     *
     * <p><b>Bounded</b> (2026-12-17, "Outage risks are bounded" in CLAUDE.md):
     * at most {@link CapacityProperties#APPLICABLE_FETCH_LIMIT} of each scope,
     * whatever is stored, so a backlog of active rules can never make one earn
     * load thousands of rows. Two queries rather than one with a LIMIT, so a
     * merchant with too many rules of its own can never push the tenant-wide
     * rules (and the earning floor and fees they pass on) out of the list. A
     * scope within its create cap (at most that bound) is read whole: exactly
     * what the single query returned. {@code id} breaks ties.
     */
    default List<LoyaltyRule> findApplicable(UUID tenantId, UUID merchantId, TransactionType type) {
        Pageable bound = PageRequest.of(0, CapacityProperties.APPLICABLE_FETCH_LIMIT);
        List<LoyaltyRule> out = new ArrayList<>();
        if (merchantId != null) {
            out.addAll(findApplicableOfMerchant(tenantId, merchantId, type, bound));
        }
        out.addAll(findApplicableTenantWide(tenantId, type, bound));
        return out;
    }

    @Query("""
        SELECT r FROM LoyaltyRule r
        WHERE r.tenantId = :tenantId
          AND r.transactionType = :type
          AND r.merchantId = :merchantId
          AND r.active = true
        ORDER BY r.createdAt DESC, r.id DESC
        """)
    List<LoyaltyRule> findApplicableOfMerchant(@Param("tenantId") UUID tenantId,
                                               @Param("merchantId") UUID merchantId,
                                               @Param("type") TransactionType type,
                                               Pageable bound);

    @Query("""
        SELECT r FROM LoyaltyRule r
        WHERE r.tenantId = :tenantId
          AND r.transactionType = :type
          AND r.merchantId IS NULL
          AND r.active = true
        ORDER BY r.createdAt DESC, r.id DESC
        """)
    List<LoyaltyRule> findApplicableTenantWide(@Param("tenantId") UUID tenantId,
                                               @Param("type") TransactionType type,
                                               Pageable bound);

    /** Active rules of one merchant and type: the create cap (RuleAdminService). */
    long countByTenantIdAndMerchantIdAndTransactionTypeAndActiveTrue(UUID tenantId, UUID merchantId,
                                                                     TransactionType type);

    /** Active tenant-wide rules of one type: the create cap. */
    long countByTenantIdAndMerchantIdIsNullAndTransactionTypeAndActiveTrue(UUID tenantId, TransactionType type);

    List<LoyaltyRule> findByTenantId(UUID tenantId);

    /** Every rule of several tenants, for the invoice run: grouped by tenant and
     *  narrowed per merchant in memory by {@code EffectiveFees.applicable}, the
     *  in-memory twin of {@link #findApplicable}. Never an empty set. */
    List<LoyaltyRule> findByTenantIdIn(java.util.Collection<UUID> tenantIds);

    Page<LoyaltyRule> findByTenantId(UUID tenantId, Pageable pageable);
}

package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.FraudAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface FraudAttemptRepository extends JpaRepository<FraudAttempt, UUID> {
    List<FraudAttempt> findTop100ByOrderByCreatedAtDesc();

    /**
     * The fraud auto-block's velocity count (V79): one caller's refused attempts
     * of the counted kinds since {@code after}, by the caller's PROVEN phone,
     * across every tenant (the phone is the person). Index
     * {@code idx_fraud_caller_phone_created}.
     */
    long countByCallerPhoneAndReasonInAndCreatedAtAfter(String callerPhone,
                                                       java.util.Collection<FraudAttempt.Reason> reasons,
                                                       Instant after);

    /**
     * Transaction-scoped advisory lock on one caller's fraud count, taken before
     * the row is written and counted, so a burst of refusals from one phone
     * cannot each count below the threshold ("a new count of one actor's writes
     * takes that actor's advisory lock before it sums", FC-84).
     */
    @org.springframework.data.jpa.repository.Query(
            value = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('fraud-caller:' || :phone, 0))",
            nativeQuery = true)
    Integer lockCallerPhone(@org.springframework.data.repository.query.Param("phone") String phone);
    long countByCreatedAtAfter(Instant after);
    List<FraudAttempt> findTop100ByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    List<FraudAttempt> findTop100ByTenantIdAndMerchantIdInOrderByCreatedAtDesc(
            UUID tenantId, java.util.Collection<UUID> merchantIds);
    /** Merchant-360 report: recent fraud pressure on one merchant. */
    long countByMerchantIdAndCreatedAtAfter(UUID merchantId, Instant after);

    /** {@link #countByMerchantIdAndCreatedAtAfter} for a page of merchants:
     *  {@code [merchantId, count]} (never called with an empty set). */
    @org.springframework.data.jpa.repository.Query("""
        SELECT f.merchantId, COUNT(f) FROM FraudAttempt f
        WHERE f.merchantId IN :merchantIds AND f.createdAt > :after
        GROUP BY f.merchantId
        """)
    List<Object[]> countByMerchantSince(
            @org.springframework.data.repository.query.Param("merchantIds") java.util.Collection<UUID> merchantIds,
            @org.springframework.data.repository.query.Param("after") Instant after);
}

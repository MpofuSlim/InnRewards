package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.VoucherList;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface VoucherListRepository extends JpaRepository<VoucherList, UUID> {

    /** The list a merchant already uploaded under this reference, if any. */
    Optional<VoucherList> findByTenantIdAndMerchantIdAndReference(UUID tenantId, UUID merchantId, String reference);

    /**
     * Serialises two uploads of one reference by one merchant for the rest of
     * the calling transaction, so the second waits, then finds the first and
     * returns it instead of hitting {@code uq_voucher_lists_reference}. A
     * unique violation aborts a Postgres transaction, so catching it could
     * never have turned into a replay.
     */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended("
            + "'voucher-list:' || :tenantId || ':' || :merchantId || ':' || :reference, 0))",
            nativeQuery = true)
    Integer lockReference(@Param("tenantId") String tenantId, @Param("merchantId") String merchantId,
                          @Param("reference") String reference);
}

package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.Invoice;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InvoiceRepository extends JpaRepository<Invoice, UUID> {
    List<Invoice> findByMerchantIdOrderByPeriodEndDesc(UUID merchantId);
    Page<Invoice> findByMerchantIdOrderByPeriodEndDesc(UUID merchantId, Pageable pageable);
    List<Invoice> findByTenantIdAndStatus(UUID tenantId, Invoice.Status status);
    Optional<Invoice> findByMerchantIdAndPeriodStartAndPeriodEnd(UUID merchantId, LocalDate periodStart, LocalDate periodEnd);
    long countByStatus(Invoice.Status status);

    /** {@link #findByMerchantIdOrderByPeriodEndDesc} for a page of merchants (never an
     *  empty set); the caller groups by merchant, keeping this order within each. */
    List<Invoice> findByMerchantIdInOrderByPeriodEndDesc(java.util.Collection<UUID> merchantIds);

    /**
     * The earliest-starting invoice of the merchant that covers any day of
     * {@code [periodStart, periodEnd]} (both inclusive), if one does. "Already
     * invoiced" for the nightly run's write and for a manual generate (FC-80):
     * no day is billed twice, whichever cycle or custom period billed it first.
     */
    Optional<Invoice> findFirstByMerchantIdAndPeriodStartLessThanEqualAndPeriodEndGreaterThanEqualOrderByPeriodStartAsc(
            UUID merchantId, LocalDate periodEnd, LocalDate periodStart);

    default Optional<Invoice> findOverlapping(UUID merchantId, LocalDate periodStart, LocalDate periodEnd) {
        return findFirstByMerchantIdAndPeriodStartLessThanEqualAndPeriodEndGreaterThanEqualOrderByPeriodStartAsc(
                merchantId, periodEnd, periodStart);
    }

    /**
     * {@code [merchantId, periodStart, periodEnd]} of every invoice of
     * {@code merchantIds} (never an empty set) that ends on or after
     * {@code from}: the nightly run's "already invoiced" pre-load, one query for
     * every merchant and every period it looks at (FC-80).
     */
    @org.springframework.data.jpa.repository.Query("""
        SELECT i.merchantId, i.periodStart, i.periodEnd FROM Invoice i
        WHERE i.merchantId IN :merchantIds AND i.periodEnd >= :from
        """)
    List<Object[]> findPeriodsEndingOnOrAfter(
            @org.springframework.data.repository.query.Param("merchantIds") java.util.Collection<UUID> merchantIds,
            @org.springframework.data.repository.query.Param("from") LocalDate from);
}

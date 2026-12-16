package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.PointsLedger;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface PointsLedgerRepository extends JpaRepository<PointsLedger, UUID> {
    List<PointsLedger> findTop50ByWalletIdOrderByCreatedAtDesc(UUID walletId);

    /** Every ledger entry across a customer's wallets, newest first (support drill-down; V55 index). */
    org.springframework.data.domain.Page<PointsLedger> findByWalletIdInOrderByCreatedAtDesc(
            java.util.Collection<UUID> walletIds, org.springframework.data.domain.Pageable pageable);

    /**
     * Sum of every ledger delta for a wallet — the wallet's balance from the
     * append-only audit log, which is the financial source of truth. Used by
     * reconciliation to detect (and, when enabled, repair) drift between the
     * cached {@code wallets.balance} and the ledger. {@code COALESCE} returns 0
     * for a wallet with no entries rather than {@code null}.
     */
    @Query("SELECT COALESCE(SUM(p.delta), 0) FROM PointsLedger p WHERE p.walletId = :walletId")
    BigDecimal sumDeltaByWalletId(@Param("walletId") UUID walletId);

    /**
     * A04: the exact net amount a given transaction applied to the wallet
     * (0 when it never touched one — e.g. a non-positive earn that {@code post()}
     * did not credit). Reversals use this to compensate ONLY what actually
     * moved, instead of blindly negating the stored {@code pointsDelta} (which
     * would mint points from nothing). Backed by {@code idx_ledger_txn}.
     */
    @Query("SELECT COALESCE(SUM(p.delta), 0) FROM PointsLedger p WHERE p.transactionId = :transactionId")
    BigDecimal sumDeltaByTransactionId(@Param("transactionId") UUID transactionId);

    /**
     * Serialises every points transfer out of one wallet for the rest of the
     * calling transaction (FC-84), so the per-sender count in
     * {@code TransferService} is exact under a burst. Key space
     * {@code transfer-sender:}; only the transfer takes it, and before any
     * wallet row lock.
     */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('transfer-sender:' || :walletId, 0))",
            nativeQuery = true)
    Integer lockTransferSender(@Param("walletId") String walletId);

    /** Ledger rows of one wallet with one reason since {@code since} (V55's (wallet_id, created_at) index). */
    long countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(UUID walletId, String reason, java.time.Instant since);

    /**
     * The summed delta of one wallet's ledger rows with one reason since
     * {@code since}, 0 when there are none (V55's (wallet_id, created_at)
     * index). For {@code transfer-out} rows the deltas are negative: the
     * transfer value window negates this ({@code TransferService.pointsSentInWindow}).
     */
    @Query("""
        SELECT COALESCE(SUM(p.delta), 0) FROM PointsLedger p
        WHERE p.walletId = :walletId AND p.reason = :reason AND p.createdAt >= :since
        """)
    BigDecimal sumDeltaByWalletIdAndReasonSince(@Param("walletId") UUID walletId,
                                                @Param("reason") String reason,
                                                @Param("since") java.time.Instant since);
}

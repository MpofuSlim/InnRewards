package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.TransactionType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface LoyaltyTransactionRepository extends JpaRepository<LoyaltyTransaction, UUID> {

    /**
     * Any row of the merchant with this reference, whatever its type — a
     * TRANSFER's or an ADJUSTMENT's free text included. <b>Never decide
     * idempotency on it</b>: use {@link #findMerchantReference}, which reads
     * only the merchant's own reference namespace (FC-78).
     */
    Optional<LoyaltyTransaction> findFirstByMerchantIdAndReference(UUID merchantId, String reference);

    /**
     * The types whose {@code reference} is NOT the merchant's idempotency key:
     * exactly the types {@code uq_txn_merchant_reference} leaves out (V16). A
     * transfer stores the customer's own note there, and an adjustment an
     * operator's reason, so neither may block, or be replayed as, a till's
     * earn or burn. {@code MerchantReferenceNamespaceTest} ties this set to the
     * index's predicate.
     */
    Set<TransactionType> OUTSIDE_MERCHANT_REFERENCES =
            Collections.unmodifiableSet(EnumSet.of(TransactionType.TRANSFER, TransactionType.ADJUSTMENT));

    Optional<LoyaltyTransaction> findFirstByMerchantIdAndReferenceAndTypeNotIn(
            UUID merchantId, String reference, Collection<TransactionType> types);

    /**
     * The row holding this reference in the merchant's reference namespace —
     * the rows the unique index covers — or empty. Every idempotency pre-check
     * and replay (earn, burn, guest checkout, ticketing) reads through this, so
     * a transfer note or an adjustment reason can never make a till's call a
     * 409 or a replay (FC-78).
     */
    default Optional<LoyaltyTransaction> findMerchantReference(UUID merchantId, String reference) {
        return findFirstByMerchantIdAndReferenceAndTypeNotIn(merchantId, reference, OUTSIDE_MERCHANT_REFERENCES);
    }

    /**
     * Pessimistic-write lock on a single transaction row. Used by
     * {@code TransactionService.reverse} so two concurrent reversals of the same
     * original serialize: the first holds the lock, flips status to REVERSED and
     * commits; the second blocks, then re-reads status=REVERSED and is rejected
     * with ALREADY_REVERSED instead of inserting a second compensating credit.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM LoyaltyTransaction t WHERE t.id = :id")
    Optional<LoyaltyTransaction> lockById(@Param("id") UUID id);

    List<LoyaltyTransaction> findTop50ByUserIdOrderByCreatedAtDesc(UUID userId);

    Page<LoyaltyTransaction> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    /**
     * Every transaction belonging to ANY of the given LoyaltyUser projections,
     * newest first. A customer's phone can map to one LoyaltyUser per tenant, so
     * a phone-keyed statement has to span all of them — paginating each
     * projection separately and stitching the pages in Java would produce a
     * globally mis-ordered feed. Kept as an `IN` so the ordering and the page
     * window are both computed by the database over the whole set.
     *
     * <p>Callers must pass a non-empty list: an empty {@code IN ()} is a syntax
     * error on some dialects and a full scan on others.
     */
    Page<LoyaltyTransaction> findByUserIdInOrderByCreatedAtDesc(List<UUID> userIds, Pageable pageable);

    /**
     * Summed ABSOLUTE value of the ADJUSTMENT rows one operator has posted
     * since {@code since}. Backs the per-operator daily ceiling in
     * {@code TransactionService.adjust}.
     *
     * <p>Absolute, not net, and that is the whole point: summing signed deltas
     * would let an operator post +10,000 and −10,000 and show a daily total of
     * zero, having moved 20,000 points. It is the movement that is being
     * bounded, not the balance.
     *
     * <p>Scoped to {@code postedBy} rather than to the merchant or the target
     * user, because the thing being rate-limited is a person's authority to
     * mint points — an operator who spreads adjustments across many customers
     * or several merchants in one tenant is exactly the case this catches.
     *
     * <p>Rows with a null {@code postedBy} (server-side or pre-V32 legacy) can
     * never match a non-null caller id, so they are excluded for free.
     */
    @Query("""
        SELECT COALESCE(SUM(ABS(t.pointsDelta)), 0)
        FROM LoyaltyTransaction t
        WHERE t.postedBy = :postedBy
          AND t.type = com.innbucks.loyaltyservice.entity.TransactionType.ADJUSTMENT
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
          AND t.createdAt >= :since
        """)
    BigDecimal sumAbsAdjustmentsByOperatorSince(@Param("postedBy") UUID postedBy,
                                                @Param("since") Instant since);

    // ---- issuance budgets (IssuanceGuard, 2026-12-16) -----------------------

    /**
     * The rows that count as points ISSUED, shared by the three budget sums
     * below: POSTED (a reversed earn is REVERSED and no longer counts), a
     * positive points delta (a 0-point earn issued nothing; a burn is negative),
     * and not one of {@code :excluded} — the caller passes
     * {@code IssuanceGuard.NON_EARNING_TYPE_NAMES} (TRANSFER, REDEMPTION,
     * ADJUSTMENT): a transfer's credit leg moves points that already existed, a
     * reversal's compensating row is an ADJUSTMENT, and a manual adjustment has
     * its own ceilings. Summed over {@code created_at >= :since}.
     */
    String ISSUANCE_SINCE = """
          AND t.created_at >= :since
          AND t.status = 'POSTED'
          AND t.points_delta > 0
          AND t.type NOT IN (:excluded)
        """;

    /**
     * Points one poster (the row's {@code posted_by}: a cashier, a POS key, a
     * scanning customer) issued since {@code :since}. Index-backed by
     * {@code idx_txn_posted_by_created_at} (V81). {@code IssuanceBudgetPostgresIT}
     * EXPLAINs this exact string.
     */
    String ISSUED_BY_POSTER_SQL = """
        SELECT COALESCE(SUM(t.points_delta), 0)
        FROM loyalty_transactions t
        WHERE t.posted_by = :poster
        """ + ISSUANCE_SINCE;

    /** Points one shop issued since {@code :since}; index-backed by {@code idx_txn_tenant_shop_created} (V13). */
    String ISSUED_AT_SHOP_SQL = """
        SELECT COALESCE(SUM(t.points_delta), 0)
        FROM loyalty_transactions t
        WHERE t.tenant_id = :tenantId
          AND t.shop_id = :shopId
        """ + ISSUANCE_SINCE;

    /** Points one merchant issued since {@code :since}; index-backed by {@code idx_txn_merchant_created_at} (V57). */
    String ISSUED_BY_MERCHANT_SQL = """
        SELECT COALESCE(SUM(t.points_delta), 0)
        FROM loyalty_transactions t
        WHERE t.merchant_id = :merchantId
        """ + ISSUANCE_SINCE;

    /**
     * The merchants that issued the most points since {@code :since}, largest
     * first, at most {@code :limit} (2026-12-18, {@code IssuanceTopJob}): the
     * same "issued" as the budgets ({@link #ISSUANCE_SINCE}). Rows are
     * {@code [merchant_id, points]}. Index-backed by {@code idx_txn_created_at}
     * (the window) — one grouped scan of the window's rows every few minutes.
     */
    String TOP_ISSUING_MERCHANTS_SQL = """
        SELECT t.merchant_id, SUM(t.points_delta) AS points
        FROM loyalty_transactions t
        WHERE t.merchant_id IS NOT NULL
        """ + ISSUANCE_SINCE + """
        GROUP BY t.merchant_id
        ORDER BY points DESC, t.merchant_id
        LIMIT :limit
        """;

    /** {@link #TOP_ISSUING_MERCHANTS_SQL} by shop: rows are {@code [shop_id, points]}. */
    String TOP_ISSUING_SHOPS_SQL = """
        SELECT t.shop_id, SUM(t.points_delta) AS points
        FROM loyalty_transactions t
        WHERE t.shop_id IS NOT NULL
        """ + ISSUANCE_SINCE + """
        GROUP BY t.shop_id
        ORDER BY points DESC, t.shop_id
        LIMIT :limit
        """;

    @Query(value = TOP_ISSUING_MERCHANTS_SQL, nativeQuery = true)
    List<Object[]> topIssuingMerchantsSince(@Param("since") Instant since,
                                            @Param("excluded") Collection<String> excluded,
                                            @Param("limit") int limit);

    @Query(value = TOP_ISSUING_SHOPS_SQL, nativeQuery = true)
    List<Object[]> topIssuingShopsSince(@Param("since") Instant since,
                                        @Param("excluded") Collection<String> excluded,
                                        @Param("limit") int limit);

    @Query(value = ISSUED_BY_POSTER_SQL, nativeQuery = true)
    BigDecimal sumIssuedByPosterSince(@Param("poster") UUID poster,
                                      @Param("since") Instant since,
                                      @Param("excluded") Collection<String> excluded);

    @Query(value = ISSUED_AT_SHOP_SQL, nativeQuery = true)
    BigDecimal sumIssuedAtShopSince(@Param("tenantId") UUID tenantId,
                                    @Param("shopId") UUID shopId,
                                    @Param("since") Instant since,
                                    @Param("excluded") Collection<String> excluded);

    @Query(value = ISSUED_BY_MERCHANT_SQL, nativeQuery = true)
    BigDecimal sumIssuedByMerchantSince(@Param("merchantId") UUID merchantId,
                                        @Param("since") Instant since,
                                        @Param("excluded") Collection<String> excluded);

    /**
     * Serialises every capped manual adjustment of one operator for the rest of
     * the calling transaction (FC-84), so the per-operator daily ceiling is
     * summed AFTER the previous adjustment committed: parallel requests can no
     * longer each see room under the cap. Key space {@code adjustment-operator:};
     * taken before any wallet row lock, and nothing else takes it.
     */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('adjustment-operator:' || :operator, 0))",
            nativeQuery = true)
    Integer lockAdjustmentOperator(@Param("operator") String operator);

    /**
     * How MANY adjustments one operator posted since {@code since} (2026-12-16),
     * whatever became of them: each one texted its customer. A reversal's
     * compensating ADJUSTMENT row ({@code reverses_id} set) is not one. Read
     * under {@link #lockAdjustmentOperator}. V81's {@code (posted_by, created_at)}
     * index.
     */
    @Query("""
        SELECT COUNT(t)
        FROM LoyaltyTransaction t
        WHERE t.postedBy = :postedBy
          AND t.type = com.innbucks.loyaltyservice.entity.TransactionType.ADJUSTMENT
          AND t.reversesId IS NULL
          AND t.createdAt >= :since
        """)
    long countAdjustmentsByOperatorSince(@Param("postedBy") UUID postedBy, @Param("since") Instant since);

    /**
     * How many adjustments one customer account received since {@code since}
     * (2026-12-16), by anyone; reversal rows excluded. Read under
     * {@link #lockAdjustmentCustomer}. {@code idx_txn_user}.
     */
    @Query("""
        SELECT COUNT(t)
        FROM LoyaltyTransaction t
        WHERE t.userId = :userId
          AND t.type = com.innbucks.loyaltyservice.entity.TransactionType.ADJUSTMENT
          AND t.reversesId IS NULL
          AND t.createdAt >= :since
        """)
    long countAdjustmentsForUserSince(@Param("userId") UUID userId, @Param("since") Instant since);

    /**
     * Serialises the adjustments one customer account receives (2026-12-16), so
     * the count above sees every one that committed before. Key space
     * {@code adjustment-customer:}; taken after {@link #lockAdjustmentOperator}
     * and before any wallet row lock, and nothing else takes it.
     */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('adjustment-customer:' || :userId, 0))",
            nativeQuery = true)
    Integer lockAdjustmentCustomer(@Param("userId") String userId);

    Page<LoyaltyTransaction> findByTenantIdAndShopIdOrderByCreatedAtDesc(UUID tenantId, UUID shopId, Pageable pageable);

    // Detailed per-shop points report: every transaction at a shop within
    // [from, to), paginated. Ordering comes from the caller's Pageable
    // (ReportingService defaults it to createdAt DESC when unsorted).
    Page<LoyaltyTransaction> findByTenantIdAndShopIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
            UUID tenantId, UUID shopId, Instant from, Instant to, Pageable pageable);

    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.merchantId = :merchantId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumPointsIssued(@Param("merchantId") UUID merchantId,
                               @Param("from") Instant from,
                               @Param("to") Instant to);

    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.merchantId = :merchantId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumPointsRedeemed(@Param("merchantId") UUID merchantId,
                                 @Param("from") Instant from,
                                 @Param("to") Instant to);

    /**
     * Stamp every transaction an invoice billed with that invoice's id (IN-9).
     *
     * <p>The merchant / window / status predicate is character-for-character the
     * one {@link #sumPointsIssued} and {@link #sumPointsRedeemed} use. That is
     * the whole contract: the rows stamped MUST be exactly the rows summed, or
     * the invoice reference on a report would point at a bill whose printed
     * {@code pointsIssued} doesn't account for that row.
     *
     * <p>{@code invoiceId IS NULL} makes this claim-once. A row already
     * attributed to an earlier invoice is never re-attributed to a later one —
     * which matters when billing periods overlap (a merchant switching
     * DAILY -> MONTHLY can have a day covered twice). First invoice to bill a
     * row owns it; re-stamping would silently rewrite billing history.
     *
     * @return how many rows were stamped
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE LoyaltyTransaction t
           SET t.invoiceId = :invoiceId
         WHERE t.merchantId = :merchantId
           AND t.createdAt >= :from AND t.createdAt < :to
           AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
           AND t.invoiceId IS NULL
        """)
    int stampInvoice(@Param("invoiceId") UUID invoiceId,
                     @Param("merchantId") UUID merchantId,
                     @Param("from") Instant from,
                     @Param("to") Instant to);

    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.userId = :userId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumPointsIssuedByUser(@Param("userId") UUID userId,
                                     @Param("from") Instant from,
                                     @Param("to") Instant to);

    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.userId = :userId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumPointsRedeemedByUser(@Param("userId") UUID userId,
                                       @Param("from") Instant from,
                                       @Param("to") Instant to);

    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId AND t.shopId = :shopId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumPointsIssuedByShop(@Param("tenantId") UUID tenantId,
                                     @Param("shopId") UUID shopId,
                                     @Param("from") Instant from,
                                     @Param("to") Instant to);

    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId AND t.shopId = :shopId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumPointsRedeemedByShop(@Param("tenantId") UUID tenantId,
                                       @Param("shopId") UUID shopId,
                                       @Param("from") Instant from,
                                       @Param("to") Instant to);

    /**
     * Per-customer (phone) points breakdown for a shop over a period, ONE PAGE
     * of it (2026-12-17: it was unbounded, a shop's whole customer list in one
     * answer). Transactions store the customer's {@code userId}, not their
     * phone, so this theta-joins to {@code LoyaltyUser}. Row shape:
     * [String phoneNumber, BigDecimal issued, BigDecimal redeemed, long count].
     *
     * <p>Ordered here, so every page is a slice of one total order: points
     * issued, highest first, then the phone ascending (a phone is unique per
     * group). Pass an UNSORTED {@code Pageable}: the order is the query's.
     */
    @Query(value = """
        SELECT u.phoneNumber,
               COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0),
               COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0),
               COUNT(t)
        FROM LoyaltyTransaction t, LoyaltyUser u
        WHERE u.id = t.userId
          AND t.tenantId = :tenantId AND t.shopId = :shopId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        GROUP BY u.phoneNumber
        ORDER BY COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0) DESC,
                 u.phoneNumber ASC
        """,
        countQuery = """
        SELECT COUNT(DISTINCT u.phoneNumber)
        FROM LoyaltyTransaction t, LoyaltyUser u
        WHERE u.id = t.userId
          AND t.tenantId = :tenantId AND t.shopId = :shopId
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    Page<Object[]> pointsByPhoneForShop(@Param("tenantId") UUID tenantId,
                                        @Param("shopId") UUID shopId,
                                        @Param("from") Instant from,
                                        @Param("to") Instant to,
                                        Pageable pageable);

    /**
     * Net points originated by a tenant (issued minus redeemed), all-time, from
     * the ledger. Wallets are global per customer now, so per-tenant outstanding
     * can no longer come from wallet balances — it's derived here from the
     * tenant's transaction attribution, which is preserved on every row.
     */
    @Query("""
        SELECT COALESCE(SUM(t.pointsDelta), 0)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumNetPointsByTenant(@Param("tenantId") UUID tenantId);

    long countByMerchantIdAndCreatedAtBetween(UUID merchantId, Instant from, Instant to);

    long countByUserIdAndCreatedAtBetween(UUID userId, Instant from, Instant to);

    long countByTenantIdAndShopIdAndCreatedAtBetween(UUID tenantId, UUID shopId, Instant from, Instant to);

    /**
     * Type + count + issued + redeemed in one query. Powers the "points by
     * type" report — operators see "PURCHASE: 1842 txns issuing 184k pts"
     * in a single row instead of running the existing count-only
     * {@link #countByType} alongside two sum queries per type.
     */
    @Query("""
        SELECT t.type,
               COUNT(t),
               COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0),
               COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId
          AND (:merchantId IS NULL OR t.merchantId = :merchantId)
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        GROUP BY t.type
        """)
    List<Object[]> sumPointsByType(@Param("tenantId") UUID tenantId,
                                   @Param("merchantId") UUID merchantId,
                                   @Param("from") Instant from,
                                   @Param("to") Instant to);

    /**
     * Daily buckets for time-series charts. `date_trunc` runs identically
     * in Postgres and H2's PostgreSQL-compat mode (used by the unit
     * suite). Returns one row per UTC day in [from, to), even days with
     * activity that nets to zero — but skips days with no rows, so the
     * caller has to backfill empty buckets if they want a contiguous
     * series. Doing the backfill in Java keeps this query single-purpose.
     */
    @Query(value = """
        SELECT DATE_TRUNC('day', t.created_at) AS bucket,
               COALESCE(SUM(CASE WHEN t.points_delta > 0 THEN t.points_delta ELSE 0 END), 0) AS issued,
               COALESCE(SUM(CASE WHEN t.points_delta < 0 THEN -t.points_delta ELSE 0 END), 0) AS redeemed,
               COUNT(*) AS txn_count
        FROM loyalty_transactions t
        WHERE t.tenant_id = :tenantId
          AND (CAST(:merchantId AS VARCHAR) IS NULL OR t.merchant_id = :merchantId)
          AND t.created_at >= :from AND t.created_at < :to
          AND t.status = 'POSTED'
        GROUP BY DATE_TRUNC('day', t.created_at)
        ORDER BY bucket
        """, nativeQuery = true)
    List<Object[]> dailyPointBuckets(@Param("tenantId") UUID tenantId,
                                     @Param("merchantId") UUID merchantId,
                                     @Param("from") Instant from,
                                     @Param("to") Instant to);

    /**
     * Range scan for CSV export. Sorted by createdAt so the file is
     * deterministic and operators can resume / diff. Paged because a
     * busy tenant's month of transactions can be hundreds of thousands
     * of rows; the export controller streams pages rather than holding
     * everything in memory at once.
     */
    // ---- The transaction CSV export, keyset-paged (2026-12-17) ----
    // One page = the rows after the last one written, by (createdAt, id): no
    // OFFSET (which re-reads every earlier row) and no COUNT per page. The
    // first page passes the range start and the all-zero UUID. The same query
    // with an OFFSET of the row cap and a page of 1 is the truncation probe.

    String EXPORT_AFTER = " AND t.createdAt >= :from AND t.createdAt < :to"
            + " AND (t.createdAt > :afterAt OR (t.createdAt = :afterAt AND t.id > :afterId))"
            + " ORDER BY t.createdAt ASC, t.id ASC";

    @Query("SELECT t FROM LoyaltyTransaction t WHERE t.tenantId = :tenantId" + EXPORT_AFTER)
    List<LoyaltyTransaction> exportPageForTenant(@Param("tenantId") UUID tenantId,
                                                 @Param("from") Instant from, @Param("to") Instant to,
                                                 @Param("afterAt") Instant afterAt, @Param("afterId") UUID afterId,
                                                 Pageable page);

    @Query("SELECT t FROM LoyaltyTransaction t WHERE t.tenantId = :tenantId AND t.merchantId = :merchantId"
            + EXPORT_AFTER)
    List<LoyaltyTransaction> exportPageForMerchant(@Param("tenantId") UUID tenantId,
                                                   @Param("merchantId") UUID merchantId,
                                                   @Param("from") Instant from, @Param("to") Instant to,
                                                   @Param("afterAt") Instant afterAt, @Param("afterId") UUID afterId,
                                                   Pageable page);

    @Query("SELECT t FROM LoyaltyTransaction t WHERE t.tenantId = :tenantId AND t.merchantId IN :merchantIds"
            + EXPORT_AFTER)
    List<LoyaltyTransaction> exportPageForMerchants(@Param("tenantId") UUID tenantId,
                                                    @Param("merchantIds") Collection<UUID> merchantIds,
                                                    @Param("from") Instant from, @Param("to") Instant to,
                                                    @Param("afterAt") Instant afterAt, @Param("afterId") UUID afterId,
                                                    Pageable page);

    Page<LoyaltyTransaction> findByTenantIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(
            UUID tenantId, Instant from, Instant to, Pageable pageable);

    Page<LoyaltyTransaction> findByTenantIdAndMerchantIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(
            UUID tenantId, UUID merchantId, Instant from, Instant to, Pageable pageable);

    @Query("""
        SELECT t.type, COUNT(t)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId
          AND (:merchantId IS NULL OR t.merchantId = :merchantId)
          AND t.createdAt >= :from AND t.createdAt < :to
        GROUP BY t.type
        """)
    List<Object[]> countByType(@Param("tenantId") UUID tenantId,
                               @Param("merchantId") UUID merchantId,
                               @Param("from") Instant from,
                               @Param("to") Instant to);

    // --- Merchant-set twins, for a caller scoped to some merchants of a tenant
    // (MerchantAuthz.readableMerchants). Never called with an empty set: the
    // service answers "nothing" itself, since IN () is not portable SQL.

    @Query("""
        SELECT t.type, COUNT(t)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId
          AND t.merchantId IN :merchantIds
          AND t.createdAt >= :from AND t.createdAt < :to
        GROUP BY t.type
        """)
    List<Object[]> countByTypeForMerchants(@Param("tenantId") UUID tenantId,
                                           @Param("merchantIds") java.util.Collection<UUID> merchantIds,
                                           @Param("from") Instant from,
                                           @Param("to") Instant to);

    @Query("""
        SELECT t.type,
               COUNT(t),
               COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0),
               COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId
          AND t.merchantId IN :merchantIds
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        GROUP BY t.type
        """)
    List<Object[]> sumPointsByTypeForMerchants(@Param("tenantId") UUID tenantId,
                                               @Param("merchantIds") java.util.Collection<UUID> merchantIds,
                                               @Param("from") Instant from,
                                               @Param("to") Instant to);

    @Query(value = """
        SELECT DATE_TRUNC('day', t.created_at) AS bucket,
               COALESCE(SUM(CASE WHEN t.points_delta > 0 THEN t.points_delta ELSE 0 END), 0) AS issued,
               COALESCE(SUM(CASE WHEN t.points_delta < 0 THEN -t.points_delta ELSE 0 END), 0) AS redeemed,
               COUNT(*) AS txn_count
        FROM loyalty_transactions t
        WHERE t.tenant_id = :tenantId
          AND t.merchant_id IN (:merchantIds)
          AND t.created_at >= :from AND t.created_at < :to
          AND t.status = 'POSTED'
        GROUP BY DATE_TRUNC('day', t.created_at)
        ORDER BY bucket
        """, nativeQuery = true)
    List<Object[]> dailyPointBucketsForMerchants(@Param("tenantId") UUID tenantId,
                                                 @Param("merchantIds") java.util.Collection<UUID> merchantIds,
                                                 @Param("from") Instant from,
                                                 @Param("to") Instant to);

    @Query("""
        SELECT COALESCE(SUM(t.pointsDelta), 0)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId
          AND t.merchantId IN :merchantIds
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    BigDecimal sumNetPointsForMerchants(@Param("tenantId") UUID tenantId,
                                        @Param("merchantIds") java.util.Collection<UUID> merchantIds);

    Page<LoyaltyTransaction> findByTenantIdAndMerchantIdInAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(
            UUID tenantId, java.util.Collection<UUID> merchantIds, Instant from, Instant to, Pageable pageable);

    @Query("""
        SELECT COUNT(t) FROM LoyaltyTransaction t
        WHERE t.createdAt >= :from
        """)
    long countSince(@Param("from") Instant from);

    /** Platform txn count since {@code from}, EXCLUDING one tenant — keeps the
     *  internal ticketing tenant out of the operator overview. */
    @Query("""
        SELECT COUNT(t) FROM LoyaltyTransaction t
        WHERE t.createdAt >= :from AND t.tenantId <> :tenantId
        """)
    long countSinceExcludingTenant(@Param("from") Instant from, @Param("tenantId") UUID tenantId);

    long countByCampaignId(UUID campaignId);

    /** Distinct customers who ever transacted at the merchant (merchant-360 report). */
    @Query("""
        SELECT COUNT(DISTINCT t.userId) FROM LoyaltyTransaction t
        WHERE t.merchantId = :merchantId
        """)
    long countDistinctUsersByMerchantId(@Param("merchantId") UUID merchantId);

    Optional<LoyaltyTransaction> findFirstByMerchantIdOrderByCreatedAtAsc(UUID merchantId);

    Optional<LoyaltyTransaction> findFirstByMerchantIdOrderByCreatedAtDesc(UUID merchantId);

    // --- Grouped twins for the reports that used to loop over merchants. Each
    // keeps the per-merchant query's predicate and only replaces
    // "t.merchantId = :merchantId" with a set (or a sub-select), so the rows
    // counted are the same rows; the caller assembles per merchant in memory.
    // Never called with an empty set: IN () is not portable SQL.

    /**
     * Operator dashboard: points issued and redeemed in {@code [from, to)} across
     * every merchant whose tenant is NOT {@code excludedTenantId}, as ONE row
     * {@code [issued, redeemed]}. The same CASE, window and POSTED filter as
     * {@link #sumPointsIssued} / {@link #sumPointsRedeemed}; it replaces calling
     * both once per merchant and adding the results up.
     */
    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0),
               COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.merchantId IN (SELECT m.id FROM Merchant m WHERE m.tenantId <> :excludedTenantId)
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        """)
    List<Object[]> sumPointsIssuedAndRedeemedExcludingTenant(@Param("excludedTenantId") UUID excludedTenantId,
                                                             @Param("from") Instant from,
                                                             @Param("to") Instant to);

    /**
     * {@link #sumPointsIssued} and {@link #sumPointsRedeemed} for several
     * merchants at once: {@code [merchantId, issued, redeemed]}, one row per
     * merchant that has a matching row (absent = zero on both sides).
     */
    @Query("""
        SELECT t.merchantId,
               COALESCE(SUM(CASE WHEN t.pointsDelta > 0 THEN t.pointsDelta ELSE 0 END), 0),
               COALESCE(SUM(CASE WHEN t.pointsDelta < 0 THEN -t.pointsDelta ELSE 0 END), 0)
        FROM LoyaltyTransaction t
        WHERE t.merchantId IN :merchantIds
          AND t.createdAt >= :from AND t.createdAt < :to
          AND t.status = com.innbucks.loyaltyservice.entity.LoyaltyTransaction.Status.POSTED
        GROUP BY t.merchantId
        """)
    List<Object[]> sumPointsByMerchant(@Param("merchantIds") java.util.Collection<UUID> merchantIds,
                                       @Param("from") Instant from,
                                       @Param("to") Instant to);

    /** {@link #countByType} for several merchants of one tenant:
     *  {@code [merchantId, type, count]}. */
    @Query("""
        SELECT t.merchantId, t.type, COUNT(t)
        FROM LoyaltyTransaction t
        WHERE t.tenantId = :tenantId
          AND t.merchantId IN :merchantIds
          AND t.createdAt >= :from AND t.createdAt < :to
        GROUP BY t.merchantId, t.type
        """)
    List<Object[]> countByTypeByMerchant(@Param("tenantId") UUID tenantId,
                                         @Param("merchantIds") java.util.Collection<UUID> merchantIds,
                                         @Param("from") Instant from,
                                         @Param("to") Instant to);

    /**
     * Four per-merchant reads of the merchant-360 report in one grouped query:
     * {@code [merchantId, countCreatedBetween, firstCreatedAt, lastCreatedAt,
     * distinctUsers]}.
     * <ul>
     *   <li>the count is {@link #countByMerchantIdAndCreatedAtBetween} — BETWEEN,
     *       inclusive at both ends, as the derived query is;</li>
     *   <li>first / last are what {@link #findFirstByMerchantIdOrderByCreatedAtAsc}
     *       / {@code ...Desc} returned the createdAt of, over every row of the
     *       merchant (no window, no status);</li>
     *   <li>distinct users is {@link #countDistinctUsersByMerchantId}, also
     *       over every row.</li>
     * </ul>
     * A merchant with no transactions at all has no row: count 0, no first or
     * last, no customers — exactly what the per-merchant calls answered.
     */
    @Query("""
        SELECT t.merchantId,
               SUM(CASE WHEN t.createdAt BETWEEN :from AND :to THEN 1 ELSE 0 END),
               MIN(t.createdAt),
               MAX(t.createdAt),
               COUNT(DISTINCT t.userId)
        FROM LoyaltyTransaction t
        WHERE t.merchantId IN :merchantIds
        GROUP BY t.merchantId
        """)
    List<Object[]> activityByMerchant(@Param("merchantIds") java.util.Collection<UUID> merchantIds,
                                      @Param("from") Instant from,
                                      @Param("to") Instant to);
}

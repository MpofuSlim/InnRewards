package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.VoucherListRow;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The delivery queue of voucher lists (V73). Every state change is ONE
 * conditional UPDATE on the row's current status, so the sender, a resend and
 * a second sender (should ShedLock ever let one through) can never overwrite
 * each other: whichever statement finds the row in the state it expects wins,
 * the other changes nothing.
 */
public interface VoucherListRowRepository extends JpaRepository<VoucherListRow, UUID> {

    List<VoucherListRow> findByListIdOrderByLineNumberAsc(UUID listId);

    /** Queued lines that are due, oldest first. Backed by {@code idx_voucher_list_rows_due}. */
    @Query("""
        SELECT r.id FROM VoucherListRow r
         WHERE r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED
           AND r.nextAttemptAt <= :now
         ORDER BY r.nextAttemptAt, r.id
        """)
    List<UUID> findDueIds(@Param("now") Instant now, Pageable page);

    /**
     * Takes a due line for one attempt: counts the attempt and moves its next
     * attempt to {@code lease}, so a sender that dies mid-send leaves the line
     * to be tried again once the lease ends, never lost. 0 = not due any more.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE VoucherListRow r
           SET r.attempts = r.attempts + 1, r.nextAttemptAt = :lease, r.updatedAt = :now
         WHERE r.id = :id
           AND r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED
           AND r.nextAttemptAt <= :now
        """)
    int claim(@Param("id") UUID id, @Param("now") Instant now, @Param("lease") Instant lease);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE VoucherListRow r
           SET r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.SENT,
               r.channel = :channel, r.sentAt = :now, r.nextAttemptAt = NULL,
               r.failureCode = NULL, r.failureReason = NULL, r.updatedAt = :now
         WHERE r.id = :id
           AND r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED
        """)
    int markSent(@Param("id") UUID id, @Param("channel") VoucherListRow.Channel channel,
                 @Param("now") Instant now);

    /** A failed attempt with attempts left: stays QUEUED, due again at {@code next}. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE VoucherListRow r
           SET r.nextAttemptAt = :next, r.failureReason = :reason, r.updatedAt = :now
         WHERE r.id = :id
           AND r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED
        """)
    int retryLater(@Param("id") UUID id, @Param("reason") String reason, @Param("next") Instant next,
                   @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE VoucherListRow r
           SET r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.FAILED,
               r.failureCode = :code, r.failureReason = :reason, r.nextAttemptAt = NULL,
               r.updatedAt = :now
         WHERE r.id = :id
           AND r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED
        """)
    int markFailed(@Param("id") UUID id, @Param("code") String code, @Param("reason") String reason,
                   @Param("now") Instant now);

    /** A line's attempts, as a scalar: readable even when the row cannot be hydrated. */
    @Query("SELECT r.attempts FROM VoucherListRow r WHERE r.id = :id")
    Integer findAttempts(@Param("id") UUID id);

    /** A line whose handling threw, with attempts left: one more attempt counted, due again at {@code next}. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE VoucherListRow r
           SET r.attempts = r.attempts + 1, r.nextAttemptAt = :next, r.failureReason = :reason, r.updatedAt = :now
         WHERE r.id = :id
           AND r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED
        """)
    int deferAfterError(@Param("id") UUID id, @Param("reason") String reason, @Param("next") Instant next,
                        @Param("now") Instant now);

    /** A line whose handling threw on its last attempt: counted and FAILED. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE VoucherListRow r
           SET r.attempts = r.attempts + 1,
               r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.FAILED,
               r.failureCode = :code, r.failureReason = :reason, r.nextAttemptAt = NULL, r.updatedAt = :now
         WHERE r.id = :id
           AND r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED
        """)
    int failAfterError(@Param("id") UUID id, @Param("code") String code, @Param("reason") String reason,
                       @Param("now") Instant now);

    /**
     * Puts a list's lines whose MESSAGE failed back in the queue, with a fresh
     * set of attempts. A line that failed because its voucher was revoked,
     * used up or moved to someone else stays FAILED: sending again would fail
     * again, or send a code to someone who no longer holds it.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE VoucherListRow r
           SET r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.QUEUED,
               r.attempts = 0, r.nextAttemptAt = :now, r.failureCode = NULL,
               r.failureReason = NULL, r.updatedAt = :now
         WHERE r.listId = :listId
           AND r.status = com.innbucks.loyaltyservice.entity.VoucherListRow.Status.FAILED
           AND r.failureCode = 'DELIVERY_FAILED'
        """)
    int requeueFailedDeliveries(@Param("listId") UUID listId, @Param("now") Instant now);
}

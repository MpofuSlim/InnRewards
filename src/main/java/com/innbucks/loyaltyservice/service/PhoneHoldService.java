package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.PhoneHold;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.PhoneHoldRepository;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * A fraud hold is a property of the PHONE (V82, 2026-12-16, the bot-abuse
 * review).
 *
 * <p>The MAIN wallet is global per phone, so a hold that lived on one per-tenant
 * projection ({@code loyalty_users.status = BLOCKED}) froze nothing: the same
 * phone spent the same wallet through its projection in every other tenant, and
 * opened new ones. A {@code phone_holds} row is the fact, and the spend gate
 * reads the fact:
 * <ul>
 *   <li>{@link UserService#spendabilityOf} answers BLOCKED for a held phone,
 *       whatever its projection's status, so every points, transfer and voucher
 *       spend gate refuses it;</li>
 *   <li>placing a hold turns the phone's ACTIVE projections BLOCKED, in every
 *       tenant, and signs the phone out of every loyalty session; a projection
 *       created while the phone is held is born BLOCKED where it would have been
 *       born ACTIVE, a registration while it is held makes BLOCKED what it
 *       would have made ACTIVE ({@link UserService#registerPhone}), and the
 *       sweeper's heal arm leaves a held phone's PENDING rows alone;</li>
 *   <li>PENDING and INACTIVE projections keep their status: they spend nothing
 *       anyway, and leaving them as they are is what lets a lift restore every
 *       BLOCKED projection to ACTIVE without ever skipping a registration (a
 *       PENDING row is never turned ACTIVE by a hold and its lift);</li>
 *   <li>lifting it (the unblock, SUPER_ADMIN or support) deletes the row and
 *       returns EVERY BLOCKED projection of the phone to ACTIVE, the old
 *       per-tenant unblock's own answer, a block from before V82 included.</li>
 * </ul>
 * A held phone cannot earn either: every earn refuses a BLOCKED projection (as
 * it did before V82) and a held phone (V82), on every channel. It can still
 * RECEIVE points and vouchers from someone else; it cannot use them until the
 * hold is lifted.
 *
 * <p>Not taken here, on purpose: the per-phone CREATE lock
 * ({@code WalletRepository.lockPhoneForCreate}). An automatic hold runs inside
 * {@code FraudService.record}, which may be called in a transaction of its own
 * while the caller's transaction holds that lock for the same phone (two
 * connections on one thread: a wait Postgres cannot see). So a projection
 * created at the same instant as a hold can be left ACTIVE; the spend gate
 * reads this table, so it still spends nothing, and the next lift or hold
 * converges it.
 */
@Service
@Slf4j
public class PhoneHoldService {

    private final PhoneHoldRepository holds;
    private final LoyaltyUserRepository users;
    private final LoyaltySessionService sessions;
    private final LoyaltyMetrics metrics;

    public PhoneHoldService(PhoneHoldRepository holds, LoyaltyUserRepository users,
                            LoyaltySessionService sessions, LoyaltyMetrics metrics) {
        this.holds = holds;
        this.users = users;
        this.sessions = sessions;
        this.metrics = metrics;
    }

    /** What placing a hold did. {@code newlyHeld} false: the phone was already held. */
    public record HoldOutcome(boolean newlyHeld, int membershipsBlocked, int sessionsRevoked) {}

    /** What lifting a hold did. {@code wasHeld} false: only BLOCKED rows from before V82 were restored. */
    public record LiftOutcome(boolean wasHeld, int membershipsRestored) {}

    public boolean isHeld(String phone) {
        return phone != null && !phone.isBlank() && holds.existsById(phone);
    }

    /**
     * The velocity rule's hold on the caller's own PROVEN phone
     * ({@code FraudService}, the only caller). {@code tenantId} is where the
     * attempt that tripped it happened.
     */
    @Transactional
    public HoldOutcome holdAutomatically(UUID tenantId, String phone, long attempts) {
        return hold(phone, PhoneHold.Kind.AUTOMATIC, null, tenantId,
                attempts + " refused attempts in the fraud window");
    }

    /** Support's or a SUPER_ADMIN's hold, with the reason they gave. */
    @Transactional
    public HoldOutcome holdManually(String phone, String heldBy, String reason) {
        return hold(phone, PhoneHold.Kind.MANUAL, heldBy, null, reason);
    }

    private HoldOutcome hold(String phone, PhoneHold.Kind kind, String heldBy, UUID tenantId, String note) {
        boolean newlyHeld = holds.insertIfAbsent(phone, kind.name(), Instant.now(), heldBy, tenantId,
                note == null ? null : truncate(note, 500)) == 1;
        int blocked = 0;
        for (LoyaltyUser u : users.findByPhoneNumber(phone)) {
            if (u.getStatus() == LoyaltyUser.Status.ACTIVE) {
                u.setStatus(LoyaltyUser.Status.BLOCKED);
                blocked++;
            }
        }
        // Signed out of every loyalty session, and every phone-scoped access token
        // issued so far is refused (after commit). A fleet CUSTOMER token is
        // user-service's: it stays valid, but every spend it reaches is refused.
        int revoked = sessions.revokeAllForPhone(phone,
                kind == PhoneHold.Kind.AUTOMATIC ? "fraud_hold" : "manual_hold");
        if (newlyHeld) {
            metrics.incPhoneHold(LoyaltyMetrics.PHONE_HOLD_PLACED,
                    kind == PhoneHold.Kind.AUTOMATIC ? LoyaltyMetrics.PHONE_HOLD_AUTOMATIC
                            : LoyaltyMetrics.PHONE_HOLD_MANUAL);
        }
        log.warn("Phone hold {} ({}) on {}: {} account(s) blocked, {} session row(s) revoked{}",
                newlyHeld ? "placed" : "already in place", kind, MsisdnMasking.mask(phone), blocked, revoked,
                tenantId == null ? "" : ", tripped in tenant " + tenantId);
        return new HoldOutcome(newlyHeld, blocked, revoked);
    }

    /**
     * Lifts the fraud hold the named account is under, then releases the whole
     * PHONE, every tenant's projection with it.
     *
     * <p>Refused {@code 409 USER_NOT_BLOCKED} unless the account is BLOCKED or
     * its phone is held: this never becomes a "make it active" lever for a
     * PENDING or INACTIVE account. "Or its phone is held" is what lifts a hold on
     * a phone whose accounts are all PENDING or INACTIVE (a hold leaves those as
     * they are): the hold goes and they keep their status.
     */
    @Transactional
    public LoyaltyUser unblock(UUID tenantId, UUID userId) {
        LoyaltyUser u = requireAccount(tenantId, userId);
        if (u.getStatus() != LoyaltyUser.Status.BLOCKED && !isHeld(u.getPhoneNumber())) {
            throw LoyaltyException.conflict("USER_NOT_BLOCKED",
                    "This account is not blocked (status " + u.getStatus() + ").");
        }
        lift(u.getPhoneNumber());
        return u;
    }

    /** The account named, in the tenant named: 404 unknown, 403 {@code CROSS_TENANT}. */
    public LoyaltyUser requireAccount(UUID tenantId, UUID userId) {
        LoyaltyUser u = users.findById(userId).orElseThrow(() -> LoyaltyException.notFound("user"));
        if (!u.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "user belongs to a different tenant");
        }
        return u;
    }

    /**
     * Deletes the hold and returns every BLOCKED projection of the phone to
     * ACTIVE: the ones the hold blocked were ACTIVE, and a BLOCKED row from
     * before V82 got ACTIVE from the old unblock too. A PENDING or INACTIVE
     * projection is left as it is, so a lift never skips a registration.
     */
    @Transactional
    public LiftOutcome lift(String phone) {
        boolean wasHeld = holds.deleteByPhone(phone) > 0;
        int n = 0;
        for (LoyaltyUser u : users.findByPhoneNumber(phone)) {
            if (u.getStatus() == LoyaltyUser.Status.BLOCKED) {
                u.setStatus(LoyaltyUser.Status.ACTIVE);
                // Cleared too: a block from before V82 could be stamped over an
                // old deactivation, and an ACTIVE row must not keep claiming an
                // operator did it.
                u.setStatusReason(null);
                n++;
            }
        }
        if (wasHeld) {
            metrics.incPhoneHold(LoyaltyMetrics.PHONE_HOLD_LIFTED, LoyaltyMetrics.PHONE_HOLD_MANUAL);
        }
        log.warn("Phone hold lifted on {}: {} account(s) back to ACTIVE{}", MsisdnMasking.mask(phone), n,
                wasHeld ? "" : " (no hold row: a block from before V82)");
        return new LiftOutcome(wasHeld, n);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}

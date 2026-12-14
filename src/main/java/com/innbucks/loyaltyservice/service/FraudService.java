package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.repository.FraudAttemptRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class FraudService {

    private static final Logger log = LoggerFactory.getLogger(FraudService.class);

    private final FraudAttemptRepository fraud;
    private final LoyaltyUserRepository users;
    private final LoyaltyProperties props;
    private final com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics;

    /**
     * The refusals the velocity auto-block counts: only those that look like
     * GUESSING codes or USING SOMEONE ELSE'S voucher (2026-12-14).
     * <ul>
     *   <li>{@code INVALID_CODE}: a voucher redeem of a code that does not exist
     *       here (or a partner voucher presented in the app by someone who is
     *       not its holder, which answers exactly like an unknown code);</li>
     *   <li>{@code NOT_ASSIGNEE}: a voucher redeem of a voucher held by someone
     *       else (or of holder-less bulk stock).</li>
     * </ul>
     *
     * <p><b>Everything else is still RECORDED, never counted.</b> A plain
     * customer reaches the expiry, revoked, spent, wrong-shop and blocked-holder
     * refusals only for a voucher held on their OWN proven phone: the holder
     * check ({@code NOT_ASSIGNEE}) runs before them. Counting them let a customer
     * who retried a spent voucher five times in a minute block their own account,
     * which only support can lift. {@code BAD_SIGNATURE} is a fault in the stored
     * row, never something the presenter can produce. Every QR consume refusal
     * stays out (a QR's unknown token is {@code QR_NOT_FOUND}, its own reason,
     * since 2026-12-14: it used to be recorded as {@code INVALID_CODE} and
     * counted like a guessed voucher code). The staff-only reasons can never name
     * a plain customer anyway.
     */
    static final java.util.Set<FraudAttempt.Reason> VELOCITY_REASONS = java.util.EnumSet.of(
            FraudAttempt.Reason.INVALID_CODE,
            FraudAttempt.Reason.NOT_ASSIGNEE);

    public FraudService(FraudAttemptRepository fraud,
                        LoyaltyUserRepository users,
                        LoyaltyProperties props,
                        com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics) {
        this.fraud = fraud;
        this.users = users;
        this.props = props;
        this.metrics = metrics;
    }

    // REQUIRES_NEW is load-bearing, not an optimisation. Every caller follows
    // the pattern "record the attempt, then THROW the rejection" from inside a
    // @Transactional service — and a plain joined transaction meant the fraud
    // row (and even the velocity auto-block below) ROLLED BACK with the
    // rejection it was recording. The controller docs promise "failed attempts
    // are recorded in fraud_attempts"; without this, none of them were. A
    // separate transaction commits the evidence regardless of the caller's
    // outcome, at the standard REQUIRES_NEW cost of a second pooled connection
    // for its duration.
    /**
     * Records a rejected attempt as evidence, and applies the velocity auto-block
     * where it can be aimed correctly (see {@link #blockCaller}).
     *
     * <p><b>{@code userId} is what the request CLAIMED, not an attribution.</b>
     * Several callers pass a raw body field, so the stored value may name someone
     * who had nothing to do with the attempt. It is kept because a forensic
     * record should capture what was submitted — but never read a
     * {@code fraud_attempts.user_id} as "this person did it", and in particular
     * never block an account on the strength of one without checking the rest of
     * the row first.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public FraudAttempt record(UUID tenantId, UUID userId, UUID merchantId, String voucherCode,
                               FraudAttempt.Reason reason, String detail,
                               String deviceFingerprint, String ipAddress) {
        // PROVEN (FC-77): only a plain customer's token names who presented the
        // attempt. Staff, POS keys, mixed tokens and S2S read null here.
        String callerPhone = CallerDetails.currentProvenPhone();
        boolean counted = callerPhone != null && VELOCITY_REASONS.contains(reason);
        if (counted) {
            // Before the write and the count, so a burst from one phone queues
            // and each attempt sees the ones before it.
            fraud.lockCallerPhone(callerPhone);
        }

        FraudAttempt fa = new FraudAttempt();
        fa.setTenantId(tenantId);
        fa.setUserId(userId);
        fa.setMerchantId(merchantId);
        fa.setVoucherCode(voucherCode);
        fa.setReason(reason);
        fa.setDetail(detail);
        fa.setDeviceFingerprint(deviceFingerprint);
        fa.setIpAddress(ipAddress);
        fa.setCallerPhone(callerPhone);
        fraud.save(fa);
        metrics.incFraudRejected(reason.name());

        // Security hardening batch (2026-12-09): counted by the caller's PROVEN
        // phone, never by the device fingerprint. That field is the caller's
        // to choose: everyone sending the same value counted toward one
        // customer's threshold, and a caller who rotated it, or left it off,
        // was never counted at all. The fingerprint is still stored as evidence.
        if (counted) {
            Instant since = Instant.now().minusSeconds(props.voucher().fraudWindowSeconds());
            long count = fraud.countByCallerPhoneAndReasonInAndCreatedAtAfter(callerPhone, VELOCITY_REASONS, since);
            if (count >= props.voucher().fraudVelocityThreshold()) {
                blockCaller(tenantId, callerPhone, count);
            }
        }
        return fa;
    }

    /**
     * Blocks the AUTHENTICATED CALLER's own loyalty account in the attempt's
     * tenant, and nobody else's.
     *
     * <p><b>This used to block {@code userId}, the parameter above.</b> On the
     * voucher-redeem path that value is {@code req.userId()}: a raw body field,
     * passed into {@code record()} before the voucher is known to exist and
     * before any ownership check. Five malformed redeems naming a victim's UUID
     * flipped that victim to BLOCKED. The rule now is the one that should always
     * have applied to a punitive action: <b>act only on an identity the request
     * has PROVEN</b> — the plain customer's proven phone (FC-77), looked up in
     * the attempt's tenant (FC-84), and since 2026-12-09 also the key the
     * attempts are COUNTED by, so nothing the caller chooses can steer either
     * the count or the block.
     *
     * <p><b>A staff-operated till blocks nobody</b> (it has no proven phone): at
     * a till the device is the shop's while the person presenting bad codes is a
     * customer, and blocking the cashier would let any customer disable a member
     * of staff. Same for the S2S paths. Those attempts are still recorded and
     * still counted on {@code loyalty.fraud.rejected}; only the automatic
     * punishment is withheld where it cannot be aimed.
     */
    private void blockCaller(UUID tenantId, String callerPhone, long count) {
        String masked = com.innbucks.loyaltyservice.util.MsisdnMasking.mask(callerPhone);
        if (tenantId == null) {
            log.warn("Velocity threshold hit ({} refused attempts from caller {}) with no tenant — "
                    + "recording only, blocking nobody", count, masked);
            return;
        }
        users.findByTenantIdAndPhoneNumber(tenantId, callerPhone).ifPresentOrElse(u -> {
            if (u.getStatus() != LoyaltyUser.Status.BLOCKED) {
                u.setStatus(LoyaltyUser.Status.BLOCKED);
                log.warn("Auto-blocking caller's loyalty account {} after {} refused attempts from caller {}",
                        u.getId(), count, masked);
            }
        }, () -> log.warn("Velocity threshold hit ({} refused attempts from caller {}) but the caller has no "
                + "account in tenant {} — recording only, blocking nobody", count, masked, tenantId));
    }
}

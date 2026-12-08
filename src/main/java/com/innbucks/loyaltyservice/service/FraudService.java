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
     * where it can be aimed correctly (see {@link #blockCallerIfSelfService}).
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
        FraudAttempt fa = new FraudAttempt();
        fa.setTenantId(tenantId);
        fa.setUserId(userId);
        fa.setMerchantId(merchantId);
        fa.setVoucherCode(voucherCode);
        fa.setReason(reason);
        fa.setDetail(detail);
        fa.setDeviceFingerprint(deviceFingerprint);
        fa.setIpAddress(ipAddress);
        fraud.save(fa);
        metrics.incFraudRejected(reason.name());

        if (deviceFingerprint != null) {
            Instant since = Instant.now().minusSeconds(props.voucher().fraudWindowSeconds());
            long count = fraud.countByDeviceFingerprintAndCreatedAtAfter(deviceFingerprint, since);
            if (count >= props.voucher().fraudVelocityThreshold()) {
                blockCallerIfSelfService(tenantId, count, deviceFingerprint);
            }
        }
        return fa;
    }

    /**
     * Blocks the AUTHENTICATED CALLER's own loyalty account — and nobody else's.
     *
     * <p><b>This used to block {@code userId}, the parameter above.</b> On the
     * voucher-redeem path that value is {@code req.userId()}: a raw body field,
     * passed into {@code record()} on the very first branch of
     * {@code VoucherService.doRedeem}, before the voucher is known to exist and
     * before any ownership, assignee or merchant check runs. The lookup carried
     * no tenant check either. So five malformed redeem calls naming a victim's
     * UUID, from one device fingerprint the attacker also chooses, flipped that
     * victim to BLOCKED — across any tenant, unspendable, and with no code path
     * anywhere in this service that transitions a row back out of BLOCKED.
     *
     * <p>The rule now is the one that should always have applied to a punitive
     * action: <b>act only on an identity the request has PROVEN</b>. The subject
     * is resolved from the security context, never from the request body: the
     * plain customer's PROVEN phone, looked up in the attempt's tenant (FC-84) —
     * the same identity the ownership guards elsewhere rely on — so neither a
     * body field nor a token's userId claim can name someone else.
     *
     * <p><b>Deliberate narrowing: a staff-operated till now blocks nobody.</b>
     * The velocity signal is keyed by DEVICE, and at a till the device belongs to
     * the shop while the person presenting bad codes is a customer. Blocking the
     * cashier's loyalty account for that was never right, and it handed any
     * customer a way to disable a member of staff. Same for the S2S paths, which
     * carry no customer principal at all. Those attempts are still recorded and
     * still counted — {@code fraud_attempts} and
     * {@code loyalty.fraud.rejected} are how an operator sees an attack — but the
     * automatic punishment is withheld where it cannot be aimed correctly.
     */
    private void blockCallerIfSelfService(UUID tenantId, long count, String deviceFingerprint) {
        // PROVEN (FC-77): only a plain customer's token says who they are, so
        // only a plain customer can ever be blocked, and only themselves. Staff,
        // POS keys, mixed tokens and the S2S paths answer null here.
        String callerPhone = CallerDetails.currentProvenPhone();
        if (callerPhone == null) {
            log.warn("Velocity threshold hit ({} attempts from device {}) but the caller is not a "
                    + "self-service customer — recording only, blocking nobody", count, deviceFingerprint);
            return;
        }
        if (tenantId == null) {
            log.warn("Velocity threshold hit ({} attempts from device {}) with no tenant — recording "
                    + "only, blocking nobody", count, deviceFingerprint);
            return;
        }
        // FC-84 (2026-12-08): the caller's account is found by their PROVEN
        // phone in this tenant. It used to be users.findById(the token's userId
        // claim), but that claim is user-service's account uuid (loyalty's own
        // session tokens carry none), never a loyalty_users.id, so the lookup
        // found nothing and the auto-block never fired for anyone. The phone is
        // the identity every other "your own account" check here compares
        // (UserService.requireCallerOwns), and a row found by it IS the caller's.
        users.findByTenantIdAndPhoneNumber(tenantId, callerPhone).ifPresentOrElse(u -> {
            if (u.getStatus() != LoyaltyUser.Status.BLOCKED) {
                u.setStatus(LoyaltyUser.Status.BLOCKED);
                log.warn("Auto-blocking caller's loyalty account {} after {} attempts from device {}",
                        u.getId(), count, deviceFingerprint);
            }
        }, () -> log.warn("Velocity threshold hit ({} attempts from device {}) but the caller has no "
                + "account in tenant {} — recording only, blocking nobody", count, deviceFingerprint, tenantId));
    }
}

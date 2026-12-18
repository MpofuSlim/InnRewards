package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.VoucherActionLimitProperties;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Staff voucher REVOKES and staff TRANSFERS of a customer's voucher are capped
 * per operator, and the holder is told when it matters (2026-12-18, "Staff
 * voucher revokes and transfers are capped" in CLAUDE.md). Before, a merchant or
 * shop admin passed the tenant, partner and merchant checks and then revoked or
 * re-pointed any number of their merchant's customer vouchers, silently.
 *
 * <ul>
 *   <li><b>The cap</b> ({@link #spend}): one FIXED window per operator (the POS
 *       key id, else the token's {@code userUuid}, else its subject), counted by
 *       {@link FixedWindowCounter} in one Lua call that sets the key's TTL. Every
 *       counted action counts, a refused one included. Over the cap: the
 *       operator's mode ({@link Operator}) decides — WATCH counts
 *       {@code would_refuse} and lets it through; ENFORCE counts {@code refused}
 *       and answers {@code 429 REVOKE_LIMIT_EXCEEDED} / {@code
 *       TRANSFER_LIMIT_EXCEEDED} with {@code Retry-After}, before anything is
 *       written. Redis unavailable: allowed, counted on
 *       {@code loyalty.voucher.action_limit_unavailable{action}} (fail open: a cap
 *       is not a safety key). SUPER_ADMIN and plain customers are never counted.</li>
 *   <li><b>A PAID voucher revoked</b> ({@link #revokedPaid}): one bought through a
 *       voucher purchase order that was paid. Whether staff may revoke one at all
 *       is the owner's open decision, so it is NOT refused; it is counted on
 *       {@code loyalty.voucher.paid_revoked{caller}} and the holder is told
 *       (through the customer-message guard), without the code.</li>
 * </ul>
 * Keys: {@code loyalty:voucher-action:<action>:<sha256(operator)>}, never an id in clear.
 */
@Component
public class VoucherActionLimits {

    private static final Logger log = LoggerFactory.getLogger(VoucherActionLimits.class);

    /** Which action, for the key, the metric's {@code action} tag and the refusal. */
    public enum Action {
        REVOKE("revoke"), TRANSFER("transfer");

        private final String tag;

        Action(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    /** Who is acting, for the mode and the metric's {@code caller} tag. */
    public enum Operator {
        /** A POS API key's till token. */
        POS_KEY("pos_key"),
        /** A SHOP_ADMIN / SHOP_USER token pinned to a shop: a till's supervisor signs in this way. */
        SHOP_STAFF("shop_staff"),
        /** Every other non-customer token but SUPER_ADMIN: the Foundry portal's people. */
        STAFF("staff");

        private final String tag;

        Operator(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    static final String METRIC = "loyalty.voucher.action_limit";
    static final String UNAVAILABLE_METRIC = "loyalty.voucher.action_limit_unavailable";
    static final String PAID_REVOKED_METRIC = "loyalty.voucher.paid_revoked";
    static final String KEY_PREFIX = "loyalty:voucher-action:";
    static final String SUPER_ADMIN_TAG = "super_admin";
    private static final long LOG_INTERVAL_NANOS = 60_000_000_000L;

    private final VoucherActionLimitProperties props;
    private final FixedWindowCounter counter;
    private final VoucherPurchaseOrderRepository orders;
    private final MemberActivityNotifier notifier;
    private final MeterRegistry meters;
    private final LimitBreaches breaches;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final AtomicLong lastUnavailableWarn = new AtomicLong(System.nanoTime() - LOG_INTERVAL_NANOS);

    @Autowired
    public VoucherActionLimits(VoucherActionLimitProperties props, FixedWindowCounter counter,
                               VoucherPurchaseOrderRepository orders, MemberActivityNotifier notifier,
                               ObjectProvider<MeterRegistry> meters) {
        this(props, counter, orders, notifier, meters.getIfAvailable());
    }

    VoucherActionLimits(VoucherActionLimitProperties props, FixedWindowCounter counter,
                        VoucherPurchaseOrderRepository orders, MemberActivityNotifier notifier,
                        MeterRegistry meters) {
        this.props = props;
        this.counter = counter;
        this.orders = orders;
        this.notifier = notifier;
        this.meters = meters;
        this.breaches = new LimitBreaches(log, "Voucher action limit", null, Clock.systemUTC());
        if (meters != null) {
            // Registered at 0 at startup: increase() cannot see a series' first sample.
            for (Action action : Action.values()) {
                for (Operator operator : Operator.values()) {
                    limitCounter(action, operator, LoyaltyMetrics.LIMIT_WOULD_REFUSE);
                    limitCounter(action, operator, LoyaltyMetrics.LIMIT_REFUSED);
                }
                unavailableCounter(action);
            }
            for (Operator operator : Operator.values()) {
                paidRevokedCounter(operator.tag());
            }
            paidRevokedCounter(SUPER_ADMIN_TAG);
        }
    }

    /**
     * Counts one {@code action} by the authenticated operator, and refuses it when
     * the operator's kind is enforced and over the cap. Call it after the
     * endpoint's own checks and before anything is written. A no-op for
     * SUPER_ADMIN, a plain customer and an unauthenticated context.
     *
     * @throws TooManyRequestsException when enforced and over the cap
     */
    public void spend(Action action) {
        if (CallerDetails.isPlainCustomer() || CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return;
        }
        String id = operatorId();
        if (id == null) {
            return;
        }
        Operator operator = operatorKind();
        LimitMode mode = modeOf(action, operator);
        int max = action == Action.REVOKE ? props.maxRevokesPerOperator() : props.maxTransfersPerOperator();
        if (!mode.checks() || max <= 0) {
            return;
        }
        String ref = FixedWindowCounter.ref(operator.tag() + ":" + id);
        String key = KEY_PREFIX + action.tag() + ":" + ref;
        List<FixedWindowCounter.Window> counted =
                counter == null ? null : counter.count(List.of(key), List.of(props.window()));
        if (counted == null || counted.isEmpty()) {
            unavailable(action);
            return;
        }
        FixedWindowCounter.Window w = counted.get(0);
        if (w.count() <= max) {
            return;
        }
        boolean refuse = mode == LimitMode.ENFORCE;
        inc(limitCounter(action, operator, refuse ? LoyaltyMetrics.LIMIT_REFUSED : LoyaltyMetrics.LIMIT_WOULD_REFUSE));
        String detail = "operator=" + operator.tag() + " ref=" + ref + " merchant=" + CallerDetails.currentMerchantId()
                + " shop=" + CallerDetails.currentShopId() + " count=" + w.count() + "/" + max;
        breaches.breached(mode, action.tag(), operator.tag() + ":" + id, () -> detail);
        if (refuse) {
            long seconds = (w.ttlMillis() + 999) / 1000;
            throw action == Action.REVOKE
                    ? new TooManyRequestsException(TooManyRequestsException.REVOKE_LIMIT_EXCEEDED,
                            revokeMessage(props.window()), seconds)
                    : new TooManyRequestsException(TooManyRequestsException.TRANSFER_LIMIT_EXCEEDED,
                            transferMessage(props.window()), seconds);
        }
    }

    /** Whether this voucher was bought through a voucher purchase order that was paid. */
    public boolean isPaid(UUID voucherId) {
        return voucherId != null && orders != null
                && orders.existsByVoucherIdAndStatus(voucherId, VoucherPurchaseOrder.Status.PAID);
    }

    /**
     * A paid voucher that still held value was revoked: counted, and its holder
     * told after the revoke commits. Never throws, never refuses.
     *
     * @param holderPhone the holder's phone, or null (nobody to tell)
     */
    public void revokedPaid(Voucher v, String holderPhone) {
        try {
            String who = CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN") ? SUPER_ADMIN_TAG : operatorKind().tag();
            inc(paidRevokedCounter(who));
            log.info("Paid voucher revoked voucherId={} merchantId={} by={} holderNotified={}",
                    v.getId(), v.getMerchantId(), who, holderPhone != null && !holderPhone.isBlank());
            if (notifier != null && holderPhone != null && !holderPhone.isBlank()) {
                UUID merchantId = v.getMerchantId();
                java.math.BigDecimal value = v.getValue();
                String currency = v.getCurrency();
                com.innbucks.loyaltyservice.util.AfterCommit.run(() ->
                        notifier.notifyVoucherRevoked(merchantId, holderPhone, value, currency));
            }
        } catch (RuntimeException e) {
            log.warn("Paid-voucher revoke follow-up failed voucherId={}: {}", v.getId(), e.getMessage());
        }
    }

    /** The operator's kind, from the verified token. */
    static Operator operatorKind() {
        if (CallerDetails.isPosApiKey()) {
            return Operator.POS_KEY;
        }
        if (CallerDetails.currentShopId() != null && CallerDetails.hasAnyRole("ROLE_SHOP_ADMIN", "ROLE_SHOP_USER")) {
            return Operator.SHOP_STAFF;
        }
        return Operator.STAFF;
    }

    /** The key id for a POS key, else the token's userUuid, else its subject. */
    private static String operatorId() {
        UUID userId = CallerDetails.currentUserId();
        if (userId != null) {
            return userId.toString();
        }
        String subject = CallerDetails.currentEmail();
        return subject == null || subject.isBlank() ? null : "sub:" + subject.strip();
    }

    private LimitMode modeOf(Action action, Operator operator) {
        return switch (action) {
            case REVOKE -> switch (operator) {
                case POS_KEY -> props.revokePosKeyMode();
                case SHOP_STAFF -> props.revokeShopStaffMode();
                case STAFF -> props.revokeStaffMode();
            };
            case TRANSFER -> switch (operator) {
                case POS_KEY -> props.transferPosKeyMode();
                case SHOP_STAFF -> props.transferShopStaffMode();
                case STAFF -> props.transferStaffMode();
            };
        };
    }

    /** The refusal message, naming the cell's window ("24 hours" by default). */
    static String revokeMessage(Duration window) {
        return TooManyRequestsException.REVOKE_LIMIT_MESSAGE.replace("24 hours", describe(window));
    }

    static String transferMessage(Duration window) {
        return TooManyRequestsException.TRANSFER_LIMIT_MESSAGE.replace("24 hours", describe(window));
    }

    static String describe(Duration window) {
        long minutes = window.toMinutes();
        if (minutes % 60 == 0) {
            long hours = minutes / 60;
            return hours == 1 ? "an hour" : hours + " hours";
        }
        return minutes + " minutes";
    }

    private void unavailable(Action action) {
        inc(unavailableCounter(action));
        long now = System.nanoTime();
        long last = lastUnavailableWarn.get();
        if (now - last >= LOG_INTERVAL_NANOS && lastUnavailableWarn.compareAndSet(last, now)) {
            log.warn("Voucher action limits could not be checked (action={}); allowing it", action.tag());
        }
    }

    private Counter limitCounter(Action action, Operator operator, String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(action.tag() + "|" + operator.tag() + "|" + outcome,
                k -> Counter.builder(METRIC)
                        .description("Staff voucher revokes and transfers over a per-operator cap: counted in "
                                + "watch mode, refused in enforce mode")
                        .tag("action", action.tag())
                        .tag("caller", operator.tag())
                        .tag("outcome", outcome)
                        .register(meters));
    }

    private Counter unavailableCounter(Action action) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent("unavailable|" + action.tag(),
                k -> Counter.builder(UNAVAILABLE_METRIC)
                        .description("Staff voucher revokes and transfers allowed without a cap check because "
                                + "Redis could not answer")
                        .tag("action", action.tag())
                        .register(meters));
    }

    private Counter paidRevokedCounter(String caller) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent("paid|" + caller,
                k -> Counter.builder(PAID_REVOKED_METRIC)
                        .description("Paid vouchers (bought through a paid purchase order) revoked while they "
                                + "still held value; the holder is told")
                        .tag("caller", caller)
                        .register(meters));
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }
}

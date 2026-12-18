package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How many UNPAID voucher purchase orders may wait at once (2026-12-17,
 * "Outage risks are bounded" in CLAUDE.md). An order costs nothing to create
 * and nothing ever capped them, so a script could fill
 * {@code voucher_purchase_orders} with orders nobody pays.
 *
 * <p>Two caps, checked when an order is created, before it is written: open
 * orders per creating ACCOUNT ({@code issuer_user_id}, the token's userUuid:
 * a POS key's id, a cashier's or admin's account) and per PAYER phone (as
 * stored). Open = PENDING_PAYMENT and not yet past its deadline; a paid or
 * expired order frees its place.
 *
 * <p><b>Who is watched and who is enforced.</b> A till's POS key holds the
 * SHOP_USER role and so may call {@code POST /loyalty/vouchers/purchase},
 * although the POS guide does not list it: the POS key kind is {@code watch} by
 * default (counted, refuses nothing). Every other caller (a person on the
 * Foundry portal or signed in at a till) is {@code enforce}: {@code 429
 * VOUCHER_ORDER_LIMIT_REACHED} with {@code Retry-After} = when the first of the
 * open orders stops being payable. The partner voucher API creates its orders
 * elsewhere and is not counted.
 *
 * <p>A soft cap: two creates at the same instant can each see room, by one.
 * Counted on {@code loyalty.voucher_order.limit{check, caller, outcome}},
 * every series registered at 0.
 */
@Component
public class VoucherOrderLimits {

    private static final Logger log = LoggerFactory.getLogger(VoucherOrderLimits.class);

    static final String METRIC = "loyalty.voucher_order.limit";
    static final String CHECK_CALLER = "caller";
    static final String CHECK_PAYER = "payer";
    static final String CALLER_POS_KEY = "pos_key";
    static final String CALLER_STAFF = "staff";
    static final String WOULD_REFUSE = "would_refuse";
    static final String REFUSED = "refused";

    public static final String VOUCHER_ORDER_LIMIT_REACHED = "VOUCHER_ORDER_LIMIT_REACHED";
    public static final String VOUCHER_ORDER_LIMIT_MESSAGE =
            "Too many unpaid voucher orders are waiting. Complete one or let it expire, then try again.";

    private final CapacityProperties props;
    private final VoucherPurchaseOrderRepository orders;
    private final MeterRegistry meters;
    private final Clock clock;
    private final boolean off;
    private final LimitBreaches breaches;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    @Autowired
    public VoucherOrderLimits(CapacityProperties props, VoucherPurchaseOrderRepository orders,
                              ObjectProvider<MeterRegistry> meters) {
        this(props, orders, meters.getIfAvailable(), Clock.systemUTC(), false);
    }

    VoucherOrderLimits(CapacityProperties props, VoucherPurchaseOrderRepository orders, MeterRegistry meters,
                       Clock clock, boolean off) {
        this.props = props;
        this.orders = orders;
        this.meters = meters;
        this.clock = clock;
        this.off = off;
        this.breaches = new LimitBreaches(log, "Voucher order limit", null, clock);
        if (meters != null) {
            for (String check : List.of(CHECK_CALLER, CHECK_PAYER)) {
                for (String caller : List.of(CALLER_POS_KEY, CALLER_STAFF)) {
                    counter(check, caller, WOULD_REFUSE);
                    counter(check, caller, REFUSED);
                }
            }
        }
    }

    /** Limits that check nothing: what a VoucherPurchaseService built by hand uses. */
    public static VoucherOrderLimits off() {
        return new VoucherOrderLimits(CapacityProperties.defaults(), null, null, Clock.systemUTC(), true);
    }

    /**
     * Checks both caps for a new order paid from {@code payerPhone}, created by
     * the current caller.
     *
     * @throws TooManyRequestsException {@code 429 VOUCHER_ORDER_LIMIT_REACHED}, only when enforced
     */
    public void requireRoomForOrder(String payerPhone) {
        if (off) {
            return;
        }
        String caller = CallerDetails.isPosApiKey() ? CALLER_POS_KEY : CALLER_STAFF;
        LimitMode mode = CALLER_POS_KEY.equals(caller) ? props.voucherOrderPosKeyMode() : props.voucherOrderStaffMode();
        if (!mode.checks()) {
            return;
        }
        Instant now = clock.instant();
        UUID issuer = CallerDetails.currentUserId();
        int maxCaller = props.voucherOrderMaxOpenPerCaller();
        if (issuer != null && maxCaller > 0) {
            long open = orders.countOpenByIssuer(issuer, now);
            if (open >= maxCaller) {
                crossed(mode, CHECK_CALLER, caller, issuer.toString(), open, maxCaller,
                        () -> orders.firstOpenExpiryByIssuer(issuer, now), now);
            }
        }
        int maxPayer = props.voucherOrderMaxOpenPerPayer();
        if (payerPhone != null && !payerPhone.isBlank() && maxPayer > 0) {
            long open = orders.countOpenByPayer(payerPhone, now);
            if (open >= maxPayer) {
                crossed(mode, CHECK_PAYER, caller, FixedWindowCounter.ref(payerPhone.strip()), open, maxPayer,
                        () -> orders.firstOpenExpiryByPayer(payerPhone, now), now);
            }
        }
    }

    private void crossed(LimitMode mode, String check, String caller, String subject, long open, int max,
                         java.util.function.Supplier<Instant> firstExpiry, Instant now) {
        boolean refuse = mode == LimitMode.ENFORCE;
        inc(counter(check, caller, refuse ? REFUSED : WOULD_REFUSE));
        // The subject is an account id or a hash of the payer phone: never a phone.
        breaches.breached(mode, check, caller + ":" + subject,
                () -> "caller=" + caller + " subject=" + subject + " open=" + open + " max=" + max);
        if (refuse) {
            Instant first = firstExpiry.get();
            long seconds = first == null ? 60 : Math.max(1, Duration.between(now, first).toSeconds() + 1);
            throw new TooManyRequestsException(VOUCHER_ORDER_LIMIT_REACHED, VOUCHER_ORDER_LIMIT_MESSAGE, seconds);
        }
    }

    private Counter counter(String check, String caller, String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(check + "|" + caller + "|" + outcome, k -> Counter.builder(METRIC)
                .description("Voucher purchase orders over the open-order cap: counted in watch mode, "
                        + "refused in enforce mode")
                .tag("check", check)
                .tag("caller", caller)
                .tag("outcome", outcome)
                .register(meters));
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }
}

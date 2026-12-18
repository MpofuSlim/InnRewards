package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How many EXPIRED / REVOKED / ALREADY_REDEEMED voucher refusals one caller
 * records per hour (2026-12-17, "Outage risks are bounded" in CLAUDE.md).
 *
 * <p>Each of those refusals writes two rows (a REJECTED {@code voucher_redemptions}
 * row and a {@code fraud_attempts} row) and is not counted by the guess guard
 * (the code is real), so replaying one spent voucher code wrote two rows a
 * request with no bound. Past {@code refusal-evidence-per-hour} (20) for one
 * caller in an hour, the SAME answer is given and neither row is written; an
 * expired voucher is still flipped to EXPIRED. The rows these reasons write
 * are never counted by the fraud auto-block (not in {@code VELOCITY_REASONS}),
 * so skipping them blocks nobody and frees nobody.
 *
 * <p>The caller: the partner (partner voucher API), else the token's account,
 * else its proven phone, else its subject; one Redis FIXED window an hour
 * ({@link FixedWindowCounter}, the TTL set in the same script), the shape of
 * batch 3's QR consume-miss budget. Redis unavailable, or no caller to key by:
 * recorded, as before (fail open). Never throws.
 *
 * <p>Counted on {@code loyalty.voucher.refusal_evidence{reason, outcome}}
 * ({@code recorded}, {@code not_recorded}, {@code unchecked}), every series
 * registered at 0.
 */
@Component
public class RefusalEvidenceBudget {

    static final String METRIC = "loyalty.voucher.refusal_evidence";
    static final String KEY_PREFIX = "loyalty:voucher:refusal:";
    public static final String EXPIRED = "expired";
    public static final String REVOKED = "revoked";
    public static final String ALREADY_REDEEMED = "already_redeemed";
    static final String RECORDED = "recorded";
    static final String NOT_RECORDED = "not_recorded";
    static final String UNCHECKED = "unchecked";

    private final CapacityProperties props;
    private final FixedWindowCounter counter;
    private final MeterRegistry meters;
    private final boolean off;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    @Autowired
    public RefusalEvidenceBudget(CapacityProperties props, FixedWindowCounter counter,
                                 ObjectProvider<MeterRegistry> meters) {
        this(props, counter, meters.getIfAvailable(), false);
    }

    RefusalEvidenceBudget(CapacityProperties props, FixedWindowCounter counter, MeterRegistry meters, boolean off) {
        this.props = props;
        this.counter = counter;
        this.meters = meters;
        this.off = off;
        if (meters != null) {
            for (String reason : List.of(EXPIRED, REVOKED, ALREADY_REDEEMED)) {
                for (String outcome : List.of(RECORDED, NOT_RECORDED, UNCHECKED)) {
                    counter(reason, outcome);
                }
            }
        }
    }

    /** Records every refusal, counts nothing: what a VoucherService built by hand uses. */
    public static RefusalEvidenceBudget off() {
        return new RefusalEvidenceBudget(CapacityProperties.defaults(), null, null, true);
    }

    /**
     * Whether this refusal may write its evidence rows. True while the caller
     * has recorded fewer than the hourly budget, and whenever it cannot be
     * checked.
     *
     * @param partnerId the partner on the partner voucher API, else null (the caller is the token's)
     */
    public boolean record(String reason, UUID partnerId) {
        if (off) {
            return true;
        }
        try {
            if (props.refusalEvidencePerHour() <= 0) {
                inc(counter(reason, RECORDED));
                return true;
            }
            String id = partnerId != null ? "partner:" + partnerId : callerIdentity();
            if (id == null || counter == null) {
                inc(counter(reason, UNCHECKED));
                return true;
            }
            List<FixedWindowCounter.Window> counted = counter.count(
                    List.of(KEY_PREFIX + FixedWindowCounter.ref(id)), List.of(Duration.ofHours(1)));
            if (counted == null || counted.isEmpty()) {
                inc(counter(reason, UNCHECKED));
                return true;
            }
            boolean record = counted.get(0).count() <= props.refusalEvidencePerHour();
            inc(counter(reason, record ? RECORDED : NOT_RECORDED));
            return record;
        } catch (RuntimeException e) {
            inc(counter(reason, UNCHECKED));
            return true;
        }
    }

    /** The token's account, else its proven phone, else its subject. */
    static String callerIdentity() {
        UUID userId = CallerDetails.currentUserId();
        if (userId != null) {
            return "user:" + userId;
        }
        String phone = CallerDetails.currentProvenPhone();
        if (phone != null) {
            return "phone:" + phone.strip();
        }
        String subject = CallerDetails.currentEmail();
        return subject == null || subject.isBlank() ? null : "sub:" + subject.strip();
    }

    private Counter counter(String reason, String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(reason + "|" + outcome, k -> Counter.builder(METRIC)
                .description("EXPIRED / REVOKED / ALREADY_REDEEMED voucher refusals: evidence recorded, "
                        + "not recorded (over the caller's hourly budget), or recorded unchecked")
                .tag("reason", reason)
                .tag("outcome", outcome)
                .register(meters));
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }
}

package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.config.MessageProperties;
import com.innbucks.loyaltyservice.util.MsisdnValidator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The ONE check every customer message passes before it is handed to a channel
 * (2026-12-16, "Messages a bot can make us send are bounded" in CLAUDE.md).
 * {@link NotificationGateway}, {@link MemberActivityNotifier},
 * {@link GuestCheckoutNotifier} and {@link TenantMemberNotifier} ask it once per
 * message, before the first channel is tried, so a WhatsApp-then-SMS fallback
 * counts once. {@code CustomerMessageGuardWiringTest} fails the build if another
 * class sends SMS or WhatsApp without it (the support portal's messages are the
 * one stated exception).
 *
 * <p>It never refuses the action the message is about: the earn, the voucher,
 * the transfer has already happened. It only decides whether the message goes
 * out, and counts every message it stops. Never throws.
 *
 * <ol>
 *   <li><b>Local mobiles only</b> ({@code loyalty.messages.local-mobile-only}): the
 *       recipient must be a mobile number of this cell's country, the transfer's
 *       FC-84 rule ({@link MsisdnValidator#isLocalMobile}). Recipients typed at a
 *       till, on the portal or by a customer used to be any valid number in the
 *       world, and each one cost an international SMS.</li>
 *   <li><b>Budgets</b>, in Redis: at most {@code recipient-budget} messages to one
 *       phone, and {@code merchant-budget} messages caused by one merchant, per
 *       {@code window}. Checked and counted by ONE Lua script that sets every key's
 *       TTL in the same call ({@link #TAKE}): never an INCR and a separate
 *       EXPIRE, which under {@code noeviction} could leave a key that never leaves.
 *       A message over a budget is dropped and counted. <b>Redis unavailable: the
 *       message is SENT</b> (fail open; a message is not a safety key) and counted
 *       {@code loyalty.message.budget_unavailable}.</li>
 * </ol>
 *
 * <p>Keys are {@code loyalty:msg:budget:phone:<sha256(E.164)>} (never the phone
 * itself) and {@code loyalty:msg:budget:merchant:<merchant id>}.
 */
@Slf4j
@Component
public class CustomerMessageGuard {

    /** What a message is, for the metric's {@code kind} tag. A fixed set, so every series exists at 0. */
    public enum Kind {
        /** A voucher's code to its holder (issue, transfer, list, the Flow 2 pay code, the sender copy). */
        VOUCHER("voucher"),
        /** A notice about a voucher: used, expiring, received, sent, paid. */
        VOUCHER_NOTICE("voucher_notice"),
        /** Points earned, redeemed, adjusted, transferred, unlocked or expiring. */
        POINTS("points"),
        /** The till's guest checkout "thanks for shopping". */
        GUEST_CHECKOUT("guest_checkout"),
        /** A business user attached to a tenant (the phone legs). */
        TENANT_MEMBER("tenant_member");

        private final String tag;

        Kind(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    /** Why a message was not sent, or {@link #SEND}. */
    public enum Verdict {
        SEND(null),
        NOT_LOCAL_MOBILE("not_local_mobile"),
        RECIPIENT_BUDGET("recipient_budget"),
        MERCHANT_BUDGET("merchant_budget"),
        /** The {@code customerMessages} runtime off-switch is OFF (2026-12-18, "Kill switches that act"). */
        PAUSED("paused");

        private final String reason;

        Verdict(String reason) {
            this.reason = reason;
        }

        /** The metric's {@code reason} tag; null for {@link #SEND}. */
        public String reason() {
            return reason;
        }
    }

    static final String SUPPRESSED_METRIC = "loyalty.message.suppressed";
    static final String UNAVAILABLE_METRIC = "loyalty.message.budget_unavailable";
    static final String PHONE_PREFIX = "loyalty:msg:budget:phone:";
    static final String MERCHANT_PREFIX = "loyalty:msg:budget:merchant:";
    private static final long LOG_INTERVAL_NANOS = 60_000_000_000L;

    /**
     * KEYS = the budgets that apply; ARGV[1] = the window in ms, ARGV[i+1] = KEYS[i]'s
     * limit. Returns 0 and counts the message on every key, or the 1-based index of
     * the first key already at its limit (nothing counted). The TTL is set in the
     * same call, and re-set on a key found without one (a stray never stays).
     */
    static final RedisScript<Long> TAKE = new DefaultRedisScript<>("""
            for i = 1, #KEYS do
              local c = tonumber(redis.call('GET', KEYS[i]) or '0') or 0
              if c >= tonumber(ARGV[i + 1]) then return i end
            end
            for i = 1, #KEYS do
              redis.call('INCR', KEYS[i])
              if redis.call('PTTL', KEYS[i]) < 0 then redis.call('PEXPIRE', KEYS[i], ARGV[1]) end
            end
            return 0
            """, Long.class);

    private final MessageProperties props;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final MeterRegistry meters;
    private final String country;
    private final boolean permitAll;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final AtomicLong lastWarn = new AtomicLong(System.nanoTime() - LOG_INTERVAL_NANOS);

    private volatile com.innbucks.loyaltyservice.service.KillSwitches killSwitches;

    /** The runtime off-switches (2026-12-18). Unset (a guard built by hand): never paused. */
    @Autowired(required = false)
    public void setKillSwitches(com.innbucks.loyaltyservice.service.KillSwitches killSwitches) {
        this.killSwitches = killSwitches;
    }

    @Autowired
    public CustomerMessageGuard(MessageProperties props, ObjectProvider<StringRedisTemplate> redisProvider,
                                ObjectProvider<MeterRegistry> meters,
                                @Value("${innbucks.country:ZW}") String country) {
        this(props, redisProvider, meters.getIfAvailable(), country, false);
    }

    private CustomerMessageGuard(MessageProperties props, ObjectProvider<StringRedisTemplate> redisProvider,
                                 MeterRegistry meters, String country, boolean permitAll) {
        this.props = props;
        this.redisProvider = redisProvider;
        this.meters = meters;
        this.country = country == null || country.isBlank() ? "ZW" : country.trim().toUpperCase();
        this.permitAll = permitAll;
        if (meters != null) {
            // Registered at 0 at startup: increase() cannot see a series' first sample.
            for (Kind kind : Kind.values()) {
                for (Verdict v : Verdict.values()) {
                    if (v != Verdict.SEND) {
                        suppressed(v, kind);
                    }
                }
                unavailable(kind);
            }
        }
    }

    /**
     * A guard that lets every message through, checks nothing and counts nothing:
     * what a notifier built with {@code new} in a unit test uses, so those tests
     * keep their meaning. Never wired in the application.
     */
    public static CustomerMessageGuard permitAll() {
        return new CustomerMessageGuard(MessageProperties.defaults(), null, null, "ZW", true);
    }

    /** {@link #check} == SEND. */
    public boolean permits(String phone, Kind kind, UUID merchantId) {
        return check(phone, kind, merchantId) == Verdict.SEND;
    }

    /**
     * Whether a message of {@code kind} may go to {@code phone}, counting it
     * against the phone's budget and, when given, {@code merchantId}'s. A refused
     * message is counted on {@code loyalty.message.suppressed{reason,kind}} and
     * logged at DEBUG by kind and reason only (never the phone). Never throws.
     */
    public Verdict check(String phone, Kind kind, UUID merchantId) {
        if (permitAll) {
            return Verdict.SEND;
        }
        try {
            Verdict v = decide(phone, kind, merchantId);
            if (v != Verdict.SEND) {
                inc(suppressed(v, kind));
                // DEBUG, not INFO: a flood is exactly when this would fire, and the
                // metric is the signal. Never the phone.
                log.debug("Customer message not sent: kind={} reason={} merchantId={}",
                        kind.tag(), v.reason(), merchantId);
            }
            return v;
        } catch (RuntimeException e) {
            // A fault in the guard itself never costs the customer the message.
            log.warn("Customer message guard failed for kind={}; sending: {}", kind.tag(), e.toString());
            return Verdict.SEND;
        }
    }

    private Verdict decide(String phone, Kind kind, UUID merchantId) {
        // The customerMessages off-switch (2026-12-18): first, so a paused cell
        // spends no budget and asks Redis nothing. Never refuses the action.
        com.innbucks.loyaltyservice.service.KillSwitches switches = killSwitches;
        if (switches != null
                && !switches.isOn(com.innbucks.loyaltyservice.service.KillSwitches.Feature.CUSTOMER_MESSAGES)) {
            return Verdict.PAUSED;
        }
        String e164 = phone == null ? null : MsisdnValidator.normalizeToE164(phone, country).orElse(null);
        if (Boolean.TRUE.equals(props.localMobileOnly()) && !MsisdnValidator.isLocalMobile(e164, country)) {
            return Verdict.NOT_LOCAL_MOBILE;
        }
        List<String> keys = new ArrayList<>(2);
        List<Verdict> overs = new ArrayList<>(2);
        List<String> args = new ArrayList<>(3);
        args.add(Long.toString(props.window().toMillis()));
        if (props.recipientBudget() > 0) {
            keys.add(PHONE_PREFIX + sha256(e164 != null ? e164 : phone == null ? "" : phone.strip()));
            overs.add(Verdict.RECIPIENT_BUDGET);
            args.add(Integer.toString(props.recipientBudget()));
        }
        if (merchantId != null && props.merchantBudget() > 0) {
            keys.add(MERCHANT_PREFIX + merchantId);
            overs.add(Verdict.MERCHANT_BUDGET);
            args.add(Integer.toString(props.merchantBudget()));
        }
        if (keys.isEmpty()) {
            return Verdict.SEND;
        }
        StringRedisTemplate redis = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (redis == null) {
            budgetUnavailable(kind, "no Redis");
            return Verdict.SEND;
        }
        Long over;
        try {
            over = redis.execute(TAKE, keys, args.toArray());
        } catch (RuntimeException e) {
            budgetUnavailable(kind, e.toString());
            return Verdict.SEND;
        }
        if (over == null) {
            budgetUnavailable(kind, "no answer");
            return Verdict.SEND;
        }
        int index = over.intValue();
        return index <= 0 || index > overs.size() ? Verdict.SEND : overs.get(index - 1);
    }

    private void budgetUnavailable(Kind kind, String why) {
        inc(unavailable(kind));
        long now = System.nanoTime();
        long last = lastWarn.get();
        if (now - last >= LOG_INTERVAL_NANOS && lastWarn.compareAndSet(last, now)) {
            log.warn("Message budgets could not be checked (kind={}); sending anyway: {}", kind.tag(), why);
        }
    }

    private Counter suppressed(Verdict v, Kind kind) {
        return counter(SUPPRESSED_METRIC, "reason", v.reason(), kind,
                "Customer messages not sent: not a local mobile, or over a recipient or merchant budget");
    }

    private Counter unavailable(Kind kind) {
        return counter(UNAVAILABLE_METRIC, null, null, kind,
                "Customer messages sent without a budget check because Redis could not answer");
    }

    private Counter counter(String name, String tagKey, String tagValue, Kind kind, String description) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(name + "|" + tagValue + "|" + kind.tag(), k -> {
            Counter.Builder b = Counter.builder(name).description(description).tag("kind", kind.tag());
            if (tagKey != null) {
                b = b.tag(tagKey, tagValue);
            }
            return b.register(meters);
        });
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

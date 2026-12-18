package com.innbucks.loyaltyservice.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Business-level metrics for the loyalty domain. Spring Boot Actuator already
 * surfaces infrastructure metrics (HTTP latency per endpoint, JVM, Hikari,
 * Tomcat) — these counters add the loyalty-specific signals: how many points
 * moved, how many vouchers issued and redeemed, where fraud was rejected.
 *
 * <p>All names use the {@code loyalty.} prefix so they're easy to dashboard
 * and alert on separately from the Spring defaults. Available at
 * {@code /actuator/prometheus} in the standard exposition format.
 *
 * <p>The MeterRegistry is auto-wired by Spring Boot (a PrometheusMeterRegistry
 * because {@code management.endpoints.web.exposure.include} has {@code prometheus}).
 * Counter increments are nanosecond-scale atomic operations — they can be
 * dropped on hot paths without measurable cost.
 */
@Component
public class LoyaltyMetrics {

    /** {@code table} tag values of {@code loyalty.retention.purged}. */
    public static final String TABLE_QR_TOKENS = "qr_tokens";
    public static final String TABLE_REFRESH_TOKENS = "loyalty_refresh_tokens";
    public static final String TABLE_SUPPORT_ACTIVITY = "support_activity";
    public static final String TABLE_SUPPORT_MESSAGE = "support_message";
    /** Unpaid voucher purchase orders past their retention (VoucherOrderPurgeJob, 2026-12-17). */
    public static final String TABLE_VOUCHER_PURCHASE_ORDERS = "voucher_purchase_orders";

    private final MeterRegistry registry;

    private final Counter vouchersIssued;
    private final Counter vouchersRedeemed;
    private final Counter pendingPromoted;
    private final Counter pointsEarned;
    private final Counter pointsRedeemed;
    private final Counter pointsExpired;
    private final Counter reconciliationDrift;
    private final Counter reconciliationRepaired;
    private final Timer redemptionLatency;

    public LoyaltyMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.vouchersIssued = Counter.builder("loyalty.voucher.issued")
                .description("Total vouchers issued (single + bulk)")
                .register(registry);
        this.vouchersRedeemed = Counter.builder("loyalty.voucher.redeemed")
                .description("Total successful voucher redemptions")
                .register(registry);
        this.pendingPromoted = Counter.builder("loyalty.user.promoted")
                .description("Total PENDING LoyaltyUsers flipped to ACTIVE by the registration webhook")
                .register(registry);
        // Volume counters — increment by the points amount, not 1. Pairs with
        // loyalty.transaction.posted (which counts events). rate() over points
        // earned answers "are we awarding points faster than usual?" — a sudden
        // 10x spike on points.earned with flat .posted means the rules engine
        // is mis-evaluating multipliers.
        this.pointsEarned = Counter.builder("loyalty.points.earned")
                .description("Sum of points credited to customer wallets (PURCHASE/QR_PAY rules)")
                .baseUnit("points")
                .register(registry);
        this.pointsRedeemed = Counter.builder("loyalty.points.redeemed")
                .description("Sum of points debited from customer wallets (REDEMPTION)")
                .baseUnit("points")
                .register(registry);
        // Breakage: points released by expiry. A material financial figure
        // (expired points = released liability) and a churn signal.
        this.pointsExpired = Counter.builder("loyalty.points.expired")
                .description("Sum of points released by expiry (breakage)")
                .baseUnit("points")
                .register(registry);
        // Integrity signal: wallets whose cached balance drifted from the
        // ledger (the source of truth). The invariant is zero drift, so ANY
        // increase is page-worthy — alert on increase(loyalty_reconciliation_drift_total[2d]) > 0.
        // If auto-fix is off, the same stuck wallet re-counts each daily run,
        // which is the intended "persistent unrepaired drift" escalation.
        this.reconciliationDrift = Counter.builder("loyalty.reconciliation.drift")
                .description("Wallets found with balance != sum(ledger delta) by the daily reconciliation job")
                .baseUnit("wallets")
                .register(registry);
        this.reconciliationRepaired = Counter.builder("loyalty.reconciliation.repaired")
                .description("Drifting wallets whose balance was rebuilt from the ledger (auto-fix enabled)")
                .baseUnit("wallets")
                .register(registry);
        // Percentile histogram lets dashboards graph p50/p95/p99 for the
        // single most performance-sensitive call in the service.
        this.redemptionLatency = Timer.builder("loyalty.voucher.redeem.latency")
                .description("End-to-end voucher redemption latency")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
        // Registered at 0 for both tables so the series exists before the first
        // purge deletes anything: increase() cannot see a series' first sample.
        retentionPurged(TABLE_QR_TOKENS);
        retentionPurged(TABLE_REFRESH_TOKENS);
        retentionPurged(TABLE_SUPPORT_ACTIVITY);
        retentionPurged(TABLE_SUPPORT_MESSAGE);
        retentionPurged(TABLE_VOUCHER_PURCHASE_ORDERS);
        for (String kind : CONFIG_LIMIT_KINDS) {
            configLimit(kind);
        }
        for (String sweep : SWEEPS) {
            for (String outcome : SWEEP_OUTCOMES) {
                sweepPages(sweep, outcome);
            }
        }
        for (String outcome : List.of(TILL_LOOKUP_FOUND, TILL_LOOKUP_NONE)) {
            tillBalanceLookup(outcome);
        }
        for (String outcome : List.of(POS_REVERSAL_ALLOWED, POS_REVERSAL_NOT_OWN, POS_REVERSAL_TOO_OLD)) {
            posKeyReversal(outcome);
        }
        for (String outcome : PARTNER_RECONCILIATION_OUTCOMES) {
            partnerReconciliation(outcome);
        }
        for (String outcome : PRESENCE_CODE_OUTCOMES) {
            presenceCode(outcome);
        }
        for (String endpoint : TILL_PHONE_FORM_ENDPOINTS) {
            for (String outcome : List.of(PHONE_FORM_ALLOWED, PHONE_FORM_REFUSED)) {
                tillPhoneForm(endpoint, outcome);
            }
        }
        for (String outcome : LIMIT_OUTCOMES) {
            for (String check : ISSUANCE_LIMIT_CHECKS) {
                issuanceLimit(check, outcome);
            }
            for (String check : TRANSFER_VALUE_LIMIT_CHECKS) {
                transferValueLimit(check, outcome);
            }
        }
        // Registered at 0 (2026-12-18) so the alerts the ticketing repo adds on
        // them see the first lock / reuse: increase() cannot see a series' first
        // sample. These used to appear only on their first increment.
        for (String outcome : VOUCHER_GUARD_OUTCOMES) {
            for (String kind : VOUCHER_GUARD_KINDS) {
                voucherGuard(outcome, kind);
            }
        }
        for (String reason : SESSION_REJECTED_REASONS) {
            sessionRejected(reason);
        }
        // Registered at 0, so increase() sees the first hold (V82).
        phoneHold(PHONE_HOLD_PLACED, PHONE_HOLD_AUTOMATIC);
        phoneHold(PHONE_HOLD_PLACED, PHONE_HOLD_MANUAL);
        phoneHold(PHONE_HOLD_LIFTED, PHONE_HOLD_MANUAL);
    }

    // ---- outage risks (2026-12-17) ----

    public static final String CONFIG_LIMIT_RULE = "rule";
    public static final String CONFIG_LIMIT_CAMPAIGN = "campaign";
    public static final String CONFIG_LIMIT_MERCHANT = "merchant";
    public static final List<String> CONFIG_LIMIT_KINDS =
            List.of(CONFIG_LIMIT_RULE, CONFIG_LIMIT_CAMPAIGN, CONFIG_LIMIT_MERCHANT);

    private Counter configLimit(String kind) {
        return Counter.builder("loyalty.config.limit")
                .description("Creates refused because the scope already holds the most active rules, "
                        + "campaigns or merchants allowed")
                .tag("kind", kind)
                .register(registry);
    }

    /** A rule, campaign or merchant create refused at its cap (409). */
    public void incConfigLimitRefused(String kind) {
        configLimit(kind).increment();
    }

    public static final String SWEEP_VOUCHER_EXPIRY = "voucher_expiry";
    public static final String SWEEP_PENDING_HEAL = "pending_heal";
    public static final String SWEEP_PENDING_AGE_OUT = "pending_age_out";
    public static final List<String> SWEEPS = List.of(SWEEP_VOUCHER_EXPIRY, SWEEP_PENDING_HEAL, SWEEP_PENDING_AGE_OUT);
    /** A page committed. */
    public static final String SWEEP_PAGE_DONE = "done";
    /** A page whose transaction failed (rolled back; its rows are tried on the next run). */
    public static final String SWEEP_PAGE_FAILED = "failed";
    /** A run that stopped at sweep-max-pages with rows left (the rest goes on the next run). */
    public static final String SWEEP_CAPPED = "capped";
    public static final List<String> SWEEP_OUTCOMES = List.of(SWEEP_PAGE_DONE, SWEEP_PAGE_FAILED, SWEEP_CAPPED);

    private Counter sweepPages(String sweep, String outcome) {
        return Counter.builder("loyalty.sweep.pages")
                .description("Pages of the paged expiry sweeps: committed, failed, or a run stopped at its page cap")
                .tag("sweep", sweep)
                .tag("outcome", outcome)
                .register(registry);
    }

    public void incSweep(String sweep, String outcome) {
        sweepPages(sweep, outcome).increment();
    }

    // ---- issuance and transfer value limits, watch mode first (2026-12-16) ----

    /** {@code outcome} of a limit crossed in WATCH mode: counted, nothing refused. */
    public static final String LIMIT_WOULD_REFUSE = "would_refuse";
    /** {@code outcome} of a limit crossed in ENFORCE mode: the request was refused. */
    public static final String LIMIT_REFUSED = "refused";
    public static final List<String> LIMIT_OUTCOMES = List.of(LIMIT_WOULD_REFUSE, LIMIT_REFUSED);

    /** Every {@code check} of {@code loyalty.issuance.limit} ({@code IssuanceGuard}), registered at 0. */
    public static final List<String> ISSUANCE_LIMIT_CHECKS = List.of("type", "sale_ceiling", "points_ceiling",
            "rate_ceiling", "poster_budget", "shop_budget", "merchant_budget");

    /** Every {@code check} of {@code loyalty.transfer.value_limit} ({@code TransferService}), registered at 0. */
    public static final List<String> TRANSFER_VALUE_LIMIT_CHECKS = List.of("per_transfer", "per_window");

    private Counter issuanceLimit(String check, String outcome) {
        return Counter.builder("loyalty.issuance.limit")
                .description("Earns (and QR, rule and campaign set-ups) that crossed an issuance limit, by check; "
                        + "would_refuse in watch mode, refused when the host enforces it")
                .tag("check", check)
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * An issuance limit was crossed. {@code would_refuse} while the check runs in
     * watch mode (the earn went on): the count tells the owner what enforcing it
     * would refuse. {@code refused} once a host enforces it.
     */
    public void incIssuanceLimit(String check, String outcome) {
        issuanceLimit(check, outcome).increment();
    }

    private Counter transferValueLimit(String check, String outcome) {
        return Counter.builder("loyalty.transfer.value_limit")
                .description("Points transfers that crossed a value limit, by check; would_refuse in watch mode, "
                        + "refused when the host enforces it")
                .tag("check", check)
                .tag("outcome", outcome)
                .register(registry);
    }

    /** A transfer value limit was crossed: {@code would_refuse} in watch mode, {@code refused} when enforced. */
    public void incTransferValueLimit(String check, String outcome) {
        transferValueLimit(check, outcome).increment();
    }

    public static final String PHONE_HOLD_PLACED = "placed";
    public static final String PHONE_HOLD_LIFTED = "lifted";
    public static final String PHONE_HOLD_AUTOMATIC = "automatic";
    public static final String PHONE_HOLD_MANUAL = "manual";

    private Counter phoneHold(String action, String kind) {
        return Counter.builder("loyalty.phone_hold")
                .description("Fraud holds placed on or lifted from a phone (V82): automatic = the "
                        + "velocity rule, manual = support or a SUPER_ADMIN")
                .tag("action", action)
                .tag("kind", kind)
                .register(registry);
    }

    /** A hold placed on, or lifted from, a phone. A lift is always manual. */
    public void incPhoneHold(String action, String kind) {
        phoneHold(action, kind).increment();
    }

    // ---- customer presence codes (2026-12-09) ----------------------------

    public static final String PRESENCE_ISSUED = "issued";
    public static final String PRESENCE_LOOKED_UP = "looked_up";
    public static final String PRESENCE_SPENT = "spent";
    public static final String PRESENCE_REPLAYED = "replayed";
    public static final String PRESENCE_REFUSED = "refused";
    public static final String PRESENCE_LOCKED = "locked";
    public static final String PRESENCE_UNAVAILABLE = "unavailable";

    /** Every outcome of {@code loyalty.presence.code}, registered at 0. */
    public static final List<String> PRESENCE_CODE_OUTCOMES = List.of(PRESENCE_ISSUED, PRESENCE_LOOKED_UP,
            PRESENCE_SPENT, PRESENCE_REPLAYED, PRESENCE_REFUSED, PRESENCE_LOCKED, PRESENCE_UNAVAILABLE);

    private Counter presenceCode(String outcome) {
        return Counter.builder("loyalty.presence.code")
                .description("Customer presence codes: issued in the Super app, used at a till, refused")
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * A customer presence code event: {@code issued} (Super app), {@code looked_up}
     * (a till's balance lookup), {@code spent} (a burn or checkout), {@code replayed}
     * (the same till retrying a spent code with the same reference), {@code refused}
     * (wrong, expired, used or another till's), {@code locked} (the wrong-code
     * lockout refused the till), {@code unavailable} (Redis could not answer).
     */
    public void incPresenceCode(String outcome) {
        presenceCode(outcome).increment();
    }

    public static final String PHONE_FORM_ALLOWED = "allowed";
    public static final String PHONE_FORM_REFUSED = "refused";
    public static final String TILL_BALANCE_LOOKUP = "balance_lookup";
    public static final String TILL_GUEST_CHECKOUT = "guest_checkout";
    public static final String TILL_REDEEM = "redeem";
    public static final List<String> TILL_PHONE_FORM_ENDPOINTS =
            List.of(TILL_BALANCE_LOOKUP, TILL_GUEST_CHECKOUT, TILL_REDEEM);

    private Counter tillPhoneForm(String endpoint, String outcome) {
        return Counter.builder("loyalty.till.phone_form")
                .description("Till requests naming the customer by phone (or account id) instead of a "
                        + "presence code, by endpoint; refused once LOYALTY_TILL_REQUIRE_PRESENCE is on")
                .tag("endpoint", endpoint)
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * A till naming the customer without a presence code. While the switch is off,
     * {@code allowed} is the count of integrations still on the phone form: the v3.0
     * cut-over is safe when it reads 0.
     */
    public void incTillPhoneForm(String endpoint, String outcome) {
        tillPhoneForm(endpoint, outcome).increment();
    }

    public static final String TILL_LOOKUP_FOUND = "found";
    public static final String TILL_LOOKUP_NONE = "none";

    private Counter tillBalanceLookup(String outcome) {
        return Counter.builder("loyalty.till.balance_lookup")
                .description("Till balance lookups, by whether the phone has an account at the brand")
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * A till's balance lookup ({@code POST /loyalty/shops/{shopId}/balance-lookup}).
     * {@code none} is a phone with no account at the brand: a run of them from
     * one till is someone working through numbers.
     */
    public void incTillBalanceLookup(String outcome) {
        tillBalanceLookup(outcome).increment();
    }

    public static final String POS_REVERSAL_ALLOWED = "allowed";
    public static final String POS_REVERSAL_NOT_OWN = "not_own";
    public static final String POS_REVERSAL_TOO_OLD = "too_old";

    private Counter posKeyReversal(String outcome) {
        return Counter.builder("loyalty.till.pos_key_reversal")
                .description("Reversals asked for by a POS API key, by outcome")
                .tag("outcome", outcome)
                .register(registry);
    }

    /** A reversal a POS API key asked for: allowed, or refused as not its own / too old. */
    public void incPosKeyReversal(String outcome) {
        posKeyReversal(outcome).increment();
    }

    private Counter retentionPurged(String table) {
        return Counter.builder("loyalty.retention.purged")
                .description("Rows deleted by the retention purges, by table")
                .baseUnit("rows")
                .tag("table", table)
                .register(registry);
    }

    /**
     * Rows a retention purge ({@code TokenRetentionPurgeJob},
     * {@code SupportRetentionPurgeJob}) deleted from {@code table}. A flat line on a busy cell after the first weeks means the
     * job stopped running; a run's own counts are in its log line.
     */
    public void incRetentionPurged(String table, long rows) {
        if (rows > 0) {
            retentionPurged(table).increment(rows);
        }
    }

    public void incVouchersIssued() {
        vouchersIssued.increment();
    }

    public void incVouchersIssued(long count) {
        if (count > 0) vouchersIssued.increment(count);
    }

    public void incVouchersRedeemed() {
        vouchersRedeemed.increment();
    }

    public void incPendingPromoted(int count) {
        if (count > 0) pendingPromoted.increment(count);
    }

    /**
     * Counter for transactions grouped by type. We resolve the meter lazily
     * (one tag value per TransactionType) so callers don't need to know which
     * tag values exist; new types added later are surfaced automatically.
     */
    public void incTransactionPosted(String type) {
        Counter.builder("loyalty.transaction.posted")
                .description("Transactions posted to the ledger, grouped by type")
                .tag("type", type)
                .register(registry)
                .increment();
    }

    /**
     * Phones registered (their owner proved they hold the number), tagged by
     * which proof did it — TICKETING_OTP / PARTNER_ASSERTION / PARTNER_KEY.
     *
     * <p>Worth alerting on: a sustained rise in
     * {@code loyalty_phone_registered_total{source="PARTNER_ASSERTION"}} well
     * above the app's real signup + login rate is what a leaked signing key
     * looks like from here.
     */
    public void incPhoneRegistered(String source) {
        Counter.builder("loyalty.phone.registered")
                .description("Phones recorded as registered, grouped by the proof that registered them")
                .tag("source", source)
                .register(registry)
                .increment();
    }

    /**
     * Rejections at the partner registration endpoint, grouped by reason
     * (bad_key, bad_assertion, unconfigured, bad_phone). Brute-force attempts
     * against the shared key show up here before they show up anywhere else.
     */
    public void incPartnerRegistrationRejected(String reason) {
        Counter.builder("loyalty.partner.registration.rejected")
                .description("Partner registration calls rejected, grouped by reason")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /**
     * Calls refused at the {@code /loyalty/public/**} api-key gate, grouped by
     * reason — {@code missing_key} and {@code bad_key}.
     *
     * <p>Both are ordinary in small numbers: a stale key in someone's app build,
     * or a scanner finding the path. A sustained run of {@code bad_key} from real
     * traffic means the app is shipping a key we have since rotated.
     *
     * <p><b>No meter exists for the ungated state</b>, and its absence is not an
     * oversight: the gate is opt-in, so a cell with no key configured never
     * enters the filter at all. "Is this surface gated" is answered by the
     * boot line from {@code PublicTestProvisioningCheck}, not from here — a
     * per-call counter for it would only ever measure ordinary traffic.
     */
    public void incPublicTestRejected(String reason) {
        Counter.builder("loyalty.public.test.rejected")
                .description("Public test endpoint calls refused at the api-key gate, grouped by reason")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /**
     * A client sent {@code status=DELIVERED} to a voucher endpoint — the status
     * V48 merged into ISSUED. {@link VoucherStatusConverter} answers it as
     * ISSUED rather than 400ing, and counts it here.
     *
     * <p>This meter exists to be watched to ZERO. While it increments, some
     * client — today the operator console's old DELIVERED filter tab — is still
     * asking for the retired status. Once it flatlines in production, the
     * converter and this counter can both be deleted.
     */
    public void incLegacyVoucherStatusAlias() {
        Counter.builder("loyalty.voucher.status.legacy_alias")
                .description("Requests using the retired DELIVERED voucher status, served as ISSUED (V48)")
                .register(registry)
                .increment();
    }

    /**
     * Backlog validate-sweep checks (V44), tagged by outcome — {@code customer}
     * (registered), {@code not_customer} (left PENDING to age out normally),
     * {@code unavailable} (run aborted; upstream could not answer).
     *
     * <p>Worth watching after any config change: a sustained run of
     * {@code not_customer} across every phone checked is what a wrong
     * validate-path looks like from here (the client maps an http_404 there).
     */
    public void incBacklogValidateChecked(String outcome) {
        Counter.builder("loyalty.registration.backlog.checked")
                .description("InnBucks backlog validate-sweep checks, grouped by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * On-demand eligibility checks at the spend gate, tagged by outcome —
     * {@code customer} (confirmed, promoted on the spot), {@code not_customer},
     * {@code unavailable} (upstream could not answer), {@code cooldown}
     * (throttled — another attempt for this phone holds the window),
     * {@code no_throttle} (skipped: no Redis to throttle with) and
     * {@code error}.
     *
     * <p>Deliberately a SEPARATE meter from the sweeper's
     * {@code loyalty.registration.backlog.checked} above: mixing them would let
     * the scheduled backfill's volume drown out this path, and the two answer
     * different questions. A steady stream of {@code customer} here means
     * customers are reaching us with nothing having registered them first —
     * the normal state when no client fires the registration call, which is
     * exactly what this check exists to make survivable.
     * {@code no_throttle} is a deployment fault: the check is silently off.
     */
    public void incOnDemandEligibilityChecked(String outcome) {
        Counter.builder("loyalty.registration.ondemand.checked")
                .description("On-demand InnBucks eligibility checks at the spend gate, grouped by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * Loyalty session lifecycle events (V43), tagged by outcome — {@code started}
     * (a refresh chain opened), {@code refreshed} (a rotation), {@code signed_out},
     * {@code revoked}.
     *
     * <p>{@code refreshed} is the load-bearing one for capacity: it is the
     * number of SMS OTPs the refresh path SAVED, since every refresh is a
     * re-proof that did not have to happen.
     */
    public void incLoyaltySession(String outcome) {
        Counter.builder("loyalty.session.event")
                .description("Loyalty session lifecycle events, grouped by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * Customer-support messages by kind (CUSTOM / VOUCHER_RESEND) and outcome
     * (SENT / FAILED). A rising FAILED share is a gateway problem an agent will
     * report as "the customer never got it"; every attempt is also a row in
     * {@code support_message}.
     */
    public void incSupportMessage(String kind, String outcome) {
        Counter.builder("loyalty.support.message")
                .description("Support-initiated customer messages, by kind and outcome")
                .tag("kind", kind)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    /**
     * Refused refresh attempts, grouped by reason (unknown, revoked, expired,
     * registration_revoked, reuse_detected).
     *
     * <p><b>Alert on {@code reuse_detected}.</b> It means two parties presented
     * credentials from one chain — a stolen refresh token being used alongside
     * the customer's own device. It should be zero; anything above a trickle is
     * an incident, not noise. The others are ordinary lapsed sessions.
     */
    public void incLoyaltySessionRejected(String reason) {
        sessionRejected(reason).increment();
    }

    /** Every {@code reason} {@code LoyaltySessionService} counts, registered at 0. */
    public static final List<String> SESSION_REJECTED_REASONS =
            List.of("unknown", "expired", "revoked", "registration_revoked", "reuse_detected");

    private Counter sessionRejected(String reason) {
        return Counter.builder("loyalty.session.rejected")
                .description("Loyalty session refresh attempts refused, grouped by reason")
                .tag("reason", reason)
                .register(registry);
    }

    /**
     * Counter for fraud rejections grouped by reason. Spike alerts on this
     * (e.g. rate(loyalty_fraud_rejected_total{reason="BAD_SIGNATURE"}[5m]) > 1)
     * are the cheapest possible early-warning for attacks.
     */
    public void incFraudRejected(String reason) {
        Counter.builder("loyalty.fraud.rejected")
                .description("Fraud attempts rejected, grouped by reason")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /**
     * Voucher redeem lockout ({@code VoucherGuessGuard}). {@code kind} is the
     * identity type the caller was keyed on — {@code phone} (customer),
     * {@code staff} (till / admin account) or {@code user} (a customer token with
     * no phone claim) — never the identity itself.
     *
     * <ul>
     *   <li>{@code failures} — misses counted toward a lock.</li>
     *   <li>{@code locked} — locks set. Any {@code kind=staff} lock is worth a
     *   look (a till being used to guess, or a cashier fighting a bad code); a
     *   burst across many identities is a campaign.</li>
     *   <li>{@code refused} — 429s served to a locked caller.</li>
     *   <li>{@code degraded{op,cause}} — Redis absent ({@code no_redis}) or
     *   failing ({@code error}), the in-memory fallback
     *   answered. Sustained non-zero means locks are per-replica and are lost on
     *   restart until Redis is back.</li>
     *   <li>{@code unkeyed} — a caller with no identity to key on, so nothing was
     *   counted. Should stay at zero: every role allowed to redeem carries one.</li>
     * </ul>
     */
    public void incVoucherGuard(String outcome, String kind) {
        voucherGuard(outcome, kind).increment();
    }

    /** Outcomes of {@code loyalty.voucher.guard.<outcome>}, registered at 0 per kind. */
    public static final List<String> VOUCHER_GUARD_OUTCOMES = List.of("failures", "locked", "refused");
    /** {@code kind} values {@code VoucherGuessGuard.Identity} carries. */
    public static final List<String> VOUCHER_GUARD_KINDS = List.of("phone", "staff", "user");

    private Counter voucherGuard(String outcome, String kind) {
        return Counter.builder("loyalty.voucher.guard." + outcome)
                .description("Voucher redeem lockout: " + outcome)
                .tag("kind", kind)
                .register(registry);
    }

    public void incVoucherGuardDegraded(String op, String cause) {
        Counter.builder("loyalty.voucher.guard.degraded")
                .description("Voucher redeem lockout answered from the in-memory fallback")
                .tag("op", op)
                .tag("cause", cause)
                .register(registry)
                .increment();
    }

    public void incVoucherGuardUnkeyed() {
        Counter.builder("loyalty.voucher.guard.unkeyed")
                .description("Voucher redeem attempts with no caller identity to key the lockout on")
                .register(registry)
                .increment();
    }

    /** Wraps a redemption call so the latency series captures real end-to-end. */
    public Timer redemptionLatency() {
        return redemptionLatency;
    }

    public void addPointsEarned(BigDecimal amount) {
        if (amount != null && amount.signum() > 0) pointsEarned.increment(amount.doubleValue());
    }

    public void addPointsRedeemed(BigDecimal amount) {
        if (amount != null && amount.signum() > 0) pointsRedeemed.increment(amount.doubleValue());
    }

    public void addPointsExpired(BigDecimal amount) {
        if (amount != null && amount.signum() > 0) pointsExpired.increment(amount.doubleValue());
    }

    /** Records that {@code count} wallets were found drifting in a reconciliation run. */
    public void incReconciliationDrift(long count) {
        if (count > 0) reconciliationDrift.increment(count);
    }

    /** Records that {@code count} drifting wallets were rebuilt from the ledger. */
    public void incReconciliationRepaired(long count) {
        if (count > 0) reconciliationRepaired.increment(count);
    }

    /**
     * Counter for shop checkouts (the payment-service entrypoint that wires
     * loyalty into a real POS payment). Tags so dashboards can split by:
     *   - outcome={success, rejected}
     *   - mode={cash, points, mixed}
     * Rejected checkouts also call {@link #incShopCheckoutRejected(String)} so
     * the failure reason gets its own series.
     */
    public void incShopCheckout(String outcome, String mode) {
        Counter.builder("loyalty.shop_checkout")
                .description("Shop checkouts handled by loyalty-service, by outcome and payment mode")
                .tag("outcome", outcome)
                .tag("mode", mode)
                .register(registry)
                .increment();
    }

    public void incShopCheckoutRejected(String reason) {
        Counter.builder("loyalty.shop_checkout.rejected")
                .description("Shop checkouts rejected by loyalty-service, grouped by reason code")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /**
     * Partner API (V62). {@code loyalty.partner.rejected{reason}} counts requests
     * refused authentication; the caller only ever sees one opaque 401, so this
     * is where the reason lives. A sustained {@code bad_signature} or {@code ip}
     * from production traffic is worth a look.
     */
    public void incPartnerRejected(String reason) {
        Counter.builder("loyalty.partner.rejected")
                .description("Partner API requests refused authentication, by reason")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /** {@code loyalty.partner.request{op,outcome}}: every authenticated partner call. */
    public void incPartnerRequest(String op, String outcome) {
        Counter.builder("loyalty.partner.request")
                .description("Partner API calls by operation and outcome")
                .tag("op", op)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    // ------------------------------------------------- partner holding reconciliation

    /** {@code outcome} tag values of {@code loyalty.partner.reconciliation.runs}. */
    public static final List<String> PARTNER_RECONCILIATION_OUTCOMES =
            List.of("balanced", "ledger_mismatch", "bank_mismatch", "failed");

    /** Strong references to the gauges' values, so a registered gauge is never collected. */
    private final Map<String, AtomicReference<Double>> partnerHoldingGauges = new ConcurrentHashMap<>();

    private Counter partnerReconciliation(String outcome) {
        return Counter.builder("loyalty.partner.reconciliation.runs")
                .description("Partner holding reconciliation runs, by their worst outcome across currencies")
                .tag("outcome", outcome)
                .register(registry);
    }

    /**
     * One partner holding reconciliation finished. Registered at 0 for every
     * outcome, so {@code increase()} sees the first mismatch; alert on any
     * {@code ledger_mismatch} or {@code failed}.
     */
    public void incPartnerReconciliation(String outcome) {
        partnerReconciliation(outcome).increment();
    }

    /**
     * Sets a partner holding gauge ({@code loyalty.partner.holding.*} and
     * {@code loyalty.partner.reconciliation.*}), registering it the first time a
     * run reports it. Registered lazily on purpose: a cell with the partner API
     * off never runs the reconciliation, and a gauge sitting at 0 there would
     * read as "balanced" or, for the last-run time, set off a staleness alert.
     *
     * @param tags alternating tag names and values, e.g. {@code "currency", "USD"}
     */
    public void setPartnerHoldingGauge(String name, String description, double value, String... tags) {
        String key = name + "|" + String.join("|", tags);
        partnerHoldingGauges.computeIfAbsent(key, k -> {
            AtomicReference<Double> holder = new AtomicReference<>(value);
            Gauge.builder(name, holder, AtomicReference::get)
                    .description(description)
                    .tags(tags)
                    .register(registry);
            return holder;
        }).set(value);
    }
}

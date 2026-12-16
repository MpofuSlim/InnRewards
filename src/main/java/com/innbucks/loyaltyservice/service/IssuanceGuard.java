package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.IssuanceProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The ceilings and budgets on points ISSUANCE (2026-12-16). Bots abuse loyalty
 * programmes, and an earn had no value ceiling: an amount up to 10^12, any
 * transaction type (a TRANSFER-typed earn escapes the V16 reference index and
 * can never be reversed), rule and campaign multipliers stacking to about 10^7
 * points per USD, and nothing bounding what one poster, shop or merchant issued
 * in a day.
 *
 * <p><b>Where it runs.</b> {@link #check} is called from ONE place,
 * {@code TransactionService.post}, right after the rules engine has priced the
 * earn and before the earn's row or any wallet is written. Every path that
 * issues points goes through that method: {@code POST /loyalty/transactions},
 * the till's guest checkout, a merchant QR's consume, the ticketing S2S earn
 * (and the internal shop checkout, which never earns). A refusal therefore writes
 * nothing: the throw rolls back the earn's transaction, a PENDING account it
 * created included. {@link #checkEarnType} is the type check alone, for a write
 * that sets an earn up: a merchant QR's issue, a rule, a campaign.
 *
 * <p><b>Watch mode first</b> (owner decision, 2026-12-16): every check has its
 * own {@link LimitMode}, {@code watch} by default. Watch counts what enforcing
 * would refuse ({@code loyalty.issuance.limit{check,outcome=would_refuse}}),
 * warns at most once an hour per check and subject, and lets the earn through
 * exactly as before. Partners (POS guide v2.6, the partner voucher API) see no
 * change until a host enforces a check with a guide update.
 *
 * <p><b>Rules not to break.</b> Refuse before any write. Never decide on a
 * request field the caller can set beyond what the earn really is: the type, the
 * USD value, the points and the rate are the rules engine's; the poster is the
 * token's, never the body's. The budgets are a SOFT tripwire: summed with no
 * lock, so earns landing at the same moment can each see room and the total can
 * overshoot by what they issue together. A lock per poster, shop and merchant on
 * every earn would serialise a merchant's tills for a check that only has to
 * notice a bot, not stop it at the exact point.
 */
@Component
@Slf4j
public class IssuanceGuard {

    /**
     * The types an earn may never be: a transfer moves points that already
     * exist, a redemption spends them, an adjustment has its own capped path.
     * None is produced on an earn path by this service (the till checkout and
     * the ticketing earn are PURCHASE / CARD_PAYMENT; a merchant QR is QR_PAY or
     * PURCHASE); only a caller's own {@code type} could name one. The same set
     * decides what the budgets count as issued.
     */
    public static final Set<TransactionType> NON_EARNING_TYPES = Collections.unmodifiableSet(
            EnumSet.of(TransactionType.TRANSFER, TransactionType.REDEMPTION, TransactionType.ADJUSTMENT));

    /** {@link #NON_EARNING_TYPES} as the strings the budget queries bind. */
    public static final List<String> NON_EARNING_TYPE_NAMES =
            NON_EARNING_TYPES.stream().map(Enum::name).sorted().toList();

    public static final String CHECK_TYPE = "type";
    public static final String CHECK_SALE_CEILING = "sale_ceiling";
    public static final String CHECK_POINTS_CEILING = "points_ceiling";
    public static final String CHECK_RATE_CEILING = "rate_ceiling";
    public static final String CHECK_POSTER_BUDGET = "poster_budget";
    public static final String CHECK_SHOP_BUDGET = "shop_budget";
    public static final String CHECK_MERCHANT_BUDGET = "merchant_budget";

    public static final String EARN_TYPE_NOT_ALLOWED = "EARN_TYPE_NOT_ALLOWED";
    public static final String EARN_TYPE_NOT_ALLOWED_MESSAGE = "This transaction type can't earn points.";
    public static final String SALE_AMOUNT_TOO_LARGE = "SALE_AMOUNT_TOO_LARGE";
    public static final String SALE_AMOUNT_TOO_LARGE_MESSAGE =
            "This sale is above the largest amount that can earn points.";
    public static final String EARN_TOO_LARGE = "EARN_TOO_LARGE";
    public static final String EARN_TOO_LARGE_MESSAGE = "This sale earns more points than one sale may.";
    public static final String EARN_RATE_TOO_HIGH = "EARN_RATE_TOO_HIGH";
    public static final String EARN_RATE_TOO_HIGH_MESSAGE =
            "The points rate for this sale is above the allowed maximum.";
    public static final String ISSUANCE_LIMIT_REACHED = "ISSUANCE_LIMIT_REACHED";
    /** One message for the three budgets: the metric and the log say which one. */
    public static final String ISSUANCE_LIMIT_REACHED_MESSAGE =
            "This shop has issued the most points allowed for now. Please try again later.";

    /**
     * One earn, as the rules engine priced it.
     *
     * @param posterId      the token's userId ({@code postedBy}), null for the S2S paths
     * @param shopId        the outlet the earn is attributed to, null when none
     * @param baseAmount    the sale's USD (base) value, after the FX conversion
     * @param points        the points the earn would credit
     * @param effectiveRate points per USD the earn was priced at, null when no rate applied
     */
    public record Earn(UUID tenantId, UUID merchantId, UUID shopId, UUID posterId, TransactionType type,
                       BigDecimal baseAmount, BigDecimal points, BigDecimal effectiveRate) {}

    private final IssuanceProperties props;
    private final LoyaltyTransactionRepository transactions;
    private final LimitBreaches breaches;
    private final Clock clock;

    @Autowired
    public IssuanceGuard(IssuanceProperties props, LoyaltyTransactionRepository transactions,
                         LoyaltyMetrics metrics) {
        this(props, transactions, metrics, Clock.systemUTC());
    }

    IssuanceGuard(IssuanceProperties props, LoyaltyTransactionRepository transactions,
                  LoyaltyMetrics metrics, Clock clock) {
        this.props = props;
        this.transactions = transactions;
        this.clock = clock;
        this.breaches = new LimitBreaches(log, "Issuance limit",
                metrics == null ? null : metrics::incIssuanceLimit, clock);
    }

    /**
     * Every check OFF: checks nothing, reads nothing, counts nothing. What a
     * service built by hand in a unit test runs with; the application always
     * injects the configured guard.
     */
    public static IssuanceGuard off() {
        return new IssuanceGuard(IssuanceProperties.allOff(), null, null, Clock.systemUTC());
    }

    /**
     * Checks one earn, in order: type, sale ceiling, points ceiling, rate
     * ceiling, then the poster, shop and merchant budgets. In watch mode every
     * crossing is counted and the earn goes on; under enforce the first enforced
     * crossing throws before anything is written.
     */
    public void check(Earn earn) {
        if (props.typeCheck().checks() && earn.type() != null && NON_EARNING_TYPES.contains(earn.type())) {
            breach(props.typeCheck(), CHECK_TYPE, actor(earn),
                    () -> where(earn) + " type=" + earn.type(),
                    () -> LoyaltyException.badRequest(EARN_TYPE_NOT_ALLOWED, EARN_TYPE_NOT_ALLOWED_MESSAGE));
        }
        if (props.saleCeilingCheck().checks() && earn.baseAmount() != null
                && earn.baseAmount().compareTo(props.maxSaleBaseAmount()) > 0) {
            breach(props.saleCeilingCheck(), CHECK_SALE_CEILING, actor(earn),
                    () -> where(earn) + " baseAmount=" + earn.baseAmount().toPlainString()
                            + " limit=" + props.maxSaleBaseAmount().toPlainString(),
                    () -> LoyaltyException.badRequest(SALE_AMOUNT_TOO_LARGE, SALE_AMOUNT_TOO_LARGE_MESSAGE));
        }
        if (props.pointsCeilingCheck().checks() && earn.points() != null
                && earn.points().compareTo(props.maxPointsPerEarn()) > 0) {
            breach(props.pointsCeilingCheck(), CHECK_POINTS_CEILING, actor(earn),
                    () -> where(earn) + " points=" + earn.points().toPlainString()
                            + " limit=" + props.maxPointsPerEarn().toPlainString(),
                    () -> LoyaltyException.badRequest(EARN_TOO_LARGE, EARN_TOO_LARGE_MESSAGE));
        }
        if (props.rateCeilingCheck().checks() && earn.effectiveRate() != null
                && earn.effectiveRate().compareTo(props.maxEffectiveRate()) > 0) {
            breach(props.rateCeilingCheck(), CHECK_RATE_CEILING, actor(earn),
                    () -> where(earn) + " effectiveRate=" + earn.effectiveRate().stripTrailingZeros().toPlainString()
                            + " limit=" + props.maxEffectiveRate().toPlainString(),
                    () -> LoyaltyException.badRequest(EARN_RATE_TOO_HIGH, EARN_RATE_TOO_HIGH_MESSAGE));
        }
        checkBudgets(earn);
    }

    /**
     * The budgets: what the poster, the shop and the merchant issued in the
     * rolling window, plus this earn. Runs no query when the check is OFF or the
     * earn issues nothing (a 0-point earn cannot be the one that goes over). A
     * null poster (S2S) or shop skips that sum. Soft: no lock (class javadoc).
     */
    private void checkBudgets(Earn earn) {
        LimitMode mode = props.budgetCheck();
        if (!mode.checks() || earn.points() == null || earn.points().signum() <= 0) {
            return;
        }
        Instant since = clock.instant().minus(props.window());
        if (earn.posterId() != null) {
            overBudget(mode, CHECK_POSTER_BUDGET, "poster " + earn.posterId(), earn, props.posterBudget(),
                    () -> transactions.sumIssuedByPosterSince(earn.posterId(), since, NON_EARNING_TYPE_NAMES));
        }
        if (earn.shopId() != null) {
            overBudget(mode, CHECK_SHOP_BUDGET, "shop " + earn.shopId(), earn, props.shopBudget(),
                    () -> transactions.sumIssuedAtShopSince(earn.tenantId(), earn.shopId(), since,
                            NON_EARNING_TYPE_NAMES));
        }
        if (earn.merchantId() != null) {
            overBudget(mode, CHECK_MERCHANT_BUDGET, "merchant " + earn.merchantId(), earn, props.merchantBudget(),
                    () -> transactions.sumIssuedByMerchantSince(earn.merchantId(), since, NON_EARNING_TYPE_NAMES));
        }
    }

    private void overBudget(LimitMode mode, String check, String subject, Earn earn, BigDecimal budget,
                            Supplier<BigDecimal> issuedInWindow) {
        BigDecimal already = issuedInWindow.get();
        BigDecimal issued = already == null ? BigDecimal.ZERO : already;
        BigDecimal projected = issued.add(earn.points());
        if (projected.compareTo(budget) > 0) {
            breach(mode, check, subject,
                    () -> where(earn) + " issuedInWindow=" + issued.stripTrailingZeros().toPlainString()
                            + " thisEarn=" + earn.points().stripTrailingZeros().toPlainString()
                            + " budget=" + budget.toPlainString() + " window=" + props.window(),
                    () -> new LoyaltyException(HttpStatus.TOO_MANY_REQUESTS, ISSUANCE_LIMIT_REACHED,
                            ISSUANCE_LIMIT_REACHED_MESSAGE));
        }
    }

    /**
     * The type check alone, for a write that SETS UP an earn of {@code type}:
     * a merchant QR's issue (its type is the earn its scan posts), a rule or a
     * campaign (its type is the earns it prices). Same mode, metric and refusal
     * as the earn's own type check; nothing is read.
     *
     * @param merchantId the merchant the set-up is for; null for a tenant-wide rule or campaign
     * @param site       what is being set up, for the log line ("merchant QR", "rule", "campaign")
     */
    public void checkEarnType(TransactionType type, UUID tenantId, UUID merchantId, String site) {
        if (!props.typeCheck().checks() || type == null || !NON_EARNING_TYPES.contains(type)) {
            return;
        }
        UUID poster = CallerDetails.currentUserId();
        String subject = poster != null ? "poster " + poster
                : merchantId != null ? "merchant " + merchantId : "tenant " + tenantId;
        breach(props.typeCheck(), CHECK_TYPE, subject,
                () -> site + " tenant=" + tenantId + " merchant=" + merchantId + " poster=" + poster
                        + " type=" + type,
                () -> LoyaltyException.badRequest(EARN_TYPE_NOT_ALLOWED, EARN_TYPE_NOT_ALLOWED_MESSAGE));
    }

    private void breach(LimitMode mode, String check, String subject, Supplier<String> detail,
                        Supplier<LoyaltyException> refusal) {
        if (breaches.breached(mode, check, subject, detail)) {
            throw refusal.get();
        }
    }

    /** Who to warn about for a per-earn check: the poster, else the shop, else the merchant. */
    private static String actor(Earn earn) {
        if (earn.posterId() != null) return "poster " + earn.posterId();
        if (earn.shopId() != null) return "shop " + earn.shopId();
        return "merchant " + earn.merchantId();
    }

    /** The ids every warning names. Ids only: never a phone, never a reference. */
    private static String where(Earn earn) {
        return "tenant=" + earn.tenantId() + " merchant=" + earn.merchantId() + " shop=" + earn.shopId()
                + " poster=" + earn.posterId();
    }

    /** The configuration in force; for the tests and the boot line. */
    IssuanceProperties properties() {
        return props;
    }
}

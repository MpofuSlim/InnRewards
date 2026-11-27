package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.FeeSchedule;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Resolves the fee schedule that actually applies to a merchant's vouchers.
 *
 * <p><b>InnBucks' own schedules come first (V67).</b> Fees are what a merchant
 * pays InnBucks, so InnBucks sets them ({@code /loyalty/fees/**},
 * {@code loyalty-fees:manage}). When InnBucks has set the merchant's own
 * schedule it applies; else its tenant's default; both sides come from that one
 * schedule. Only when InnBucks has set neither do the LEGACY levels below apply,
 * exactly as before V67 — {@link #resolve(Merchant, List, PlatformFeeBook, Instant)}:
 *
 * <ol>
 *   <li><b>Merchant-specific RULE fees</b> — the merchant's own override,
 *       managed on {@code /loyalty/rules};</li>
 *   <li><b>Merchant-record fees</b> — the explicit onboarding override
 *       (kept for back-compat). A record left at the onboarding default
 *       (FIXED 0/0) counts as "not configured", so an unconfigured merchant
 *       falls through to…</li>
 *   <li><b>Global RULE fees</b> — the tenant STANDARD every merchant
 *       inherits;</li>
 *   <li>FIXED 0 (no fee) when nothing is configured anywhere.</li>
 * </ol>
 *
 * <p>Issued and redeemed sides resolve independently, mirroring how they are
 * configured independently everywhere else. Rules considered are the
 * time-valid applicable rules for the merchant (merchant-specific first —
 * same ordering the earn path uses); fee lookups deliberately ride the same
 * list so "which config applies" has ONE definition in the codebase.
 *
 * <p>A merchant that wants explicitly ZERO fees while a global standard
 * exists sets a merchant-specific rule with {@code FIXED 0} — level 1 wins.
 *
 * <p>Pure/stateless like {@link MerchantFeeCalculator}, which still owns the
 * arithmetic.
 */
public final class EffectiveFees {

    /**
     * One successful voucher use, as fee pricing reads it (V61): when it
     * happened, the money it took off the bill, and whether it was the
     * voucher's first use. Built from {@code VoucherRedemptionRepository}'s
     * {@code usesBetween} projections.
     */
    public record RedemptionUse(Instant at, BigDecimal amount, boolean firstUse) {

        /** From a {@code [redeemedAt, amount, firstUse]} projection row, starting at {@code offset}. */
        public static RedemptionUse of(Object[] row, int offset) {
            Object at = row[offset];
            return new RedemptionUse(
                    at instanceof java.time.OffsetDateTime odt ? odt.toInstant() : (Instant) at,
                    (BigDecimal) row[offset + 1],
                    Boolean.TRUE.equals(row[offset + 2]));
        }
    }

    /** {@link #feeForRedemptionUse} for one recorded use. */
    public BigDecimal feeForRedemptionUse(RedemptionUse use) {
        return feeForRedemptionUse(use.amount(), use.firstUse());
    }

    /**
     * Where a side's fee came from. The first two are InnBucks' own schedules
     * (V67); the next three are the legacy levels a merchant could once write;
     * {@code NONE} is no fee configured anywhere.
     */
    public enum Source { MERCHANT_SCHEDULE, TENANT_SCHEDULE, MERCHANT_RULE, MERCHANT_RECORD, TENANT_RULE, NONE }

    /** One resolved side (issued or redeemed), and where it came from. */
    public record Side(Merchant.FeeType type, BigDecimal fixed, BigDecimal percentage, Source source) {
        static final Side NONE = new Side(Merchant.FeeType.FIXED, BigDecimal.ZERO, BigDecimal.ZERO, Source.NONE);
    }

    private final Side issued;
    private final Side redeemed;

    private EffectiveFees(Side issued, Side redeemed) {
        this.issued = issued;
        this.redeemed = redeemed;
    }

    /**
     * Resolve both sides for {@code merchant}: InnBucks' schedule for the
     * merchant, else its tenant's default (both sides from that one schedule),
     * else the legacy levels ({@link #resolve(Merchant, List, Instant)}).
     *
     * <p>Every pricing caller goes through here, with the book its own batched
     * read loaded, so the invoice, the estimates and the audit cannot disagree
     * about which fee applies.
     */
    public static EffectiveFees resolve(Merchant merchant, List<LoyaltyRule> applicableRules,
                                        PlatformFeeBook book, Instant now) {
        if (book != null) {
            java.util.Optional<FeeSchedule> own = book.merchantSchedule(merchant.getId());
            if (own.isPresent()) {
                return fromSchedule(own.get(), Source.MERCHANT_SCHEDULE);
            }
            java.util.Optional<FeeSchedule> tenantDefault = book.tenantSchedule(merchant.getTenantId());
            if (tenantDefault.isPresent()) {
                return fromSchedule(tenantDefault.get(), Source.TENANT_SCHEDULE);
            }
        }
        return resolve(merchant, applicableRules, now);
    }

    private static EffectiveFees fromSchedule(FeeSchedule s, Source source) {
        return new EffectiveFees(
                new Side(s.getFeeIssuedType(), s.getFeeIssuedFixed(), s.getFeeIssuedPercentage(), source),
                new Side(s.getFeeRedeemedType(), s.getFeeRedeemedFixed(), s.getFeeRedeemedPercentage(), source));
    }

    /**
     * The LEGACY resolution, used when InnBucks has set no schedule: both sides
     * from the applicable rules (merchant-specific ordered first, as
     * {@code findApplicable} returns) and the merchant record. Rules outside
     * their {@code startsAt}/{@code endsAt} window or inactive are ignored.
     */
    public static EffectiveFees resolve(Merchant merchant, List<LoyaltyRule> applicableRules, Instant now) {
        List<LoyaltyRule> timeValid = timeValidRules(applicableRules, now);
        return new EffectiveFees(
                resolveSide(timeValid, merchant, true),
                resolveSide(timeValid, merchant, false));
    }

    /**
     * In-memory equivalent of {@code LoyaltyRuleRepository.findApplicable}, for
     * callers that already hold every rule in the tenant — the reporting
     * fan-out builds a row per merchant, and re-querying per merchant would be
     * an N+1. Same predicate and same ordering as the query: active rules of
     * {@code type} owned by {@code merchantId} or global, merchant-specific
     * first, newest first.
     */
    public static List<LoyaltyRule> applicable(List<LoyaltyRule> tenantRules, UUID merchantId,
                                               TransactionType type) {
        if (tenantRules == null) {
            return List.of();
        }
        return tenantRules.stream()
                .filter(LoyaltyRule::isActive)
                .filter(r -> r.getTransactionType() == type)
                .filter(r -> r.getMerchantId() == null || r.getMerchantId().equals(merchantId))
                .sorted(Comparator
                        .comparingInt((LoyaltyRule r) -> r.getMerchantId() == null ? 1 : 0)
                        .thenComparing(LoyaltyRule::getCreatedAt,
                                Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    private static Side resolveSide(List<LoyaltyRule> rules, Merchant m, boolean issuedSide) {
        // 1. merchant-specific rule carrying this side.
        Side fromMerchantRule = firstRuleSide(rules, issuedSide, false);
        if (fromMerchantRule != null) {
            return fromMerchantRule;
        }
        // 2. explicit merchant-record config (anything beyond the FIXED-0/0
        //    onboarding default counts as explicit).
        Side record = issuedSide
                ? new Side(m.getFeeIssuedType(), m.getFeeIssuedFixed(), m.getFeeIssuedPercentage(),
                        Source.MERCHANT_RECORD)
                : new Side(m.getFeeRedeemedType(), m.getFeeRedeemedFixed(), m.getFeeRedeemedPercentage(),
                        Source.MERCHANT_RECORD);
        if (isConfigured(record)) {
            return record;
        }
        // 3. global rule — the tenant standard.
        Side fromGlobalRule = firstRuleSide(rules, issuedSide, true);
        if (fromGlobalRule != null) {
            return fromGlobalRule;
        }
        // 4. nothing anywhere: no fee.
        return Side.NONE;
    }

    private static Side firstRuleSide(List<LoyaltyRule> rules, boolean issuedSide, boolean global) {
        Source source = global ? Source.TENANT_RULE : Source.MERCHANT_RULE;
        return rules.stream()
                .filter(r -> global == (r.getMerchantId() == null))
                .map(r -> issuedSide
                        ? new Side(r.getFeeIssuedType(), r.getFeeIssuedFixed(), r.getFeeIssuedPercentage(), source)
                        : new Side(r.getFeeRedeemedType(), r.getFeeRedeemedFixed(), r.getFeeRedeemedPercentage(),
                                source))
                .filter(s -> s.type() != null)
                .findFirst().orElse(null);
    }

    private static boolean isConfigured(Side s) {
        if (s.type() == null) {
            return false;
        }
        boolean zeroFixed = s.fixed() == null || s.fixed().signum() == 0;
        boolean zeroPct = s.percentage() == null || s.percentage().signum() == 0;
        return !(s.type() == Merchant.FeeType.FIXED && zeroFixed && zeroPct);
    }

    /** The issue-side fee that applies, and where it came from. */
    public Side issued() {
        return issued;
    }

    /** The redeem-side fee that applies, and where it came from. */
    public Side redeemed() {
        return redeemed;
    }

    /**
     * True when issuing a voucher at this merchant bills nothing.
     *
     * <p>This is the one that must never happen by accident: issuing is the
     * event we actually charge for, so a merchant with a zero issue fee is a
     * merchant we are running for free. Redemption is allowed to be zero —
     * plenty of commercial arrangements only bill the issue side — so it has a
     * separate accessor and no guard.
     *
     * <p>A zero is a zero however it is expressed: an unconfigured side,
     * FIXED 0, or PERCENTAGE 0 all mean the same thing to the invoice.
     */
    public boolean issuesForFree() {
        return isZero(issued);
    }

    /** True when redeeming bills nothing. Reported by the audit, never refused. */
    public boolean redeemsForFree() {
        return isZero(redeemed);
    }

    private static boolean isZero(Side s) {
        if (s.type() == null) {
            return true;
        }
        boolean zeroFixed = s.fixed() == null || s.fixed().signum() == 0;
        boolean zeroPct = s.percentage() == null || s.percentage().signum() == 0;
        return switch (s.type()) {
            case FIXED -> zeroFixed;
            case PERCENTAGE -> zeroPct;
            case FIXED_PLUS_PERCENTAGE -> zeroFixed && zeroPct;
        };
    }

    /**
     * Voucher validity (days from issue until expiry) under the same two-tier
     * inheritance as the fees and the earning floor (V45): the first
     * time-valid MERCHANT rule that sets it wins, else the first time-valid
     * GLOBAL rule (the tenant standard), else {@code defaultDays} — the
     * platform's {@code loyalty.voucher.default-validity-days}.
     *
     * <p>Lives here, not in VoucherService, so "which rule level applies" has
     * ONE definition in the codebase — the same reason the fee sides resolve
     * here. Takes the PURCHASE applicable-rule list every other commercial
     * lookup rides.
     */
    public static int resolveVoucherValidityDays(List<LoyaltyRule> applicableRules,
                                                 Instant now, int defaultDays) {
        List<LoyaltyRule> timeValid = timeValidRules(applicableRules, now);
        Integer merchantLevel = firstValidity(timeValid, false);
        if (merchantLevel != null) {
            return merchantLevel;
        }
        Integer globalLevel = firstValidity(timeValid, true);
        return globalLevel != null ? globalLevel : defaultDays;
    }

    /**
     * The rules in force right now: active, started, not ended. ONE definition,
     * shared by the fee sides, the validity days and the voucher exclusions, so
     * they can never disagree about which rules apply.
     */
    private static List<LoyaltyRule> timeValidRules(List<LoyaltyRule> applicableRules, Instant now) {
        return applicableRules == null ? List.of() : applicableRules.stream()
                .filter(LoyaltyRule::isActive)
                .filter(r -> r.getStartsAt() == null || !now.isBefore(r.getStartsAt()))
                .filter(r -> r.getEndsAt() == null || !now.isAfter(r.getEndsAt()))
                .toList();
    }

    private static Integer firstValidity(List<LoyaltyRule> rules, boolean global) {
        return rules.stream()
                .filter(r -> global == (r.getMerchantId() == null))
                .map(LoyaltyRule::getVoucherValidityDays)
                .filter(v -> v != null && v > 0)
                .findFirst().orElse(null);
    }

    /**
     * The merchants where vouchers issued by this merchant must NOT be spent,
     * despite its brand being BRAND-scoped (V72). Same two-tier inheritance and
     * the same time-validity filter as {@link #resolveVoucherValidityDays}:
     * merchant rule -> tenant global rule -> none.
     *
     * <p>Resolved ONCE per issue and stamped onto the voucher, so editing the
     * list later never narrows a voucher already in a customer's hands. An
     * empty result — the usual case — means every merchant of the brand.
     *
     * <p>A merchant rule that sets an empty list is "no exclusions at this
     * level" and falls through to the global rule, exactly as a null
     * {@code voucherValidityDays} does. Overriding the brand's exclusions back
     * to none is not expressible, deliberately: an exclusion is the issuer
     * protecting its own liability, and nothing below it should be able to
     * switch that off silently.
     */
    public static List<UUID> resolveVoucherExclusions(List<LoyaltyRule> applicableRules, Instant now) {
        List<LoyaltyRule> timeValid = timeValidRules(applicableRules, now);
        List<UUID> merchantLevel = firstExclusions(timeValid, false);
        if (merchantLevel != null) {
            return merchantLevel;
        }
        List<UUID> globalLevel = firstExclusions(timeValid, true);
        return globalLevel != null ? globalLevel : List.of();
    }

    private static List<UUID> firstExclusions(List<LoyaltyRule> rules, boolean global) {
        return rules.stream()
                .filter(r -> global == (r.getMerchantId() == null))
                .map(LoyaltyRule::getVoucherExcludedMerchantIds)
                .filter(v -> v != null && !v.isEmpty())
                .map(v -> v.stream().filter(java.util.Objects::nonNull).distinct().toList())
                .filter(v -> !v.isEmpty())
                .findFirst().orElse(null);
    }

    public BigDecimal feeForIssued(Voucher v) {
        return feeForIssuedFaceValue(v.getValue());
    }

    public BigDecimal feeForRedeemed(Voucher v) {
        return feeForRedeemedFaceValue(v.getValue());
    }

    /**
     * {@link #feeForIssued} from the voucher's face value alone ({@code null} =
     * no face value, priced as zero exactly as a voucher with a null value is),
     * for callers that read {@code [merchantId, at, value]} projections instead
     * of loading every voucher of a period as an entity.
     */
    public BigDecimal feeForIssuedFaceValue(BigDecimal faceValue) {
        return MerchantFeeCalculator.compute(issued.type(), issued.fixed(), issued.percentage(), orZero(faceValue));
    }

    /** {@link #feeForRedeemed} from the face value alone — see {@link #feeForIssuedFaceValue}. */
    public BigDecimal feeForRedeemedFaceValue(BigDecimal faceValue) {
        return MerchantFeeCalculator.compute(redeemed.type(), redeemed.fixed(), redeemed.percentage(),
                orZero(faceValue));
    }

    /**
     * The redeem-side fee for ONE use of a balance voucher (V61, owner decision
     * 2026-10-21): the FIXED leg on the voucher's first use only, plus the
     * PERCENTAGE leg on the amount this use took off the bill. Same resolved
     * schedule as every other fee here ({@link #resolve}'s precedence, redeem
     * side), so FIXED_PLUS_PERCENTAGE is the fixed amount once plus the
     * percentage on every use.
     *
     * <p>The legs are chosen so a voucher spent in one go is billed exactly what
     * {@link #feeForRedeemedFaceValue} always billed it — one first use of the
     * whole face value — and a voucher spent in several uses is billed the same
     * total, since the percentage leg is linear in the amount. {@code null}
     * amount prices as zero, like a null face value.
     */
    public BigDecimal feeForRedemptionUse(BigDecimal amount, boolean firstUse) {
        BigDecimal fixed = firstUse
                ? MerchantFeeCalculator.fixedLeg(redeemed.type(), redeemed.fixed())
                : BigDecimal.ZERO;
        return fixed.add(MerchantFeeCalculator.percentageLeg(redeemed.type(), redeemed.percentage(),
                orZero(amount)));
    }

    private static BigDecimal orZero(BigDecimal faceValue) {
        return faceValue == null ? BigDecimal.ZERO : faceValue;
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.Campaign;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.repository.CampaignRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

@Service
public class RulesEngine {

    private final LoyaltyRuleRepository rules;
    private final CampaignRepository campaigns;

    public RulesEngine(LoyaltyRuleRepository rules, CampaignRepository campaigns) {
        this.rules = rules;
        this.campaigns = campaigns;
    }

    /**
     * @param effectiveRate the points per base (USD) unit the earn was priced
     *        at: the rule's points per unit times its multiplier times the
     *        campaign's, before {@code maxPointsPerTxn} and the rounding. Null
     *        when no rate was applied (no rule, REFUND / ADJUSTMENT, or an
     *        amount below the earning floor). Read by {@code IssuanceGuard}'s
     *        rate ceiling only; it never changes the points.
     */
    public record Evaluation(BigDecimal points, UUID ruleId, UUID campaignId, String pocket,
                             BigDecimal effectiveRate) {

        /** An evaluation that applied no rate. */
        public Evaluation(BigDecimal points, UUID ruleId, UUID campaignId, String pocket) {
            this(points, ruleId, campaignId, pocket, null);
        }
    }

    /**
     * Evaluate the most-specific applicable rule. Merchant-specific rules win
     * over global rules; the active campaign with the highest multiplier
     * stacks on top.
     */
    public Evaluation evaluate(UUID tenantId, UUID merchantId,
                               TransactionType type, BigDecimal amount) {
        if (amount == null) amount = BigDecimal.ZERO;
        if (type == TransactionType.REFUND || type == TransactionType.ADJUSTMENT) {
            return new Evaluation(BigDecimal.ZERO, null, null, null);
        }

        var applicable = rules.findApplicable(tenantId, merchantId, type);
        Instant now = Instant.now();
        var timeValid = applicable.stream()
                .filter(r -> r.getStartsAt() == null || !now.isBefore(r.getStartsAt()))
                .filter(r -> r.getEndsAt() == null || !now.isAfter(r.getEndsAt()))
                .toList();
        LoyaltyRule rule = timeValid.stream().findFirst().orElse(null);

        if (rule == null) {
            return new Evaluation(BigDecimal.ZERO, null, null, null);
        }

        // Earning floor (V29): a transaction strictly below the effective
        // minimum earns ZERO points. Per-field inheritance: the chosen rule's
        // floor wins; a merchant rule with a null floor inherits the first
        // time-valid GLOBAL rule's floor (matching "merchant inherits the
        // global standard unless it overrides"). The transaction itself still
        // proceeds — only the earn leg is floored, and we keep the ruleId for
        // the audit trail.
        BigDecimal minTxn = rule.getMinTransactionAmount() != null
                ? rule.getMinTransactionAmount()
                : timeValid.stream()
                        .filter(r -> r.getMerchantId() == null)
                        .map(LoyaltyRule::getMinTransactionAmount)
                        .filter(java.util.Objects::nonNull)
                        .findFirst().orElse(null);
        if (minTxn != null && amount.compareTo(minTxn) < 0) {
            return new Evaluation(BigDecimal.ZERO, rule.getId(), null, rule.getPocket());
        }

        BigDecimal points = amount.multiply(rule.getPointsPerUnit())
                .multiply(rule.getMultiplier());
        // The rate the points above were priced at, for the issuance guard's
        // rate ceiling (2026-12-16). Worked out beside the points, never into
        // them: the points are computed exactly as before.
        BigDecimal effectiveRate = rule.getPointsPerUnit().multiply(rule.getMultiplier());

        Campaign campaign = campaigns.findActive(tenantId, merchantId, type, now)
                .stream().findFirst().orElse(null);
        if (campaign != null) {
            points = points.multiply(campaign.getMultiplier());
            effectiveRate = effectiveRate.multiply(campaign.getMultiplier());
        }

        if (rule.getMaxPointsPerTxn() != null && points.compareTo(rule.getMaxPointsPerTxn()) > 0) {
            points = rule.getMaxPointsPerTxn();
        }

        // Whole-number points only. A $1.30 purchase at 1 point/unit floors
        // to 1 — never 1.3, never 2. Always rounding down (FLOOR, not
        // HALF_UP as we used to) is the merchant-favourable + customer-
        // friendly choice: customers can never see a fractional balance
        // they "earned" without knowing why, and the merchant doesn't
        // accidentally over-issue points on borderline values. The column
        // is still NUMERIC(19,4) for backwards-compat with rows written
        // before this change; new rows have scale 0 stored as 1.0000.
        points = points.setScale(0, RoundingMode.FLOOR);
        return new Evaluation(points, rule.getId(),
                campaign == null ? null : campaign.getId(), rule.getPocket(), effectiveRate);
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Campaign;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.CampaignRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.security.FeesPermissions;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.util.HtmlSanitizer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class RuleAdminService {

    private final LoyaltyRuleRepository rules;
    private final CampaignRepository campaigns;
    private final MerchantService merchants;
    private final MerchantAuthz merchantAuthz;
    private final LoyaltyProperties props;

    public RuleAdminService(LoyaltyRuleRepository rules, CampaignRepository campaigns,
                            MerchantService merchants, MerchantAuthz merchantAuthz,
                            LoyaltyProperties props) {
        this.rules = rules;
        this.campaigns = campaigns;
        this.merchants = merchants;
        this.merchantAuthz = merchantAuthz;
        this.props = props;
    }

    // Issuance limits (2026-12-16): a rule or campaign priced for a TRANSFER,
    // REDEMPTION or ADJUSTMENT earn sets up an earn that must not be. Setter-
    // injected so a RuleAdminService built by hand in a unit test keeps working,
    // with every check off.
    private IssuanceGuard issuanceGuard = IssuanceGuard.off();

    @org.springframework.beans.factory.annotation.Autowired
    public void setIssuanceGuard(IssuanceGuard issuanceGuard) {
        this.issuanceGuard = issuanceGuard;
    }

    // Create caps (2026-12-17, "Outage risks are bounded" in CLAUDE.md).
    // Setter-injected so a RuleAdminService built by hand keeps the defaults and
    // counts nothing.
    private com.innbucks.loyaltyservice.config.CapacityProperties capacity =
            com.innbucks.loyaltyservice.config.CapacityProperties.defaults();
    private com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCapacity(com.innbucks.loyaltyservice.config.CapacityProperties capacity) {
        this.capacity = capacity;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMetrics(com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics) {
        this.metrics = metrics;
    }

    public static final String RULE_LIMIT_REACHED = "RULE_LIMIT_REACHED";
    public static final String CAMPAIGN_LIMIT_REACHED = "CAMPAIGN_LIMIT_REACHED";

    /**
     * At most {@code max-active-rules} ACTIVE rules per (tenant, merchant or
     * tenant-wide, transaction type): {@code 409 RULE_LIMIT_REACHED} past it.
     * Only a new create is refused; existing rows never are. SUPER_ADMIN is
     * exempt (the earn path reads a bounded number whatever is stored). A soft
     * cap: two creates at the same instant can each see room, by one.
     */
    private void requireRoomForRule(UUID tenantId, UUID merchantId, com.innbucks.loyaltyservice.entity.TransactionType type) {
        if (type == null || com.innbucks.loyaltyservice.security.CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return;
        }
        long active = merchantId == null
                ? rules.countByTenantIdAndMerchantIdIsNullAndTransactionTypeAndActiveTrue(tenantId, type)
                : rules.countByTenantIdAndMerchantIdAndTransactionTypeAndActiveTrue(tenantId, merchantId, type);
        int max = capacity.maxActiveRules();
        if (active >= max) {
            if (metrics != null) {
                metrics.incConfigLimitRefused(com.innbucks.loyaltyservice.config.LoyaltyMetrics.CONFIG_LIMIT_RULE);
            }
            throw LoyaltyException.conflict(RULE_LIMIT_REACHED, ruleLimitMessage(max, merchantId, type));
        }
    }

    static String ruleLimitMessage(int max, UUID merchantId, com.innbucks.loyaltyservice.entity.TransactionType type) {
        return (merchantId == null ? "This programme already has " + max + " active tenant-wide rules for "
                : "This merchant already has " + max + " active rules for ")
                + type.name() + ". Deactivate one before adding another.";
    }

    /**
     * At most {@code max-active-campaigns} campaigns that are active and have
     * not ended per (tenant, merchant or tenant-wide): {@code 409
     * CAMPAIGN_LIMIT_REACHED} past it. An ended campaign frees its place (there
     * is no endpoint to switch one off). SUPER_ADMIN is exempt.
     */
    private void requireRoomForCampaign(UUID tenantId, UUID merchantId) {
        if (com.innbucks.loyaltyservice.security.CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return;
        }
        java.time.Instant now = java.time.Instant.now();
        long running = merchantId == null
                ? campaigns.countByTenantIdAndMerchantIdIsNullAndActiveTrueAndEndsAtGreaterThanEqual(tenantId, now)
                : campaigns.countByTenantIdAndMerchantIdAndActiveTrueAndEndsAtGreaterThanEqual(tenantId, merchantId, now);
        int max = capacity.maxActiveCampaigns();
        if (running >= max) {
            if (metrics != null) {
                metrics.incConfigLimitRefused(com.innbucks.loyaltyservice.config.LoyaltyMetrics.CONFIG_LIMIT_CAMPAIGN);
            }
            throw LoyaltyException.conflict(CAMPAIGN_LIMIT_REACHED, campaignLimitMessage(max, merchantId));
        }
    }

    static String campaignLimitMessage(int max, UUID merchantId) {
        return (merchantId == null ? "This programme already has " + max + " tenant-wide campaigns"
                : "This merchant already has " + max + " campaigns")
                + " that have not ended. Wait for one to end before adding another.";
    }

    public LoyaltyRule createRule(UUID tenantId, UUID merchantId, Dtos.RuleRequest req) {
        authorizeRuleScopeWrite(tenantId, merchantId);
        // Fees are InnBucks' to set (V67): a merchant admin writes the brand's
        // earn rate, floor and voucher validity, never what it pays InnBucks.
        // Any fee type counts, FIXED 0 included: on a rule it is an explicit zero.
        if ((MerchantService.hasFeeType(req.feeIssued()) || MerchantService.hasFeeType(req.feeRedeemed()))
                && !FeesPermissions.callerMaySetFees()) {
            throw LoyaltyException.forbidden(FeesPermissions.REFUSED_CODE, FeesPermissions.REFUSED_MESSAGE);
        }
        // After the caller is known to be allowed: counted in watch mode, 400
        // EARN_TYPE_NOT_ALLOWED before anything is saved when enforced.
        issuanceGuard.checkEarnType(req.transactionType(), tenantId, merchantId, "rule");
        requireRoomForRule(tenantId, merchantId, req.transactionType());
        return rules.save(build(tenantId, merchantId, req,
                props.earnRate().maxPointsPerUnit(), props.earnRate().maxMultiplier()));
    }

    /**
     * Object-level authorization for a rule/campaign WRITE at a given scope —
     * the gate the audit found missing, which let a MERCHANT_ADMIN rewrite a
     * sibling merchant's earn rate.
     *
     * <ul>
     *   <li><b>Global (merchantId == null)</b> — the tenant STANDARD every
     *       merchant inherits. Written by a tenant-level role or by the
     *       MERCHANT_ADMIN who runs the brand's merchants
     *       ({@code AccessPolicy.writesTenantStandard}; owner decision, 2026-10-08). A
     *       SHOP_ADMIN is refused.</li>
     *   <li><b>Merchant-scoped</b> — a tenant-level role may act on any merchant
     *       in the tenant (existence + tenant checked); a single-merchant
     *       principal is confined by {@link MerchantAuthz} to the merchant it
     *       administers, so it cannot target a sibling.</li>
     * </ul>
     *
     * <p>Deliberately NOT delegated wholesale to
     * {@code requireCallerAdministersMerchant}: that exempts only SUPER_ADMIN, so
     * it would wrongly 403 a TENANT_ADMIN managing a merchant in their own
     * tenant. The tier here preserves tenant-level reach while closing the
     * MERCHANT_ADMIN cross-scope hole.
     */
    private void authorizeRuleScopeWrite(UUID tenantId, UUID merchantId) {
        if (merchantId == null) {
            if (!com.innbucks.loyaltyservice.security.AccessPolicy.writesTenantStandard()) {
                throw LoyaltyException.forbidden("GLOBAL_RULE_ROLE",
                        "Only the merchant admin who runs this tenant may create or change its "
                                + "tenant-wide (global) rule or campaign. Specify a merchantId to "
                                + "configure your own merchant instead.");
            }
            return;
        }
        if (com.innbucks.loyaltyservice.security.AccessPolicy.actsOnEveryMerchantOfTheTenant()) {
            merchants.requireMerchant(tenantId, merchantId); // existence + tenant scope only
        } else {
            merchantAuthz.requireCallerAdministersMerchant(tenantId, merchantId);
        }
    }

    /**
     * Map a {@link Dtos.RuleRequest} onto a new (unsaved) rule, applying every
     * default and validation the create endpoint applies.
     *
     * <p>Static and caller-agnostic so merchant onboarding can create a
     * merchant's rule from its {@code loyaltyOverride} block without depending
     * on this bean — {@code RuleAdminService} already depends on
     * {@code MerchantService}, so a bean-level edge back would be a cycle.
     * Callers are responsible for the merchant-exists check and the save.
     *
     * <p>The {@code maxPointsPerUnit}/{@code maxMultiplier} ceilings are passed
     * in (from {@link LoyaltyProperties.EarnRate}) rather than read here, so this
     * one mapper enforces the platform earn-rate bound on BOTH the create
     * endpoint and merchant onboarding — no rate escapes the cap by which door it
     * came through. A non-positive ceiling disables that bound.
     */
    static LoyaltyRule build(UUID tenantId, UUID merchantId, Dtos.RuleRequest req,
                             BigDecimal maxPointsPerUnit, BigDecimal maxMultiplier) {
        // Earn-rate bounds (defence-in-depth behind the DTO @Positive): the
        // platform carries the liability for every point issued, so a rate is
        // refused at write time if it is non-positive or breaches the ceiling —
        // the earliest point, before any transaction can mint against it.
        if (req.pointsPerUnit() == null || req.pointsPerUnit().signum() <= 0) {
            throw LoyaltyException.badRequest("BAD_EARN_RATE", "pointsPerUnit must be greater than zero.");
        }
        if (req.multiplier() != null && req.multiplier().signum() <= 0) {
            throw LoyaltyException.badRequest("BAD_EARN_RATE", "multiplier must be greater than zero when set.");
        }
        if (req.maxPointsPerTxn() != null && req.maxPointsPerTxn().signum() <= 0) {
            throw LoyaltyException.badRequest("BAD_EARN_RATE", "maxPointsPerTxn must be greater than zero when set.");
        }
        if (maxPointsPerUnit != null && maxPointsPerUnit.signum() > 0
                && req.pointsPerUnit().compareTo(maxPointsPerUnit) > 0) {
            throw LoyaltyException.badRequest("EARN_RATE_TOO_HIGH",
                    "pointsPerUnit " + req.pointsPerUnit().toPlainString() + " exceeds the platform maximum of "
                            + maxPointsPerUnit.toPlainString() + ".");
        }
        if (maxMultiplier != null && maxMultiplier.signum() > 0
                && req.multiplier() != null && req.multiplier().compareTo(maxMultiplier) > 0) {
            throw LoyaltyException.badRequest("EARN_MULTIPLIER_TOO_HIGH",
                    "multiplier " + req.multiplier().toPlainString() + " exceeds the platform maximum of "
                            + maxMultiplier.toPlainString() + ".");
        }

        LoyaltyRule r = new LoyaltyRule();
        r.setTenantId(tenantId);
        r.setMerchantId(merchantId);
        r.setTransactionType(req.transactionType());
        r.setPointsPerUnit(req.pointsPerUnit());
        r.setMultiplier(req.multiplier() == null ? BigDecimal.ONE : req.multiplier());
        r.setMaxPointsPerTxn(req.maxPointsPerTxn());
        r.setPocket(req.pocket());
        r.setStartsAt(req.startsAt());
        r.setEndsAt(req.endsAt());
        // V29: earning floor + rule-level fee schedules (tenant standard on a
        // global rule; per-merchant override on a merchant rule). Same
        // validation as merchant onboarding; null = not configured -> inherit.
        if (req.minTransactionAmount() != null && req.minTransactionAmount().signum() < 0) {
            throw com.innbucks.loyaltyservice.exception.LoyaltyException.badRequest(
                    "MIN_TXN_NEGATIVE", "minTransactionAmount must be >= 0");
        }
        r.setMinTransactionAmount(req.minTransactionAmount());
        if (req.feeIssued() != null && req.feeIssued().type() != null) {
            MerchantService.validate(req.feeIssued(), "feeIssued");
            // A zero issue fee is allowed (owner decision, 2026-10-20); the console
            // warns before saving one, and GET /merchants/fee-audit lists them.
            r.setFeeIssuedType(req.feeIssued().type());
            r.setFeeIssuedFixed(MerchantService.nz(req.feeIssued().fixed()));
            r.setFeeIssuedPercentage(MerchantService.nz(req.feeIssued().percentage()));
        }
        if (req.feeRedeemed() != null && req.feeRedeemed().type() != null) {
            MerchantService.validate(req.feeRedeemed(), "feeRedeemed");
            r.setFeeRedeemedType(req.feeRedeemed().type());
            r.setFeeRedeemedFixed(MerchantService.nz(req.feeRedeemed().fixed()));
            r.setFeeRedeemedPercentage(MerchantService.nz(req.feeRedeemed().percentage()));
        }
        // V45: voucher expiry as commercial config — tenant standard on a
        // global rule, per-merchant override on a merchant rule. Null =
        // inherit; a non-positive value is refused (the DTO @Positive is the
        // first line, this the defence-in-depth behind the onboarding path).
        if (req.voucherValidityDays() != null && req.voucherValidityDays() <= 0) {
            throw LoyaltyException.badRequest("BAD_VOUCHER_VALIDITY",
                    "voucherValidityDays must be greater than zero when set.");
        }
        r.setVoucherValidityDays(req.voucherValidityDays());
        // Issuer-side brand exclusions (V72). Nulls and duplicates are dropped
        // so the stored list is what EffectiveFees will compare against, and an
        // empty list is stored as null — "not configured at this level", which
        // inherits, exactly as a null voucherValidityDays does.
        java.util.List<java.util.UUID> excluded = req.voucherExcludedMerchantIds() == null ? null
                : req.voucherExcludedMerchantIds().stream()
                        .filter(java.util.Objects::nonNull).distinct().toList();
        r.setVoucherExcludedMerchantIds(excluded == null || excluded.isEmpty() ? null : excluded);
        return r;
    }

    @Transactional(readOnly = true)
    public List<LoyaltyRule> listRules(UUID tenantId) {
        return rules.findByTenantId(tenantId);
    }

    @Transactional(readOnly = true)
    public Page<LoyaltyRule> listRules(UUID tenantId, Pageable pageable) {
        return rules.findByTenantId(tenantId, pageable);
    }

    public LoyaltyRule deactivateRule(UUID tenantId, UUID ruleId) {
        LoyaltyRule r = rules.findById(ruleId).orElseThrow(() -> LoyaltyException.notFound("rule"));
        if (!r.getTenantId().equals(tenantId)) throw LoyaltyException.forbidden("CROSS_TENANT", "wrong tenant");
        // Same scope authorization as creation, keyed on the rule's OWN scope:
        // a global rule needs a tenant-level role; a merchant rule needs that
        // merchant's admin (or a tenant-level role). The previous check keyed on
        // the caller's merchant CLAIM, which is null for a MERCHANT_ADMIN — so a
        // MERCHANT_ADMIN fell through both guards and could deactivate any rule,
        // global included. Routing through the role-based check closes that.
        authorizeRuleScopeWrite(tenantId, r.getMerchantId());
        r.setActive(false);
        return r;
    }

    public Campaign createCampaign(UUID tenantId, UUID merchantId, Dtos.CampaignRequest req) {
        authorizeRuleScopeWrite(tenantId, merchantId);
        // A campaign with no type multiplies every type's earn and is not
        // checked; one aimed at a type that must not earn is (2026-12-16).
        issuanceGuard.checkEarnType(req.transactionType(), tenantId, merchantId, "campaign");
        // Same platform ceiling as a rule's multiplier — a campaign multiplier
        // stacks on top of the rule rate into the same liability, so an
        // unbounded campaign is the same mint vector by another door.
        if (req.multiplier() == null || req.multiplier().signum() <= 0) {
            throw LoyaltyException.badRequest("BAD_EARN_RATE", "multiplier must be greater than zero.");
        }
        BigDecimal maxMultiplier = props.earnRate().maxMultiplier();
        if (maxMultiplier != null && maxMultiplier.signum() > 0
                && req.multiplier().compareTo(maxMultiplier) > 0) {
            throw LoyaltyException.badRequest("EARN_MULTIPLIER_TOO_HIGH",
                    "multiplier " + req.multiplier().toPlainString() + " exceeds the platform maximum of "
                            + maxMultiplier.toPlainString() + ".");
        }
        if (req.endsAt().isBefore(req.startsAt())) {
            throw LoyaltyException.badRequest("BAD_DATES", "endsAt must be after startsAt");
        }
        // Duplicate-name guard: campaign names are unique per (tenant, merchant),
        // case-insensitive. Trim first. A null merchantId is a tenant-wide campaign
        // whose name is only unique among other tenant-wide campaigns — the IsNull
        // finder keeps that scope separate from any merchant's namespace.
        String name = req.name() == null ? "" : HtmlSanitizer.stripAll(req.name().trim());
        boolean nameTaken = merchantId == null
                ? campaigns.existsByTenantIdAndMerchantIdIsNullAndNameIgnoreCase(tenantId, name)
                : campaigns.existsByTenantIdAndMerchantIdAndNameIgnoreCase(tenantId, merchantId, name);
        if (nameTaken) {
            throw LoyaltyException.conflict("CAMPAIGN_NAME_TAKEN",
                    "A campaign with that name already exists.");
        }
        requireRoomForCampaign(tenantId, merchantId);
        Campaign c = new Campaign();
        c.setTenantId(tenantId);
        c.setMerchantId(merchantId);
        c.setName(name);
        c.setMultiplier(req.multiplier());
        c.setTransactionType(req.transactionType());
        c.setStartsAt(req.startsAt());
        c.setEndsAt(req.endsAt());
        return campaigns.save(c);
    }

    @Transactional(readOnly = true)
    public List<Campaign> listCampaigns(UUID tenantId) {
        return campaigns.findByTenantId(tenantId);
    }

    @Transactional(readOnly = true)
    public Page<Campaign> listCampaigns(UUID tenantId, Pageable pageable) {
        return campaigns.findByTenantId(tenantId, pageable);
    }
}

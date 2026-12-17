package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.FeesPermissions;
import com.innbucks.loyaltyservice.util.HtmlSanitizer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class MerchantService {

    private final MerchantRepository merchants;
    // Onboarding may create the merchant's own rule from its loyaltyOverride
    // block. The repository (not RuleAdminService) is injected deliberately:
    // RuleAdminService depends on THIS bean, so the reverse edge would be a
    // circular reference. The mapping/validation is still shared, via
    // RuleAdminService.build.
    private final com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository rules;
    // Earn-rate ceilings, so a rule created via the onboarding loyaltyOverride
    // block is bound by the SAME platform cap as one created through
    // POST /loyalty/rules — no rate slips the cap by the onboarding door.
    private final com.innbucks.loyaltyservice.config.LoyaltyProperties props;

    @org.springframework.beans.factory.annotation.Value("${innbucks.currency:USD}")
    private String cellCurrency;


    private final com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies;

    // V67: InnBucks' own fee schedules, which beat the legacy rule and
    // merchant-record fees (EffectiveFees). Setter-injected so the unit tests
    // that build this class by hand need no change: they price with NONE, the
    // legacy resolution they pin. Spring always injects the real source.
    private PlatformFeeBookSource feeBooks = PlatformFeeBookSource.NONE;

    @org.springframework.beans.factory.annotation.Autowired
    public void setFeeBooks(PlatformFeeBookSource feeBooks) {
        this.feeBooks = feeBooks;
    }

    public MerchantService(MerchantRepository merchants,
                           com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository rules,
                           com.innbucks.loyaltyservice.config.LoyaltyProperties props,
                           com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies) {
        this.merchants = merchants;
        this.rules = rules;
        this.props = props;
        this.supportedCurrencies = supportedCurrencies;
    }

    // Issuance limits (2026-12-16): the onboarding loyaltyOverride creates a
    // rule, so it gets the rule's type check. Setter-injected so a MerchantService
    // built by hand in a unit test keeps working, with every check off.
    private IssuanceGuard issuanceGuard = IssuanceGuard.off();

    @org.springframework.beans.factory.annotation.Autowired
    public void setIssuanceGuard(IssuanceGuard issuanceGuard) {
        this.issuanceGuard = issuanceGuard;
    }

    // The merchants-per-organization cap (2026-12-17, "Outage risks are bounded"
    // in CLAUDE.md). Setter-injected so a MerchantService built by hand keeps the
    // default and counts nothing.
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

    public static final String MERCHANT_LIMIT_REACHED = "MERCHANT_LIMIT_REACHED";

    static String merchantLimitMessage(int max) {
        return "This business already has " + max
                + " merchants, the most allowed. Contact InnBucks to add more.";
    }

    /**
     * At most {@code max-merchants-per-organization} merchants per organization,
     * in any tenant: {@code 409 MERCHANT_LIMIT_REACHED}. SUPER_ADMIN is exempt
     * (it onboards for large chains); an unowned merchant (no organization) is
     * not counted. Merchants are created only from the Foundry portal: neither
     * the partner voucher API nor partner registration creates one. A soft cap:
     * two creates at the same instant can each see room, by one.
     */
    private void requireRoomForMerchant(UUID organizationId) {
        int max = capacity.maxMerchantsPerOrganization();
        if (organizationId == null || max <= 0
                || com.innbucks.loyaltyservice.security.CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return;
        }
        if (merchants.countByOrganizationId(organizationId) >= max) {
            if (metrics != null) {
                metrics.incConfigLimitRefused(com.innbucks.loyaltyservice.config.LoyaltyMetrics.CONFIG_LIMIT_MERCHANT);
            }
            throw LoyaltyException.conflict(MERCHANT_LIMIT_REACHED, merchantLimitMessage(max));
        }
    }

    public Dtos.MerchantResponse create(UUID tenantId, Dtos.MerchantRequest req) {
        requireFeeAuthorityFor(req);
        // The override's rule is checked like POST /loyalty/rules (its type
        // defaults to PURCHASE), before the merchant is written.
        if (req.loyaltyOverride() != null) {
            issuanceGuard.checkEarnType(req.loyaltyOverride().transactionType(), tenantId, null,
                    "merchant onboarding rule");
        }
        // Duplicate-name guard: a tenant can't have two merchants with the same
        // name (case-insensitive). Trim first so " Cafe" and "Cafe" collide.
        String name = req.name() == null ? "" : req.name().trim();
        // The name is printed in customer messages ("your InnBucks voucher for
        // {name} is ready"): a link there would come from InnBucks' own sender
        // (2026-12-16). Refused before anything is read or written.
        com.innbucks.loyaltyservice.util.PersonNames.refuseLink("name", name);
        if (merchants.existsByTenantIdAndNameIgnoreCase(tenantId, name)) {
            throw LoyaltyException.conflict("MERCHANT_NAME_TAKEN",
                    "A merchant with that name already exists.");
        }
        Merchant m = new Merchant();
        m.setTenantId(tenantId);
        // Strip any HTML from free-text fields before persisting (stored-XSS
        // hardening). The dedup check above runs on the raw trimmed name;
        // stripAll is a no-op on legitimate names so that guard is unchanged.
        m.setName(HtmlSanitizer.stripAll(name));
        m.setCategory(HtmlSanitizer.stripAll(req.category()));
        // Default to this cell's currency (ZW=USD, KE=KES) — was a hardcoded
        // "USD" entity default that mislabelled every KE merchant. Validated
        // against the supported-currency allowlist (fail closed) so an unknown
        // code can never become a merchant's pricing currency.
        m.setCurrency(supportedCurrencies.requireSupported(
                req.currency() != null ? req.currency() : cellCurrency));
        if (req.billingCycle() != null) m.setBillingCycle(req.billingCycle());
        applyFeeIssued(m, req.feeIssued());
        applyFeeRedeemed(m, req.feeRedeemed());
        UUID organizationId = resolveOrganization(req.organizationId());
        m.setOrganizationId(organizationId);
        applyFeeWaiver(m, req);
        // Last check before the write, so every earlier refusal answers as before.
        requireRoomForMerchant(organizationId);
        merchants.save(m);
        com.innbucks.loyaltyservice.entity.LoyaltyRule overrideRule =
                createOverrideRule(tenantId, m.getId(), req.loyaltyOverride());
        return toResponse(m, overrideRule == null ? null : overrideRule.getId());
    }

    /**
     * Turn the onboarding {@code loyaltyOverride} block into the merchant's own
     * rule, so an operator sets the merchant's terms in ONE call instead of
     * onboarding it and then remembering to POST a rule.
     *
     * <p>The override lands in {@code loyalty_rules}, not on extra merchant
     * columns, so there stays exactly one home for rule config and the existing
     * merchant-beats-global precedence applies unchanged. Omitted fields stay
     * null = "inherit the tenant's global rule for this field".
     *
     * @return the new rule, or null when no override was supplied.
     */
    private com.innbucks.loyaltyservice.entity.LoyaltyRule createOverrideRule(
            UUID tenantId, UUID merchantId, Dtos.MerchantRuleOverride o) {
        if (o == null) {
            return null;
        }
        Dtos.RuleRequest asRule = new Dtos.RuleRequest(
                merchantId,
                o.transactionType() == null ? TransactionType.PURCHASE : o.transactionType(),
                o.pointsPerUnit() == null ? BigDecimal.ONE : o.pointsPerUnit(),
                o.multiplier(),
                o.maxPointsPerTxn(),
                o.pocket(),
                null, null,                       // no start/end window at onboarding
                o.minTransactionAmount(),
                o.feeIssued(),
                o.feeRedeemed(),
                o.voucherValidityDays());
        // The merchant was just created in this transaction, so the
        // requireMerchant round-trip createRule would do is redundant here.
        return rules.save(RuleAdminService.build(tenantId, merchantId, asRule,
                props.earnRate().maxPointsPerUnit(), props.earnRate().maxMultiplier()));
    }

    /**
     * Validate the caller's {@link Dtos.FeeModel} against the constraints of
     * its {@code type} and stamp it onto the entity. Null input leaves the
     * entity defaults (FIXED 0) — the merchant simply isn't billed.
     *
     * <p>Type vs. value invariants enforced here so the error message can name
     * the offending field; the DB check constraints are non-negative only.
     */
    private static void applyFeeIssued(Merchant m, Dtos.FeeModel f) {
        if (f == null || f.type() == null) return;
        validate(f, "feeIssued");
        m.setFeeIssuedType(f.type());
        m.setFeeIssuedFixed(nz(f.fixed()));
        m.setFeeIssuedPercentage(nz(f.percentage()));
    }

    private static void applyFeeRedeemed(Merchant m, Dtos.FeeModel f) {
        if (f == null || f.type() == null) return;
        validate(f, "feeRedeemed");
        m.setFeeRedeemedType(f.type());
        m.setFeeRedeemedFixed(nz(f.fixed()));
        m.setFeeRedeemedPercentage(nz(f.percentage()));
    }

    /**
     * Fees are InnBucks' to set (V67, owner decision 2026-11-12): a caller
     * without {@code loyalty-fees:manage} may not onboard a merchant with fees
     * of its own choosing, nor waive them. Refused, never silently dropped, so
     * a client never believes it set a fee that was not saved.
     *
     * <p>The merchant record's onboarding default (no fee model, or FIXED 0) is
     * not a choice: it means "not configured", which is how the record has
     * always read it. So a form that always sends it keeps working. On the
     * {@code loyaltyOverride} block any fee type is a choice, because on a rule
     * even FIXED 0 is an explicit zero that beats the tenant standard.
     */
    private static void requireFeeAuthorityFor(Dtos.MerchantRequest req) {
        if (FeesPermissions.callerMaySetFees()) {
            return;
        }
        Dtos.MerchantRuleOverride o = req.loyaltyOverride();
        boolean choosesFees = !isOnboardingDefault(req.feeIssued())
                || !isOnboardingDefault(req.feeRedeemed())
                || Boolean.TRUE.equals(req.waiveFees())
                || (o != null && (hasFeeType(o.feeIssued()) || hasFeeType(o.feeRedeemed())));
        if (choosesFees) {
            throw LoyaltyException.forbidden(FeesPermissions.REFUSED_CODE, FeesPermissions.REFUSED_MESSAGE);
        }
    }

    private static boolean isOnboardingDefault(Dtos.FeeModel f) {
        return f == null || f.type() == null
                || (f.type() == Merchant.FeeType.FIXED && nz(f.fixed()).signum() == 0
                    && nz(f.percentage()).signum() == 0);
    }

    static boolean hasFeeType(Dtos.FeeModel f) {
        return f != null && f.type() != null;
    }

    static void validate(Dtos.FeeModel f, String fieldName) {
        BigDecimal fixed = nz(f.fixed());
        BigDecimal pct   = nz(f.percentage());
        if (fixed.signum() < 0 || pct.signum() < 0) {
            throw LoyaltyException.badRequest("FEE_NEGATIVE",
                    fieldName + ": fixed and percentage must be >= 0");
        }
        switch (f.type()) {
            case FIXED -> {
                if (pct.signum() != 0) {
                    throw LoyaltyException.badRequest("FEE_FIXED_HAS_PERCENT",
                            fieldName + ": type=FIXED requires percentage to be null or 0");
                }
            }
            case PERCENTAGE -> {
                if (fixed.signum() != 0) {
                    throw LoyaltyException.badRequest("FEE_PERCENT_HAS_FIXED",
                            fieldName + ": type=PERCENTAGE requires fixed to be null or 0");
                }
                // A 0% fee is allowed (owner decision, 2026-10-20): the console
                // warns the merchant before saving one.
            }
            case FIXED_PLUS_PERCENTAGE -> {
                if (fixed.signum() == 0 || pct.signum() == 0) {
                    throw LoyaltyException.badRequest("FEE_BOTH_REQUIRED",
                            fieldName + ": type=FIXED_PLUS_PERCENTAGE requires both fixed > 0 and percentage > 0");
                }
            }
        }
    }

    static BigDecimal nz(BigDecimal b) {
        return b == null ? BigDecimal.ZERO : b;
    }

    /**
     * The organization a new merchant belongs to.
     *
     * <ul>
     *   <li><b>A merchant admin</b> — the organization their session acts for in
     *       loyalty ({@link CallerDetails#currentOrganizationId()}: they run it,
     *       and it holds the loyalty product). Naming a different one is refused
     *       rather than ignored: silently creating it for the caller would leave
     *       the client believing it had onboarded someone else's brand. A session
     *       with no loyalty organization is refused too — a merchant nobody can
     *       manage is not what the caller asked for.</li>
     *   <li><b>A SUPER_ADMIN</b> — whichever organization they name, onboarding a
     *       brand on a business's behalf. Omitted means UNOWNED: reachable by a
     *       SUPER_ADMIN only until one is assigned. The organization is not
     *       verified against user-service; the platform operator is trusted with
     *       the id, exactly as they were with an email before.</li>
     * </ul>
     *
     * <p>This replaced an email binding ({@code merchants.admin_email}, the
     * caller's login unless a SUPER_ADMIN named another). An email could not let
     * a colleague in, and it made one column the ownership key for two products.
     */
    private static UUID resolveOrganization(UUID requested) {
        return com.innbucks.loyaltyservice.security.AccessPolicy.organizationForNewMerchant(requested);
    }

    @Transactional(readOnly = true)
    public List<Dtos.MerchantResponse> list(UUID tenantId) {
        return merchants.findByTenantId(tenantId).stream().map(MerchantService::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public Page<Dtos.MerchantResponse> list(UUID tenantId, Pageable pageable) {
        return merchants.findByTenantId(tenantId, pageable).map(MerchantService::toResponse);
    }

    public Merchant requireMerchant(UUID tenantId, UUID merchantId) {
        Merchant m = merchants.findById(merchantId)
                .orElseThrow(() -> LoyaltyException.notFound("merchant"));
        if (!m.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "merchant belongs to a different tenant");
        }
        return m;
    }

    /**
     * The merchant when it exists in this tenant, else empty. Never throws: for a
     * check that must leave the answer of an unknown or foreign merchant to the
     * refusal that already gives it (the voucher redeem's status check,
     * {@code VoucherService.requireOpenForVouchers}).
     */
    public java.util.Optional<Merchant> findInTenant(UUID tenantId, UUID merchantId) {
        if (merchantId == null) {
            return java.util.Optional.empty();
        }
        return merchants.findById(merchantId).filter(m -> m.getTenantId().equals(tenantId));
    }

    public Dtos.MerchantResponse setActive(UUID tenantId, UUID merchantId, boolean active) {
        Merchant m = requireMerchant(tenantId, merchantId);
        m.setStatus(active ? Merchant.Status.ACTIVE : Merchant.Status.INACTIVE);
        return toResponse(m);
    }


    /**
     * Record a deliberate decision to run this merchant for free. The reason is
     * mandatory: without it the zero-fee audit is a list of merchant names that
     * nobody can act on six months later.
     */
    private static void applyFeeWaiver(Merchant m, Dtos.MerchantRequest req) {
        if (!Boolean.TRUE.equals(req.waiveFees())) {
            return;
        }
        String reason = req.waiveFeesReason() == null ? "" : HtmlSanitizer.stripAll(req.waiveFeesReason().trim());
        if (reason.isBlank()) {
            throw LoyaltyException.badRequest("WAIVER_REASON_REQUIRED",
                    "waiveFeesReason is required when waiving fees");
        }
        m.setFeeWaived(true);
        m.setFeeWaivedReason(reason);
    }

    /**
     * Every merchant we issue vouchers for free today, and whether that was a
     * decision or an oversight. Resolves from ONE rule query rather than per
     * merchant — see {@link EffectiveFees#applicable}.
     */
    @Transactional(readOnly = true)
    public Dtos.ZeroFeeAudit auditZeroFeeMerchants(UUID tenantId) {
        List<Merchant> all = merchants.findByTenantId(tenantId);
        List<com.innbucks.loyaltyservice.entity.LoyaltyRule> tenantRules = rules.findByTenantId(tenantId);
        PlatformFeeBook feeBook = feeBooks.forTenant(tenantId);
        Instant now = Instant.now();
        List<Dtos.ZeroFeeMerchant> free = new java.util.ArrayList<>();
        for (Merchant m : all) {
            EffectiveFees fees = EffectiveFees.resolve(m,
                    EffectiveFees.applicable(tenantRules, m.getId(), TransactionType.PURCHASE), feeBook, now);
            if (fees.issuesForFree()) {
                free.add(new Dtos.ZeroFeeMerchant(m.getId(), m.getName(),
                        m.getStatus() == null ? null : m.getStatus().name(),
                        m.isFeeWaived(), m.getFeeWaivedReason(), fees.redeemsForFree()));
            }
        }
        int waived = (int) free.stream().filter(Dtos.ZeroFeeMerchant::waived).count();
        return new Dtos.ZeroFeeAudit(all.size(), free.size(), waived, free.size() - waived, free);
    }

    public static Dtos.MerchantResponse toResponse(Merchant m) {
        return toResponse(m, null);
    }

    /**
     * {@code loyaltyRuleId} is only known on the onboarding path — see the DTO.
     * {@code organizationId} is an opaque id, not a person's contact, so every
     * caller that may list the merchant sees it.
     */
    public static Dtos.MerchantResponse toResponse(Merchant m, UUID loyaltyRuleId) {
        return new Dtos.MerchantResponse(m.getId(), m.getTenantId(), m.getName(),
                m.getCategory(), m.getCurrency(), m.getBillingCycle(), m.getStatus(),
                new Dtos.FeeModel(m.getFeeIssuedType(),   m.getFeeIssuedFixed(),   m.getFeeIssuedPercentage()),
                new Dtos.FeeModel(m.getFeeRedeemedType(), m.getFeeRedeemedFixed(), m.getFeeRedeemedPercentage()),
                loyaltyRuleId, m.isFeeWaived(), m.getFeeWaivedReason(),
                m.getOrganizationId());
    }
}

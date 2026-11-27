package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.TransactionType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link EffectiveFees#resolveVoucherExclusions}: where vouchers issued by a
 * merchant must NOT be spent, despite its brand being BRAND-scoped (V72).
 *
 * <p>Same two-tier inheritance as the voucher validity days — merchant rule,
 * then the tenant's global rule, then none — so these cases are deliberately
 * shaped like {@code EffectiveFeesTest}'s. What they are really pinning is that
 * the exclusions ride the SAME time-validity filter the fees and the validity
 * days use: all three now share {@code timeValidRules}, and a rule that has
 * expired must stop excluding exactly when it stops pricing.
 *
 * <p>The result is stamped onto the voucher at issue, so a wrong answer here is
 * frozen onto every voucher issued until someone notices.
 */
class VoucherExclusionResolutionTest {

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID EXCLUDED_A = UUID.randomUUID();
    private static final UUID EXCLUDED_B = UUID.randomUUID();

    private static LoyaltyRule rule(UUID merchantId, List<UUID> excluded) {
        LoyaltyRule r = new LoyaltyRule();
        r.setId(UUID.randomUUID());
        r.setMerchantId(merchantId);
        r.setTransactionType(TransactionType.PURCHASE);
        r.setPointsPerUnit(BigDecimal.ONE);
        r.setMultiplier(BigDecimal.ONE);
        r.setActive(true);
        r.setVoucherExcludedMerchantIds(excluded);
        return r;
    }

    @Test
    void noRulesMeansNoExclusions() {
        assertThat(EffectiveFees.resolveVoucherExclusions(null, NOW)).isEmpty();
        assertThat(EffectiveFees.resolveVoucherExclusions(List.of(), NOW)).isEmpty();
    }

    @Test
    void theMerchantsOwnRuleWins() {
        // findApplicable returns merchant-specific first; the merchant level is
        // the override, exactly as for the validity days.
        List<LoyaltyRule> rules = List.of(
                rule(MERCHANT, List.of(EXCLUDED_A)),
                rule(null, List.of(EXCLUDED_B)));

        assertThat(EffectiveFees.resolveVoucherExclusions(rules, NOW)).containsExactly(EXCLUDED_A);
    }

    @Test
    void theBrandStandardAppliesWhenTheMerchantSetsNone() {
        List<LoyaltyRule> rules = List.of(
                rule(MERCHANT, null),
                rule(null, List.of(EXCLUDED_B)));

        assertThat(EffectiveFees.resolveVoucherExclusions(rules, NOW)).containsExactly(EXCLUDED_B);
    }

    @Test
    void anEmptyMerchantListInheritsRatherThanClearing() {
        // "Not configured at this level", like a null voucherValidityDays. An
        // exclusion protects the ISSUER's own liability, so a level below must
        // not be able to switch the brand's off silently.
        List<LoyaltyRule> rules = List.of(
                rule(MERCHANT, List.of()),
                rule(null, List.of(EXCLUDED_B)));

        assertThat(EffectiveFees.resolveVoucherExclusions(rules, NOW)).containsExactly(EXCLUDED_B);
    }

    @Test
    void anInactiveRuleExcludesNothing() {
        LoyaltyRule off = rule(MERCHANT, List.of(EXCLUDED_A));
        off.setActive(false);

        assertThat(EffectiveFees.resolveVoucherExclusions(List.of(off), NOW)).isEmpty();
    }

    @Test
    void soDoesOneOutsideItsWindow() {
        // The shared timeValidRules filter: a rule that has stopped pricing has
        // stopped excluding, and one that has not started yet never did.
        LoyaltyRule expired = rule(MERCHANT, List.of(EXCLUDED_A));
        expired.setEndsAt(NOW.minus(1, ChronoUnit.DAYS));

        LoyaltyRule future = rule(MERCHANT, List.of(EXCLUDED_B));
        future.setStartsAt(NOW.plus(1, ChronoUnit.DAYS));

        assertThat(EffectiveFees.resolveVoucherExclusions(List.of(expired, future), NOW)).isEmpty();
    }

    @Test
    void nullsAndDuplicatesAreDroppedSoTheStampedListIsWhatItCompares() {
        List<UUID> messy = java.util.Arrays.asList(EXCLUDED_A, null, EXCLUDED_A, EXCLUDED_B);

        assertThat(EffectiveFees.resolveVoucherExclusions(List.of(rule(MERCHANT, messy)), NOW))
                .containsExactly(EXCLUDED_A, EXCLUDED_B);
    }

    @Test
    void aListOfOnlyNullsFallsThroughToTheBrandStandard() {
        // It cleans to empty, which means "not configured here" — not "nothing
        // is excluded", which would quietly drop the brand's own list.
        List<LoyaltyRule> rules = List.of(
                rule(MERCHANT, java.util.Arrays.asList((UUID) null, null)),
                rule(null, List.of(EXCLUDED_B)));

        assertThat(EffectiveFees.resolveVoucherExclusions(rules, NOW)).containsExactly(EXCLUDED_B);
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Campaign;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.CampaignRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * The create caps on rules, campaigns and merchants, and the bounded reads of
 * the earn path (2026-12-17, "Outage risks are bounded").
 */
class ConfigCapsTest {

    private static final LoyaltyProperties PROPS = new LoyaltyProperties(null, null, null, null, null, null, null);
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID ORG = UUID.randomUUID();

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LoyaltyMetrics metrics = new LoyaltyMetrics(registry);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void as(String role, UUID organizationId) {
        var auth = new UsernamePasswordAuthenticationToken("someone@example.com", null,
                List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(null, null, null, UUID.randomUUID(), organizationId, false));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private double refused(String kind) {
        var c = registry.find("loyalty.config.limit").tag("kind", kind).counter();
        return c == null ? -1 : c.count();
    }

    // ------------------------------------------------------------------ rules

    private RuleAdminService ruleAdmin(LoyaltyRuleRepository rules, CampaignRepository campaigns) {
        RuleAdminService s = new RuleAdminService(rules, campaigns, mock(MerchantService.class),
                mock(MerchantAuthz.class), PROPS);
        s.setCapacity(CapacityProperties.defaults());
        s.setMetrics(metrics);
        return s;
    }

    private static Dtos.RuleRequest rule() {
        return new Dtos.RuleRequest(MERCHANT, TransactionType.PURCHASE, BigDecimal.ONE, null, null, "MAIN",
                null, null, null, null, null);
    }

    @Test
    void theSeries_areRegisteredAtZero() {
        assertThat(refused("rule")).isZero();
        assertThat(refused("campaign")).isZero();
        assertThat(refused("merchant")).isZero();
    }

    @Test
    void aMerchantWith20ActiveRulesOfAType_getsA409_andNothingIsSaved() {
        as("ROLE_MERCHANT_ADMIN", ORG);
        LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);
        when(rules.countByTenantIdAndMerchantIdAndTransactionTypeAndActiveTrue(TENANT, MERCHANT,
                TransactionType.PURCHASE)).thenReturn(20L);

        assertThatThrownBy(() -> ruleAdmin(rules, mock(CampaignRepository.class)).createRule(TENANT, MERCHANT, rule()))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getCode()).isEqualTo("RULE_LIMIT_REACHED");
                    assertThat(e.getMessage()).isEqualTo(
                            "This merchant already has 20 active rules for PURCHASE. Deactivate one before adding another.");
                });
        verify(rules, never()).save(any());
        assertThat(refused("rule")).isEqualTo(1);
    }

    @Test
    void the19thIsSaved_andSuperAdminIsNeverCounted() {
        LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);
        when(rules.save(any(LoyaltyRule.class))).thenAnswer(i -> i.getArgument(0));
        when(rules.countByTenantIdAndMerchantIdAndTransactionTypeAndActiveTrue(any(), any(), any())).thenReturn(19L);
        as("ROLE_MERCHANT_ADMIN", ORG);
        ruleAdmin(rules, mock(CampaignRepository.class)).createRule(TENANT, MERCHANT, rule());

        when(rules.countByTenantIdAndMerchantIdAndTransactionTypeAndActiveTrue(any(), any(), any())).thenReturn(500L);
        as("ROLE_SUPER_ADMIN", null);
        ruleAdmin(rules, mock(CampaignRepository.class)).createRule(TENANT, MERCHANT, rule());
        verify(rules, Mockito.times(2)).save(any());
    }

    @Test
    void aCampaignCountsOnlyThoseNotEnded() {
        as("ROLE_MERCHANT_ADMIN", ORG);
        CampaignRepository campaigns = mock(CampaignRepository.class);
        when(campaigns.countByTenantIdAndMerchantIdAndActiveTrueAndEndsAtGreaterThanEqual(eq(TENANT), eq(MERCHANT),
                any(Instant.class))).thenReturn(20L);
        Dtos.CampaignRequest req = new Dtos.CampaignRequest(MERCHANT, "Double", new BigDecimal("2"), null,
                Instant.now(), Instant.now().plusSeconds(3600));

        assertThatThrownBy(() -> ruleAdmin(mock(LoyaltyRuleRepository.class), campaigns)
                .createCampaign(TENANT, MERCHANT, req))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("CAMPAIGN_LIMIT_REACHED");
                    assertThat(e.getMessage()).isEqualTo("This merchant already has 20 campaigns that have not "
                            + "ended. Wait for one to end before adding another.");
                });
        verify(campaigns, never()).save(any(Campaign.class));
        assertThat(refused("campaign")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ merchants

    private MerchantService merchants(MerchantRepository repo) {
        MerchantService s = new MerchantService(repo, mock(LoyaltyRuleRepository.class), PROPS,
                new SupportedCurrencies("USD", "USD"));
        s.setCapacity(CapacityProperties.defaults());
        s.setMetrics(metrics);
        return s;
    }

    private static Dtos.MerchantRequest merchantReq() {
        return new Dtos.MerchantRequest("Cafe 51", "F&B", "USD", Merchant.BillingCycle.MONTHLY, null, null);
    }

    @Test
    void the51stMerchantOfAnOrganization_isRefused_beforeItIsWritten() {
        as("ROLE_MERCHANT_ADMIN", ORG);
        MerchantRepository repo = mock(MerchantRepository.class);
        when(repo.countByOrganizationId(ORG)).thenReturn(50L);

        assertThatThrownBy(() -> merchants(repo).create(TENANT, merchantReq()))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getCode()).isEqualTo("MERCHANT_LIMIT_REACHED");
                    assertThat(e.getMessage()).isEqualTo(
                            "This business already has 50 merchants, the most allowed. Contact InnBucks to add more.");
                });
        verify(repo, never()).save(any());
        assertThat(refused("merchant")).isEqualTo(1);
    }

    @Test
    void the50thIsWritten_andSuperAdminIsExempt() {
        MerchantRepository repo = mock(MerchantRepository.class);
        when(repo.save(any(Merchant.class))).thenAnswer(i -> i.getArgument(0));
        when(repo.countByOrganizationId(ORG)).thenReturn(49L);
        as("ROLE_MERCHANT_ADMIN", ORG);
        merchants(repo).create(TENANT, merchantReq());

        as("ROLE_SUPER_ADMIN", null);
        merchants(repo).create(TENANT, new Dtos.MerchantRequest("Cafe 52", "F&B", "USD",
                Merchant.BillingCycle.MONTHLY, null, null));
        verify(repo, Mockito.times(2)).save(any());
    }

    // ------------------------------------------------------------------ the bounded reads

    @Test
    void findApplicable_readsAtMost100OfEachScope_merchantFirst_andNeverDropsTheTenantWideRules() {
        LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class,
                withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        List<LoyaltyRule> own = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            own.add(new LoyaltyRule());
        }
        LoyaltyRule global = new LoyaltyRule();
        Mockito.doReturn(own).when(rules).findApplicableOfMerchant(TENANT, MERCHANT, TransactionType.PURCHASE,
                PageRequest.of(0, CapacityProperties.APPLICABLE_FETCH_LIMIT));
        Mockito.doReturn(List.of(global)).when(rules).findApplicableTenantWide(TENANT, TransactionType.PURCHASE,
                PageRequest.of(0, CapacityProperties.APPLICABLE_FETCH_LIMIT));

        List<LoyaltyRule> applicable = rules.findApplicable(TENANT, MERCHANT, TransactionType.PURCHASE);

        assertThat(applicable).hasSize(101);
        assertThat(applicable.get(100)).isSameAs(global);
    }

    @Test
    void findApplicable_withNoMerchant_readsTheTenantWideRulesOnly() {
        LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class,
                withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        Mockito.doReturn(List.of()).when(rules).findApplicableTenantWide(any(), any(), any());

        rules.findApplicable(TENANT, null, TransactionType.PURCHASE);

        verify(rules, never()).findApplicableOfMerchant(any(), any(), any(), any());
    }

    @Test
    void findActive_isBounded() {
        CampaignRepository campaigns = mock(CampaignRepository.class,
                withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        Mockito.doReturn(List.of()).when(campaigns).findActiveBounded(any(), any(), any(), any(), any());
        Instant now = Instant.now();

        campaigns.findActive(TENANT, MERCHANT, TransactionType.PURCHASE, now);

        verify(campaigns).findActiveBounded(TENANT, MERCHANT, TransactionType.PURCHASE, now,
                PageRequest.of(0, CapacityProperties.APPLICABLE_FETCH_LIMIT));
    }

    @Test
    void theCreateCaps_mayNotExceedWhatTheEarnPathReads() {
        assertThatThrownBy(() -> new CapacityProperties(null, null, null, null, null, null, 101, null, null, null,
                null, null, null, null, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-active-rules");
    }
}

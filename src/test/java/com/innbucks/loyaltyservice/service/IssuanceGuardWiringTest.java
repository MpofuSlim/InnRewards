package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.IssuanceProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Campaign;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.QrToken;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.CampaignRepository;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.QrTokenRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Where the issuance limits run (2026-12-16), and that an ENFORCED refusal comes
 * before anything is written: the earn's row, any wallet, a QR token, a rule, a
 * campaign, a merchant. WATCH lets the same request through untouched. The
 * checks themselves are {@code IssuanceGuardTest}.
 */
class IssuanceGuardWiringTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID SHOP = UUID.randomUUID();
    private static final UUID CASHIER = UUID.randomUUID();

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LoyaltyMetrics metrics = new LoyaltyMetrics(registry);
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);

    private IssuanceGuard guard(LimitMode mode) {
        return new IssuanceGuard(new IssuanceProperties(mode, mode, null, mode, null, mode, null, mode, null,
                null, null, null), transactions, metrics);
    }

    private double count(String check, String outcome) {
        return registry.get("loyalty.issuance.limit").tag("check", check).tag("outcome", outcome).counter().count();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void authenticate(String role, UUID merchantId, UUID shopId, UUID userId) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(merchantId, shopId, null, userId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LoyaltyException.class,
                e -> assertThat(e.getCode()).isEqualTo(code));
    }

    // ================================================================ the earn

    @Nested
    @DisplayName("TransactionService.post: the one chokepoint every earn passes")
    class Earn {

        private final UserService users = mock(UserService.class);
        private final MerchantService merchants = mock(MerchantService.class);
        private final WalletService walletService = mock(WalletService.class);
        private final RulesEngine rulesEngine = mock(RulesEngine.class);
        private final LoyaltyMetrics earnMetrics = mock(LoyaltyMetrics.class);

        private final TransactionService service = new TransactionService(transactions, users, merchants,
                walletService, rulesEngine, earnMetrics, mock(MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null), mock(FraudService.class),
                mock(StaffRegistry.class), new SupportedCurrencies("USD", "USD"),
                new ExchangeRateService(mock(ExchangeRateRepository.class), new SupportedCurrencies("USD", "USD"),
                        new BigDecimal("25")),
                new MerchantAuthz(mock(MerchantRepository.class), mock(ShopRepository.class)));

        @BeforeEach
        void seed() {
            authenticate("ROLE_SHOP_USER", MERCHANT, SHOP, CASHIER);
            Merchant m = mock(Merchant.class);
            when(m.getStatus()).thenReturn(Merchant.Status.ACTIVE);
            when(m.getId()).thenReturn(MERCHANT);
            when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(m);
            LoyaltyUser u = mock(LoyaltyUser.class);
            when(u.getId()).thenReturn(UUID.randomUUID());
            when(u.getPhoneNumber()).thenReturn("+263772000000");
            when(users.findOrCreatePending(eq(TENANT), any(), eq(MERCHANT))).thenReturn(u);
            when(transactions.findMerchantReference(any(), any())).thenReturn(Optional.empty());
            Wallet w = new Wallet();
            w.setId(UUID.randomUUID());
            when(walletService.mainWallet(any())).thenReturn(w);
            when(walletService.apply(any(), any(), any(), any(), any())).thenReturn(BigDecimal.TEN);
        }

        private Dtos.TransactionRequest earn(TransactionType type, String amount) {
            return new Dtos.TransactionRequest(null, null, "+263772000000", type, new BigDecimal(amount), null,
                    "RCT-" + UUID.randomUUID());
        }

        private void priced(String points, String rate) {
            when(rulesEngine.evaluate(any(), any(), any(), any())).thenReturn(new RulesEngine.Evaluation(
                    new BigDecimal(points), UUID.randomUUID(), null, "MAIN",
                    rate == null ? null : new BigDecimal(rate)));
        }

        private void assertNothingWritten() {
            verify(transactions, never()).saveAndFlush(any());
            verify(transactions, never()).save(any());
            verify(walletService, never()).mainWallet(any());
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
            verify(earnMetrics, never()).incTransactionPosted(any());
        }

        @Test
        void enforce_aTransferTypedEarn_isRefusedBeforeAnyWrite() {
            service.setIssuanceGuard(guard(LimitMode.ENFORCE));
            priced("50", "1");

            assertCode(() -> service.post(TENANT, MERCHANT, earn(TransactionType.TRANSFER, "50"), SHOP,
                    EarnChannel.TYPED_PHONE), "EARN_TYPE_NOT_ALLOWED");
            assertNothingWritten();
            assertThat(count("type", "refused")).isEqualTo(1);
        }

        @Test
        void enforce_aSaleAboveTheCeiling_isRefusedBeforeAnyWrite() {
            service.setIssuanceGuard(guard(LimitMode.ENFORCE));
            priced("20000", "1");

            assertCode(() -> service.post(TENANT, MERCHANT, earn(TransactionType.PURCHASE, "20000"), SHOP,
                    EarnChannel.TYPED_PHONE), "SALE_AMOUNT_TOO_LARGE");
            assertNothingWritten();
        }

        @Test
        void enforce_tooManyPointsOrTooRichARate_isRefusedBeforeAnyWrite() {
            service.setIssuanceGuard(guard(LimitMode.ENFORCE));
            priced("5000000", "100000");

            assertCode(() -> service.post(TENANT, MERCHANT, earn(TransactionType.PURCHASE, "50"), SHOP,
                    EarnChannel.TYPED_PHONE), "EARN_TOO_LARGE");
            assertNothingWritten();

            priced("500", "5000");
            assertCode(() -> service.post(TENANT, MERCHANT, earn(TransactionType.PURCHASE, "0.10"), SHOP,
                    EarnChannel.TYPED_PHONE), "EARN_RATE_TOO_HIGH");
            assertNothingWritten();
        }

        @Test
        void enforce_aBudgetReached_is429BeforeAnyWrite() {
            service.setIssuanceGuard(guard(LimitMode.ENFORCE));
            priced("50", "1");
            when(transactions.sumIssuedByPosterSince(eq(CASHIER), any(), any())).thenReturn(new BigDecimal("1999990"));

            assertThatThrownBy(() -> service.post(TENANT, MERCHANT, earn(TransactionType.PURCHASE, "50"), SHOP,
                    EarnChannel.TYPED_PHONE))
                    .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                        assertThat(e.getStatus().value()).isEqualTo(429);
                        assertThat(e.getCode()).isEqualTo("ISSUANCE_LIMIT_REACHED");
                    });
            assertNothingWritten();
            assertThat(count("poster_budget", "refused")).isEqualTo(1);
        }

        @Test
        void watch_theSameEarns_goThrough_andAreCounted() {
            service.setIssuanceGuard(guard(LimitMode.WATCH));
            priced("50", "1");

            service.post(TENANT, MERCHANT, earn(TransactionType.TRANSFER, "50"), SHOP, EarnChannel.TYPED_PHONE);

            verify(transactions).saveAndFlush(any());
            verify(walletService).apply(any(), eq(new BigDecimal("50")), any(), any(), any());
            assertThat(count("type", "would_refuse")).isEqualTo(1);
            assertThat(count("type", "refused")).isZero();
        }

        @Test
        @DisplayName("the guard sees the priced earn and the TOKEN's poster, after the rules engine")
        void theGuardSeesThePricedEarn_andTheTokensPoster() {
            IssuanceGuard spy = mock(IssuanceGuard.class);
            service.setIssuanceGuard(spy);
            priced("100", "2");

            service.post(TENANT, MERCHANT, earn(TransactionType.PURCHASE, "50"), SHOP, EarnChannel.TYPED_PHONE);

            ArgumentCaptor<IssuanceGuard.Earn> seen = ArgumentCaptor.forClass(IssuanceGuard.Earn.class);
            var order = org.mockito.Mockito.inOrder(rulesEngine, spy, transactions);
            order.verify(rulesEngine).evaluate(any(), any(), any(), any());
            order.verify(spy).check(seen.capture());
            order.verify(transactions).saveAndFlush(any());
            assertThat(seen.getValue()).isEqualTo(new IssuanceGuard.Earn(TENANT, MERCHANT, SHOP, CASHIER,
                    TransactionType.PURCHASE, new BigDecimal("50.0000"), new BigDecimal("100"),
                    new BigDecimal("2")));
        }

        @Test
        void aServerToServerEarn_hasNoPoster() {
            SecurityContextHolder.clearContext();
            IssuanceGuard spy = mock(IssuanceGuard.class);
            service.setIssuanceGuard(spy);
            priced("10", "1");

            service.post(TENANT, MERCHANT, earn(TransactionType.PURCHASE, "10"), null, EarnChannel.CHECKOUT_S2S);

            ArgumentCaptor<IssuanceGuard.Earn> seen = ArgumentCaptor.forClass(IssuanceGuard.Earn.class);
            verify(spy).check(seen.capture());
            assertThat(seen.getValue().posterId()).isNull();
            assertThat(seen.getValue().shopId()).isNull();
        }
    }

    // ================================================================ the rate

    @Test
    @DisplayName("the rules engine reports the rate it priced at, and the points are what they were")
    void theRulesEngineReportsItsRate_withoutChangingThePoints() {
        LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);
        CampaignRepository campaigns = mock(CampaignRepository.class);
        LoyaltyRule rule = new LoyaltyRule();
        rule.setTenantId(TENANT);
        rule.setTransactionType(TransactionType.PURCHASE);
        rule.setPointsPerUnit(new BigDecimal("1000"));
        rule.setMultiplier(new BigDecimal("100"));
        rule.setMaxPointsPerTxn(new BigDecimal("5000"));
        Campaign c = new Campaign();
        c.setMultiplier(new BigDecimal("100"));
        when(rules.findApplicable(TENANT, MERCHANT, TransactionType.PURCHASE)).thenReturn(List.of(rule));
        when(campaigns.findActive(eq(TENANT), eq(MERCHANT), eq(TransactionType.PURCHASE), any()))
                .thenReturn(List.of(c));

        var eval = new RulesEngine(rules, campaigns).evaluate(TENANT, MERCHANT, TransactionType.PURCHASE,
                new BigDecimal("1.00"));

        // 10^7 points a USD, capped by the rule to 5000: the cap applies to the
        // points, never to the reported rate.
        assertThat(eval.effectiveRate()).isEqualByComparingTo("10000000");
        assertThat(eval.points()).isEqualByComparingTo("5000");

        when(campaigns.findActive(any(), any(), any(), any())).thenReturn(List.of());
        rule.setMaxPointsPerTxn(null);
        rule.setPointsPerUnit(new BigDecimal("1.5"));
        rule.setMultiplier(new BigDecimal("2"));
        var plain = new RulesEngine(rules, campaigns).evaluate(TENANT, MERCHANT, TransactionType.PURCHASE,
                new BigDecimal("10.33"));
        assertThat(plain.effectiveRate()).isEqualByComparingTo("3");
        assertThat(plain.points()).isEqualByComparingTo("30");   // 10.33 x 3 = 30.99, floored as always
    }

    @Test
    void noRuleOrBelowTheFloor_reportsNoRate() {
        LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);
        CampaignRepository campaigns = mock(CampaignRepository.class);
        when(rules.findApplicable(any(), any(), any())).thenReturn(List.of());
        assertThat(new RulesEngine(rules, campaigns).evaluate(TENANT, MERCHANT, TransactionType.PURCHASE,
                BigDecimal.TEN).effectiveRate()).isNull();

        LoyaltyRule rule = new LoyaltyRule();
        rule.setTenantId(TENANT);
        rule.setPointsPerUnit(BigDecimal.ONE);
        rule.setMultiplier(BigDecimal.ONE);
        rule.setMinTransactionAmount(new BigDecimal("5"));
        when(rules.findApplicable(any(), any(), any())).thenReturn(List.of(rule));
        assertThat(new RulesEngine(rules, campaigns).evaluate(TENANT, MERCHANT, TransactionType.PURCHASE,
                BigDecimal.ONE).effectiveRate()).isNull();
    }

    // ================================================================ the set-ups

    @Nested
    @DisplayName("set-ups of an earn: a merchant QR, a rule, a campaign, an onboarding rule")
    class SetUps {

        private final QrTokenRepository qrs = mock(QrTokenRepository.class);
        private final MerchantRepository merchantRepo = mock(MerchantRepository.class);
        private final TransferService transferService = mock(TransferService.class);
        private final QrService qrService = new QrService(qrs, mock(TransactionService.class), transferService,
                mock(FraudService.class), mock(UserService.class),
                new MerchantAuthz(merchantRepo, mock(ShopRepository.class)), mock(StaffRegistry.class),
                new LoyaltyProperties(null, new LoyaltyProperties.Qr(
                        "unit-test-qr-secret-unit-test-qr-secret-unit-test", 300), null, null, null, null, null),
                new SupportedCurrencies("USD", "USD"));

        private final LoyaltyRuleRepository rules = mock(LoyaltyRuleRepository.class);
        private final CampaignRepository campaigns = mock(CampaignRepository.class);
        private final RuleAdminService ruleAdmin = new RuleAdminService(rules, campaigns,
                mock(MerchantService.class), mock(MerchantAuthz.class),
                new LoyaltyProperties(null, null, null, null, null, null, null));

        private final MerchantService merchantService = new MerchantService(merchantRepo, rules,
                new LoyaltyProperties(null, null, null, null, null, null, null),
                new SupportedCurrencies("USD", "USD"));

        @BeforeEach
        void seed() {
            authenticate("ROLE_SUPER_ADMIN", null, null, UUID.randomUUID());
            Merchant m = new Merchant();
            m.setId(MERCHANT);
            m.setTenantId(TENANT);
            when(merchantRepo.findById(MERCHANT)).thenReturn(Optional.of(m));
            when(qrs.save(any())).thenAnswer(i -> i.getArgument(0));
            when(rules.save(any())).thenAnswer(i -> i.getArgument(0));
            when(campaigns.save(any())).thenAnswer(i -> i.getArgument(0));
            when(merchantRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        }

        private Dtos.QrIssueRequest merchantQr(TransactionType type) {
            return new Dtos.QrIssueRequest(QrToken.SourceType.MERCHANT, MERCHANT, type, new BigDecimal("10"),
                    "USD", null);
        }

        private static Dtos.RuleRequest rule(TransactionType type) {
            return new Dtos.RuleRequest(null, type, BigDecimal.ONE, null, null, "MAIN", null, null, null, null,
                    null);
        }

        private static Dtos.CampaignRequest campaign(TransactionType type) {
            return new Dtos.CampaignRequest(null, "Double " + UUID.randomUUID(), new BigDecimal("2"), type,
                    Instant.now(), Instant.now().plusSeconds(3600));
        }

        private static Dtos.MerchantRequest onboarding(TransactionType type) {
            return new Dtos.MerchantRequest("Shop " + UUID.randomUUID(), "Retail", "USD",
                    Merchant.BillingCycle.MONTHLY, null, null,
                    new Dtos.MerchantRuleOverride(type, BigDecimal.ONE, null, null, null, null, null, null));
        }

        @Test
        void enforce_refusesEachSetUp_beforeItIsSaved() {
            IssuanceGuard enforce = guard(LimitMode.ENFORCE);
            qrService.setIssuanceGuard(enforce);
            ruleAdmin.setIssuanceGuard(enforce);
            merchantService.setIssuanceGuard(enforce);

            assertCode(() -> qrService.issue(TENANT, merchantQr(TransactionType.TRANSFER)), "EARN_TYPE_NOT_ALLOWED");
            assertCode(() -> ruleAdmin.createRule(TENANT, null, rule(TransactionType.REDEMPTION)),
                    "EARN_TYPE_NOT_ALLOWED");
            assertCode(() -> ruleAdmin.createCampaign(TENANT, null, campaign(TransactionType.ADJUSTMENT)),
                    "EARN_TYPE_NOT_ALLOWED");
            assertCode(() -> merchantService.create(TENANT, onboarding(TransactionType.TRANSFER)),
                    "EARN_TYPE_NOT_ALLOWED");

            verify(qrs, never()).save(any());
            verify(rules, never()).save(any());
            verify(campaigns, never()).save(any());
            verify(merchantRepo, never()).save(any());
            assertThat(count("type", "refused")).isEqualTo(4);
        }

        @Test
        void watch_letsEachSetUpThrough_andCountsIt() {
            IssuanceGuard watch = guard(LimitMode.WATCH);
            qrService.setIssuanceGuard(watch);
            ruleAdmin.setIssuanceGuard(watch);
            merchantService.setIssuanceGuard(watch);

            qrService.issue(TENANT, merchantQr(TransactionType.TRANSFER));
            ruleAdmin.createRule(TENANT, null, rule(TransactionType.REDEMPTION));
            ruleAdmin.createCampaign(TENANT, null, campaign(TransactionType.ADJUSTMENT));
            merchantService.create(TENANT, onboarding(TransactionType.TRANSFER));

            verify(qrs).save(any());
            verify(rules, org.mockito.Mockito.times(2)).save(any());   // the rule + the onboarding rule
            verify(campaigns).save(any());
            assertThat(count("type", "would_refuse")).isEqualTo(4);
        }

        @Test
        void enforce_leavesEarningTypes_andATypelessCampaign_alone() {
            IssuanceGuard enforce = guard(LimitMode.ENFORCE);
            qrService.setIssuanceGuard(enforce);
            ruleAdmin.setIssuanceGuard(enforce);
            merchantService.setIssuanceGuard(enforce);

            qrService.issue(TENANT, merchantQr(TransactionType.QR_PAY));
            ruleAdmin.createRule(TENANT, null, rule(TransactionType.PURCHASE));
            ruleAdmin.createCampaign(TENANT, null, campaign(null));
            merchantService.create(TENANT, onboarding(null));   // defaults to PURCHASE

            assertThat(count("type", "refused")).isZero();
        }

        @Test
        @DisplayName("a USER (transfer) QR's type earns nothing and is never type-checked")
        void aTransferQr_isNotTypeChecked() {
            qrService.setIssuanceGuard(guard(LimitMode.ENFORCE));
            LoyaltyUser sender = mock(LoyaltyUser.class);
            UserService users = mock(UserService.class);
            QrService withUsers = new QrService(qrs, mock(TransactionService.class), transferService,
                    mock(FraudService.class), users, new MerchantAuthz(merchantRepo, mock(ShopRepository.class)),
                    mock(StaffRegistry.class),
                    new LoyaltyProperties(null, new LoyaltyProperties.Qr(
                            "unit-test-qr-secret-unit-test-qr-secret-unit-test", 300), null, null, null, null,
                            null),
                    new SupportedCurrencies("USD", "USD"));
            withUsers.setIssuanceGuard(guard(LimitMode.ENFORCE));
            UUID senderId = UUID.randomUUID();
            when(users.require(TENANT, senderId)).thenReturn(sender);

            withUsers.issue(TENANT, new Dtos.QrIssueRequest(QrToken.SourceType.USER, senderId,
                    TransactionType.TRANSFER, new BigDecimal("10"), "USD", null));

            verify(qrs).save(any());
            verify(transferService).requireTransferable(new BigDecimal("10"));
            assertThat(count("type", "refused")).isZero();
        }
    }
}

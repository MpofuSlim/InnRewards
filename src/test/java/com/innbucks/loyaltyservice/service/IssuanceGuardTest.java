package com.innbucks.loyaltyservice.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.innbucks.loyaltyservice.config.IssuanceProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The issuance limits (2026-12-16), each check in its three modes: OFF reads and
 * counts nothing, WATCH counts {@code would_refuse} and lets the earn through,
 * ENFORCE counts {@code refused} and throws the documented code and message.
 * The wiring (refused before any write) is {@code IssuanceGuardWiringTest}; the
 * budget sums against Postgres are {@code IssuanceBudgetPostgresIT}.
 */
class IssuanceGuardTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID SHOP = UUID.randomUUID();
    private static final UUID POSTER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LoyaltyMetrics metrics = new LoyaltyMetrics(registry);
    private final MutableClock clock = new MutableClock(NOW);

    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void captureLogs() {
        logger = (Logger) LoggerFactory.getLogger(IssuanceGuard.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------------ helpers

    /** Every check in {@code mode}, the shipped numbers. */
    private IssuanceGuard guard(LimitMode mode) {
        return new IssuanceGuard(new IssuanceProperties(mode, mode, null, mode, null, mode, null, mode, null,
                null, null, null), transactions, metrics, clock);
    }

    private IssuanceGuard guard(IssuanceProperties props) {
        return new IssuanceGuard(props, transactions, metrics, clock);
    }

    private static IssuanceGuard.Earn earn(TransactionType type, String baseAmount, String points, String rate) {
        return new IssuanceGuard.Earn(TENANT, MERCHANT, SHOP, POSTER, type,
                baseAmount == null ? null : new BigDecimal(baseAmount),
                points == null ? null : new BigDecimal(points),
                rate == null ? null : new BigDecimal(rate));
    }

    /** An ordinary earn every check lets through: $10 at 1 point per dollar. */
    private static IssuanceGuard.Earn ordinary() {
        return earn(TransactionType.PURCHASE, "10.0000", "10", "1");
    }

    private double count(String check, String outcome) {
        return registry.get("loyalty.issuance.limit").tag("check", check).tag("outcome", outcome).counter().count();
    }

    private List<ILoggingEvent> warnings() {
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
    }

    private void issuedInWindow(String poster, String shop, String merchant) {
        when(transactions.sumIssuedByPosterSince(eq(POSTER), any(), any())).thenReturn(new BigDecimal(poster));
        when(transactions.sumIssuedAtShopSince(eq(TENANT), eq(SHOP), any(), any())).thenReturn(new BigDecimal(shop));
        when(transactions.sumIssuedByMerchantSince(eq(MERCHANT), any(), any())).thenReturn(new BigDecimal(merchant));
    }

    private static void assertRefused(Runnable call, int status, String code, String message) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LoyaltyException.class, e -> {
            assertThat(e.getStatus().value()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
            assertThat(e.getMessage()).isEqualTo(message);
        });
    }

    // ------------------------------------------------------------------ metrics

    @Test
    @DisplayName("every check x outcome series exists at 0 from startup")
    void everySeriesIsRegisteredAtZero() {
        for (String check : List.of("type", "sale_ceiling", "points_ceiling", "rate_ceiling", "poster_budget",
                "shop_budget", "merchant_budget")) {
            for (String outcome : List.of("would_refuse", "refused")) {
                assertThat(count(check, outcome)).as("%s %s", check, outcome).isZero();
            }
        }
    }

    // ------------------------------------------------------------------ OFF

    @Test
    @DisplayName("OFF: every check crossed at once, and nothing is read, counted or logged")
    void off_checksNothing() {
        IssuanceGuard g = guard(LimitMode.OFF);

        assertThatCode(() -> g.check(earn(TransactionType.TRANSFER, "999999", "99999999", "100000")))
                .doesNotThrowAnyException();
        assertThatCode(() -> g.checkEarnType(TransactionType.REDEMPTION, TENANT, MERCHANT, "rule"))
                .doesNotThrowAnyException();

        verifyNoInteractions(transactions);
        assertThat(registry.get("loyalty.issuance.limit").counters())
                .allSatisfy(c -> assertThat(c.count()).isZero());
        assertThat(warnings()).isEmpty();
    }

    @Test
    void theHandBuiltGuard_isAllOff() {
        IssuanceGuard g = IssuanceGuard.off();
        assertThatCode(() -> g.check(earn(TransactionType.ADJUSTMENT, "1000000", "1000000000", "1000000")))
                .doesNotThrowAnyException();
        assertThat(g.properties()).isEqualTo(IssuanceProperties.allOff());
    }

    // ------------------------------------------------------------------ type

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"TRANSFER", "REDEMPTION", "ADJUSTMENT"})
    void watch_aNonEarningType_isCounted_andTheEarnGoesOn(TransactionType type) {
        guard(LimitMode.WATCH).check(earn(type, "10", "10", "1"));

        assertThat(count("type", "would_refuse")).isEqualTo(1);
        assertThat(count("type", "refused")).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"TRANSFER", "REDEMPTION", "ADJUSTMENT"})
    void enforce_aNonEarningType_is400EarnTypeNotAllowed(TransactionType type) {
        assertRefused(() -> guard(LimitMode.ENFORCE).check(earn(type, "10", "0", null)),
                400, "EARN_TYPE_NOT_ALLOWED", "This transaction type can't earn points.");
        assertThat(count("type", "refused")).isEqualTo(1);
        // Refused at the first check: no budget query ran.
        verifyNoInteractions(transactions);
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"TRANSFER", "REDEMPTION", "ADJUSTMENT"},
            mode = EnumSource.Mode.EXCLUDE)
    void enforce_everyEarningType_passesTheTypeCheck(TransactionType type) {
        issuedInWindow("0", "0", "0");
        assertThatCode(() -> guard(LimitMode.ENFORCE).check(earn(type, "10", "10", "1")))
                .doesNotThrowAnyException();
        assertThat(count("type", "refused")).isZero();
    }

    @Test
    void theNonEarningSet_isExactlyTheThree_andTheBudgetsBindTheirNames() {
        assertThat(IssuanceGuard.NON_EARNING_TYPES).containsExactlyInAnyOrder(
                TransactionType.TRANSFER, TransactionType.REDEMPTION, TransactionType.ADJUSTMENT);
        assertThat(IssuanceGuard.NON_EARNING_TYPE_NAMES)
                .containsExactly("ADJUSTMENT", "REDEMPTION", "TRANSFER");
    }

    @Test
    @DisplayName("set-up type check (merchant QR, rule, campaign): same mode, metric and refusal")
    void theSetUpTypeCheck() {
        guard(LimitMode.WATCH).checkEarnType(TransactionType.TRANSFER, TENANT, MERCHANT, "rule");
        assertThat(count("type", "would_refuse")).isEqualTo(1);

        assertRefused(() -> guard(LimitMode.ENFORCE).checkEarnType(TransactionType.ADJUSTMENT, TENANT, null,
                "campaign"), 400, "EARN_TYPE_NOT_ALLOWED", "This transaction type can't earn points.");
        assertThat(count("type", "refused")).isEqualTo(1);

        // An earning type, and a campaign with no type, are never counted.
        guard(LimitMode.ENFORCE).checkEarnType(TransactionType.QR_PAY, TENANT, MERCHANT, "merchant QR");
        guard(LimitMode.ENFORCE).checkEarnType(null, TENANT, MERCHANT, "campaign");
        assertThat(count("type", "refused")).isEqualTo(1);
        verifyNoInteractions(transactions);
    }

    // ------------------------------------------------------------------ sale ceiling

    @Test
    void saleCeiling_watchCounts_enforceRefuses_andTheCeilingItselfPasses() {
        issuedInWindow("0", "0", "0");
        guard(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "10000.0000", "10", "1"));
        assertThat(count("sale_ceiling", "refused")).isZero();

        guard(LimitMode.WATCH).check(earn(TransactionType.PURCHASE, "10000.0001", "10", "1"));
        assertThat(count("sale_ceiling", "would_refuse")).isEqualTo(1);

        assertRefused(() -> guard(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "10000.0001", "10", "1")),
                400, "SALE_AMOUNT_TOO_LARGE", "This sale is above the largest amount that can earn points.");
        assertThat(count("sale_ceiling", "refused")).isEqualTo(1);
    }

    @Test
    void saleCeiling_readsTheBaseAmount_soAConfiguredCeilingApplies() {
        IssuanceGuard g = guard(new IssuanceProperties(LimitMode.OFF, LimitMode.ENFORCE, new BigDecimal("50"),
                LimitMode.OFF, null, LimitMode.OFF, null, LimitMode.OFF, null, null, null, null));
        g.check(earn(TransactionType.PURCHASE, "50", "50", "1"));
        assertRefused(() -> g.check(earn(TransactionType.PURCHASE, "50.01", "50", "1")),
                400, "SALE_AMOUNT_TOO_LARGE", "This sale is above the largest amount that can earn points.");
    }

    // ------------------------------------------------------------------ points ceiling

    @Test
    void pointsCeiling_watchCounts_enforceRefuses() {
        issuedInWindow("0", "0", "0");
        guard(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "100", "1000000", "1"));
        assertThat(count("points_ceiling", "refused")).isZero();

        IssuanceGuard watch = guard(new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.WATCH,
                null, LimitMode.OFF, null, LimitMode.OFF, null, null, null, null));
        watch.check(earn(TransactionType.PURCHASE, "100", "1000001", "1"));
        assertThat(count("points_ceiling", "would_refuse")).isEqualTo(1);

        IssuanceGuard enforce = guard(new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.ENFORCE,
                null, LimitMode.OFF, null, LimitMode.OFF, null, null, null, null));
        assertRefused(() -> enforce.check(earn(TransactionType.PURCHASE, "100", "1000001", "1")),
                400, "EARN_TOO_LARGE", "This sale earns more points than one sale may.");
        assertThat(count("points_ceiling", "refused")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ rate ceiling

    @Test
    void rateCeiling_watchCounts_enforceRefuses_andNoRateIsNoCheck() {
        IssuanceGuard watch = guard(new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.OFF,
                null, LimitMode.WATCH, null, LimitMode.OFF, null, null, null, null));
        watch.check(earn(TransactionType.PURCHASE, "1", "1000", "1000"));
        assertThat(count("rate_ceiling", "would_refuse")).isZero();
        watch.check(earn(TransactionType.PURCHASE, "1", "1000", "1000.000001"));
        assertThat(count("rate_ceiling", "would_refuse")).isEqualTo(1);

        IssuanceGuard enforce = guard(new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.OFF,
                null, LimitMode.ENFORCE, null, LimitMode.OFF, null, null, null, null));
        assertRefused(() -> enforce.check(earn(TransactionType.PURCHASE, "1", "10000", "10000")),
                400, "EARN_RATE_TOO_HIGH", "The points rate for this sale is above the allowed maximum.");
        // No rate applied (below the floor, no rule): nothing to compare.
        enforce.check(earn(TransactionType.PURCHASE, "1", "0", null));
        assertThat(count("rate_ceiling", "refused")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ budgets

    private IssuanceGuard budgets(LimitMode mode) {
        return guard(new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.OFF, null,
                LimitMode.OFF, null, mode, null, null, null, null));
    }

    @Test
    @DisplayName("OFF budgets run no sum at all")
    void budgetsOff_runNoQuery() {
        budgets(LimitMode.OFF).check(earn(TransactionType.PURCHASE, "10", "5000000", "1"));
        verifyNoInteractions(transactions);
    }

    @Test
    @DisplayName("an earn that issues nothing cannot pass a budget: no sum")
    void aZeroPointEarn_runsNoSum() {
        budgets(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "1", "0", null));
        budgets(LimitMode.ENFORCE).check(earn(TransactionType.REFUND, "1", "0", null));
        verifyNoInteractions(transactions);
    }

    @Test
    void watch_eachBudgetCrossed_isCountedOnItsOwn_andTheEarnGoesOn() {
        issuedInWindow("1999999", "1999999", "19999999");
        budgets(LimitMode.WATCH).check(earn(TransactionType.PURCHASE, "10", "2", "1"));

        assertThat(count("poster_budget", "would_refuse")).isEqualTo(1);
        assertThat(count("shop_budget", "would_refuse")).isEqualTo(1);
        assertThat(count("merchant_budget", "would_refuse")).isEqualTo(1);
    }

    @Test
    void exactlyTheBudget_passes() {
        issuedInWindow("1999998", "1999998", "19999998");
        budgets(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "10", "2", "1"));
        assertThat(count("poster_budget", "refused") + count("shop_budget", "refused")
                + count("merchant_budget", "refused")).isZero();
    }

    @Test
    void enforce_thePosterBudget_is429_withTheOneMessage() {
        issuedInWindow("1999999", "0", "0");
        assertRefused(() -> budgets(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "10", "2", "1")),
                429, "ISSUANCE_LIMIT_REACHED",
                "This shop has issued the most points allowed for now. Please try again later.");
        assertThat(count("poster_budget", "refused")).isEqualTo(1);
    }

    @Test
    void enforce_theShopAndMerchantBudgets_say429Too_andTheMetricSaysWhich() {
        issuedInWindow("0", "1999999", "0");
        assertRefused(() -> budgets(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "10", "2", "1")),
                429, "ISSUANCE_LIMIT_REACHED",
                "This shop has issued the most points allowed for now. Please try again later.");
        assertThat(count("shop_budget", "refused")).isEqualTo(1);

        issuedInWindow("0", "0", "19999999");
        assertRefused(() -> budgets(LimitMode.ENFORCE).check(earn(TransactionType.PURCHASE, "10", "2", "1")),
                429, "ISSUANCE_LIMIT_REACHED",
                "This shop has issued the most points allowed for now. Please try again later.");
        assertThat(count("merchant_budget", "refused")).isEqualTo(1);
    }

    @Test
    @DisplayName("no poster (S2S) and no shop: those sums are skipped, the merchant's still runs")
    void aServerToServerEarn_skipsThePosterAndShopSums() {
        when(transactions.sumIssuedByMerchantSince(eq(MERCHANT), any(), any())).thenReturn(BigDecimal.ZERO);
        budgets(LimitMode.ENFORCE).check(new IssuanceGuard.Earn(TENANT, MERCHANT, null, null,
                TransactionType.PURCHASE, new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ONE));

        verify(transactions, never()).sumIssuedByPosterSince(any(), any(), any());
        verify(transactions, never()).sumIssuedAtShopSince(any(), any(), any(), any());
        verify(transactions).sumIssuedByMerchantSince(eq(MERCHANT), any(), any());
    }

    @Test
    void theSumsAreTakenOverTheConfiguredWindow_andExcludeTheNonEarningTypes() {
        IssuanceGuard g = guard(new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.OFF, null,
                LimitMode.OFF, null, LimitMode.WATCH, Duration.ofHours(6), null, null, null));
        issuedInWindow("0", "0", "0");
        g.check(ordinary());

        Instant since = NOW.minus(Duration.ofHours(6));
        verify(transactions).sumIssuedByPosterSince(POSTER, since, IssuanceGuard.NON_EARNING_TYPE_NAMES);
        verify(transactions).sumIssuedAtShopSince(TENANT, SHOP, since, IssuanceGuard.NON_EARNING_TYPE_NAMES);
        verify(transactions).sumIssuedByMerchantSince(MERCHANT, since, IssuanceGuard.NON_EARNING_TYPE_NAMES);
    }

    @Test
    void aNullSum_isZero() {
        // Mockito's default for BigDecimal is null: read as nothing issued.
        assertThatCode(() -> budgets(LimitMode.ENFORCE).check(ordinary())).doesNotThrowAnyException();
    }

    @Test
    void theConfiguredBudgetsApply() {
        IssuanceGuard g = guard(new IssuanceProperties(LimitMode.OFF, LimitMode.OFF, null, LimitMode.OFF, null,
                LimitMode.OFF, null, LimitMode.ENFORCE, null, new BigDecimal("100"), new BigDecimal("1000"),
                new BigDecimal("10000")));
        issuedInWindow("90", "0", "0");
        g.check(earn(TransactionType.PURCHASE, "10", "10", "1"));
        assertRefused(() -> g.check(earn(TransactionType.PURCHASE, "11", "11", "1")),
                429, "ISSUANCE_LIMIT_REACHED",
                "This shop has issued the most points allowed for now. Please try again later.");
    }

    // ------------------------------------------------------------------ ordering

    @Test
    @DisplayName("mixed modes: a watched check is counted, then an enforced one refuses")
    void aWatchedCheckIsCounted_thenAnEnforcedOneRefuses() {
        IssuanceGuard g = guard(new IssuanceProperties(LimitMode.WATCH, LimitMode.ENFORCE, null, LimitMode.OFF,
                null, LimitMode.OFF, null, LimitMode.OFF, null, null, null, null));
        assertRefused(() -> g.check(earn(TransactionType.TRANSFER, "20000", "10", "1")),
                400, "SALE_AMOUNT_TOO_LARGE", "This sale is above the largest amount that can earn points.");
        assertThat(count("type", "would_refuse")).isEqualTo(1);
        assertThat(count("sale_ceiling", "refused")).isEqualTo(1);
    }

    @Test
    void anOrdinaryEarn_isNeverCounted_inAnyMode() {
        issuedInWindow("0", "0", "0");
        for (LimitMode mode : LimitMode.values()) {
            guard(mode).check(ordinary());
        }
        assertThat(registry.get("loyalty.issuance.limit").counters())
                .allSatisfy(c -> assertThat(c.count()).isZero());
        assertThat(warnings()).isEmpty();
    }

    // ------------------------------------------------------------------ the WARN

    @Test
    @DisplayName("one WARN per check and subject per hour, naming ids, values and the limit, never a phone")
    void theWarning_isThrottledToOneAnHourPerCheckAndSubject() {
        authenticate("+263771234567");
        IssuanceGuard g = guard(LimitMode.WATCH);
        IssuanceGuard.Earn big = earn(TransactionType.PURCHASE, "20000", "10", "1");
        issuedInWindow("0", "0", "0");

        g.check(big);
        g.check(big);
        clock.advance(Duration.ofMinutes(59));
        g.check(big);

        assertThat(count("sale_ceiling", "would_refuse")).isEqualTo(3);
        assertThat(warnings()).hasSize(1);
        String line = warnings().get(0).getFormattedMessage();
        assertThat(line).contains("sale_ceiling", "would refuse", MERCHANT.toString(), SHOP.toString(),
                POSTER.toString(), "baseAmount=20000", "limit=10000");
        assertThat(line).doesNotContain("263771234567");

        // An hour after the first: warned again.
        clock.advance(Duration.ofMinutes(1));
        g.check(big);
        assertThat(warnings()).hasSize(2);

        // Another poster is another subject: its own line at once.
        g.check(new IssuanceGuard.Earn(TENANT, MERCHANT, SHOP, UUID.randomUUID(), TransactionType.PURCHASE,
                new BigDecimal("20000"), BigDecimal.TEN, BigDecimal.ONE));
        assertThat(warnings()).hasSize(3);
    }

    @Test
    void anEnforcedRefusal_isWarnedAsRefused() {
        assertThatThrownBy(() -> guard(LimitMode.ENFORCE).check(earn(TransactionType.TRANSFER, "1", "0", null)))
                .isInstanceOf(LoyaltyException.class);
        assertThat(warnings()).singleElement()
                .satisfies(e -> assertThat(e.getFormattedMessage()).contains("type", "REFUSED", "type=TRANSFER"));
    }

    @Test
    void theThrottle_forgetsTheOldestSubject_soItStaysBounded() {
        LimitBreaches b = new LimitBreaches(org.slf4j.LoggerFactory.getLogger("test"), "t", null, clock);
        for (int i = 0; i <= LimitBreaches.MAX_SUBJECTS; i++) {
            assertThat(b.firstWarningThisHour("k" + i)).isTrue();
        }
        assertThat(b.remembered()).isEqualTo(LimitBreaches.MAX_SUBJECTS);
        // k0 was the least recently seen and has been forgotten: it warns again.
        assertThat(b.firstWarningThisHour("k0")).isTrue();
        assertThat(b.firstWarningThisHour("k" + LimitBreaches.MAX_SUBJECTS)).isFalse();
    }

    // ------------------------------------------------------------------ properties

    @Test
    void theDefaults_areWatchEverywhere_withThePlaceholderNumbers() {
        IssuanceProperties d = IssuanceProperties.defaults();
        assertThat(List.of(d.typeCheck(), d.saleCeilingCheck(), d.pointsCeilingCheck(), d.rateCeilingCheck(),
                d.budgetCheck())).containsOnly(LimitMode.WATCH);
        assertThat(d.maxSaleBaseAmount()).isEqualByComparingTo("10000");
        assertThat(d.maxPointsPerEarn()).isEqualByComparingTo("1000000");
        assertThat(d.maxEffectiveRate()).isEqualByComparingTo("1000");
        assertThat(d.window()).isEqualTo(Duration.ofHours(24));
        assertThat(d.posterBudget()).isEqualByComparingTo("2000000");
        assertThat(d.shopBudget()).isEqualByComparingTo("2000000");
        assertThat(d.merchantBudget()).isEqualByComparingTo("20000000");
    }

    @Test
    void aZeroOrNegativeNumber_orWindow_failsTheBoot() {
        assertThatThrownBy(() -> new IssuanceProperties(null, null, BigDecimal.ZERO, null, null, null, null, null,
                null, null, null, null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-sale-base-amount");
        assertThatThrownBy(() -> new IssuanceProperties(null, null, null, null, null, null, null, null, null,
                null, null, new BigDecimal("-1"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("merchant-budget");
        assertThatThrownBy(() -> new IssuanceProperties(null, null, null, null, null, null, null, null,
                Duration.ZERO, null, null, null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("window");
    }

    // ------------------------------------------------------------------ support

    private static void authenticate(String phone) {
        var auth = new UsernamePasswordAuthenticationToken("till@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT, SHOP, phone, POSTER));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /** A clock the throttle tests move by hand. */
    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

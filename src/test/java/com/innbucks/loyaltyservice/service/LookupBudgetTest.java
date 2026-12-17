package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LookupLimitProperties;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.SupportAgent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The per-caller lookup budget (2026-12-17): who is counted under which kind
 * and key, the three modes, the refusal, fail-open, and the series at 0. The
 * Lua script itself runs against Redis in {@code FixedWindowCounterRedisIT}.
 */
class LookupBudgetTest {

    private static final UUID KEY_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID SHOP = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID STAFF_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private FixedWindowCounter counter;
    private SimpleMeterRegistry registry;

    @BeforeEach
    void setUp() {
        counter = mock(FixedWindowCounter.class);
        registry = new SimpleMeterRegistry();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private LookupBudget budget(LookupLimitProperties props) {
        return new LookupBudget(props, counter, registry, false);
    }

    private static LookupLimitProperties props(LimitMode posKey, LimitMode staff, LimitMode support) {
        return new LookupLimitProperties(posKey, 3, 10, staff, 3, 10, support, 3, 10);
    }

    /** Redis answers: the hour window at {@code hour}, the day window at {@code day}. */
    private void counts(long hour, long day) {
        when(counter.count(anyList(), anyList())).thenReturn(List.of(
                new FixedWindowCounter.Window(hour, 1_200_000), new FixedWindowCounter.Window(day, 50_000_000)));
    }

    private double limit(String caller, String lookup, String outcome) {
        var c = registry.find(LookupBudget.METRIC).tag("caller", caller).tag("lookup", lookup)
                .tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    private static void signIn(String subject, CallerDetails details, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken(subject, null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(details);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void asPosKey() {
        signIn(CallerDetails.POS_KEY_SUBJECT_PREFIX + KEY_ID,
                new CallerDetails(UUID.randomUUID(), SHOP, null, KEY_ID, null, false), "ROLE_SHOP_USER");
    }

    private static void asStaff() {
        signIn("admin@shop.co.zw", new CallerDetails(null, null, "+263771111111", STAFF_ID, UUID.randomUUID(), false),
                "ROLE_MERCHANT_ADMIN");
    }

    @Test
    void everySeries_isRegisteredAtZero() {
        budget(LookupLimitProperties.defaults());
        for (String outcome : List.of("would_refuse", "refused")) {
            assertThat(limit("pos_key", "balance_lookup", outcome)).isZero();
            assertThat(limit("pos_key", "vouchers_by_phone", outcome)).isZero();
            assertThat(limit("staff", "balance_lookup", outcome)).isZero();
            assertThat(limit("staff", "vouchers_by_phone", outcome)).isZero();
            assertThat(limit("staff", "report_user_by_phone", outcome)).isZero();
            assertThat(limit("staff", "report_points_by_phone", outcome)).isZero();
            assertThat(limit("support", "support_customer_lookup", outcome)).isZero();
        }
        for (String caller : List.of("pos_key", "staff", "support")) {
            assertThat(registry.find(LookupBudget.UNAVAILABLE_METRIC).tag("caller", caller).counter().count())
                    .isZero();
        }
    }

    @Test
    void aPosKey_inWatchMode_isCounted_andNeverRefused() {
        asPosKey();
        counts(4, 4);
        budget(props(LimitMode.WATCH, LimitMode.ENFORCE, LimitMode.WATCH))
                .spend(LookupBudget.Lookup.BALANCE_LOOKUP);
        assertThat(limit("pos_key", "balance_lookup", "would_refuse")).isEqualTo(1);
        assertThat(limit("pos_key", "balance_lookup", "refused")).isZero();
    }

    @Test
    void aPosKey_isKeyedOnTheKey_inItsOwnNamespace_withAnHourAndADayWindow() {
        asPosKey();
        counts(1, 1);
        budget(LookupLimitProperties.defaults()).spend(LookupBudget.Lookup.VOUCHERS_BY_PHONE);
        String base = LookupBudget.KEY_PREFIX + "pos_key:" + FixedWindowCounter.ref("pos_key:" + KEY_ID);
        verify(counter).count(List.of(base + ":h", base + ":d"), List.of(Duration.ofHours(1), Duration.ofDays(1)));
    }

    @Test
    void aPosKey_enforced_isRefusedWithRetryAfter_untilItsWindowEnds() {
        asPosKey();
        counts(4, 11);
        assertThatThrownBy(() -> budget(props(LimitMode.ENFORCE, LimitMode.ENFORCE, LimitMode.WATCH))
                .spend(LookupBudget.Lookup.BALANCE_LOOKUP))
                .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("LOOKUP_LIMIT_EXCEEDED");
                    assertThat(e.getMessage())
                            .isEqualTo("Too many customer lookups from this account. Please try again later.");
                    // Both windows over: the later of the two ends.
                    assertThat(e.getRetryAfterSeconds()).isEqualTo(50_000);
                });
        assertThat(limit("pos_key", "balance_lookup", "refused")).isEqualTo(1);
    }

    @Test
    void staff_areEnforcedByDefault_onTheHourWindow() {
        asStaff();
        counts(4, 4);
        assertThatThrownBy(() -> budget(props(LimitMode.WATCH, LimitMode.ENFORCE, LimitMode.WATCH))
                .spend(LookupBudget.Lookup.USER_BY_PHONE))
                .isInstanceOf(TooManyRequestsException.class);
        String base = LookupBudget.KEY_PREFIX + "staff:" + FixedWindowCounter.ref("staff:" + STAFF_ID);
        verify(counter).count(List.of(base + ":h", base + ":d"), List.of(Duration.ofHours(1), Duration.ofDays(1)));
        assertThat(limit("staff", "report_user_by_phone", "refused")).isEqualTo(1);
    }

    @Test
    void withinTheBudget_nothingIsCounted_orRefused() {
        asStaff();
        counts(3, 10);
        budget(props(LimitMode.ENFORCE, LimitMode.ENFORCE, LimitMode.ENFORCE))
                .spend(LookupBudget.Lookup.POINTS_BY_PHONE);
        assertThat(limit("staff", "report_points_by_phone", "refused")).isZero();
        assertThat(limit("staff", "report_points_by_phone", "would_refuse")).isZero();
    }

    @Test
    void aPersonSignedInAsACashier_isStaff_notAPosKey() {
        signIn("cashier@shop.co.zw", new CallerDetails(UUID.randomUUID(), SHOP, null, STAFF_ID, null, false),
                "ROLE_SHOP_USER");
        counts(4, 4);
        assertThatThrownBy(() -> budget(props(LimitMode.WATCH, LimitMode.ENFORCE, LimitMode.WATCH))
                .spend(LookupBudget.Lookup.BALANCE_LOOKUP))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void aPlainCustomer_isNeverCounted() {
        signIn("+263771234567", new CallerDetails(null, null, "+263771234567", UUID.randomUUID(), null, true),
                "ROLE_CUSTOMER");
        budget(props(LimitMode.ENFORCE, LimitMode.ENFORCE, LimitMode.ENFORCE))
                .spend(LookupBudget.Lookup.VOUCHERS_BY_PHONE);
        verify(counter, never()).count(anyList(), anyList());
    }

    @Test
    void off_asksNothing() {
        asStaff();
        budget(props(LimitMode.OFF, LimitMode.OFF, LimitMode.OFF)).spend(LookupBudget.Lookup.USER_BY_PHONE);
        LookupBudget.off().spend(LookupBudget.Lookup.USER_BY_PHONE);
        verify(counter, never()).count(anyList(), anyList());
    }

    @Test
    void aWindowOfZero_isNotCounted() {
        asStaff();
        when(counter.count(anyList(), anyList())).thenReturn(List.of(new FixedWindowCounter.Window(1, 1000)));
        budget(new LookupLimitProperties(null, null, null, LimitMode.ENFORCE, 0, 5, null, null, null))
                .spend(LookupBudget.Lookup.USER_BY_PHONE);
        String base = LookupBudget.KEY_PREFIX + "staff:" + FixedWindowCounter.ref("staff:" + STAFF_ID);
        verify(counter).count(List.of(base + ":d"), List.of(Duration.ofDays(1)));
    }

    @Test
    void redisUnavailable_failsOpen_andIsCounted() {
        asStaff();
        when(counter.count(anyList(), anyList())).thenReturn(null);
        budget(props(LimitMode.ENFORCE, LimitMode.ENFORCE, LimitMode.ENFORCE))
                .spend(LookupBudget.Lookup.USER_BY_PHONE);
        assertThat(registry.find(LookupBudget.UNAVAILABLE_METRIC).tag("caller", "staff").counter().count())
                .isEqualTo(1);
    }

    @Test
    void support_isKeyedOnTheAgent_andRefusedWithTheLowercaseCode_whenEnforced() {
        counts(4, 4);
        SupportAgent agent = new SupportAgent(STAFF_ID.toString(), "agent@bank.co.zw", STAFF_ID);
        assertThatThrownBy(() -> budget(props(LimitMode.WATCH, LimitMode.WATCH, LimitMode.ENFORCE))
                .spendSupport(agent))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        e -> assertThat(e.getCode()).isEqualTo("lookup_limit_exceeded"));
        String base = LookupBudget.KEY_PREFIX + "support:" + FixedWindowCounter.ref("support:" + STAFF_ID);
        verify(counter).count(List.of(base + ":h", base + ":d"), List.of(Duration.ofHours(1), Duration.ofDays(1)));
    }

    @Test
    void support_inWatchMode_isCountedAndAllowed() {
        counts(4, 4);
        budget(props(LimitMode.WATCH, LimitMode.ENFORCE, LimitMode.WATCH))
                .spendSupport(new SupportAgent(STAFF_ID.toString(), "agent@bank.co.zw", STAFF_ID));
        assertThat(limit("support", "support_customer_lookup", "would_refuse")).isEqualTo(1);
    }

    @Test
    void retryAfter_isNeverZero() {
        asStaff();
        when(counter.count(anyList(), any())).thenReturn(List.of(
                new FixedWindowCounter.Window(4, 0), new FixedWindowCounter.Window(1, 1000)));
        assertThatThrownBy(() -> budget(props(LimitMode.WATCH, LimitMode.ENFORCE, LimitMode.WATCH))
                .spend(LookupBudget.Lookup.USER_BY_PHONE))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        e -> assertThat(e.getRetryAfterSeconds()).isEqualTo(1));
    }
}

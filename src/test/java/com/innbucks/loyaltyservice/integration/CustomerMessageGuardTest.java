package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.config.MessageProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The one check every customer message passes (2026-12-16): local mobiles only,
 * then the recipient and merchant budgets in Redis, failing OPEN when Redis
 * cannot answer, counting every message it stops. The Lua script itself runs
 * against Redis in {@code CustomerMessageGuardRedisIT}.
 */
class CustomerMessageGuardTest {

    private static final String ZW_MOBILE = "+263771234567";
    private static final UUID MERCHANT = UUID.fromString("66666666-7777-8888-9999-000000000000");

    private StringRedisTemplate redis;
    private MeterRegistry registry;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        registry = new SimpleMeterRegistry();
    }

    private CustomerMessageGuard guard(MessageProperties props, StringRedisTemplate template) {
        ObjectProvider<StringRedisTemplate> redisProvider = template == null
                ? new StaticListableBeanFactory().getBeanProvider(StringRedisTemplate.class)
                : new StaticListableBeanFactory(Map.of("redis", template)).getBeanProvider(StringRedisTemplate.class);
        ObjectProvider<MeterRegistry> meters =
                new StaticListableBeanFactory(Map.of("meters", registry)).getBeanProvider(MeterRegistry.class);
        return new CustomerMessageGuard(props, redisProvider, meters, "ZW");
    }

    private CustomerMessageGuard guard() {
        return guard(MessageProperties.defaults(), redis);
    }

    @SuppressWarnings("unchecked")
    private void redisAnswers(long result) {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(result);
    }

    private double suppressed(String reason, String kind) {
        Counter c = registry.find("loyalty.message.suppressed").tag("reason", reason).tag("kind", kind).counter();
        return c == null ? -1 : c.count();
    }

    private double unavailable(String kind) {
        Counter c = registry.find("loyalty.message.budget_unavailable").tag("kind", kind).counter();
        return c == null ? -1 : c.count();
    }

    // ------------------------------------------------------------------ local mobiles only

    @Test
    void aLocalMobile_inAnySpelling_isSent() {
        redisAnswers(0);
        CustomerMessageGuard g = guard();
        assertThat(g.check(ZW_MOBILE, CustomerMessageGuard.Kind.POINTS, MERCHANT))
                .isEqualTo(CustomerMessageGuard.Verdict.SEND);
        assertThat(g.check("0771234567", CustomerMessageGuard.Kind.POINTS, MERCHANT))
                .isEqualTo(CustomerMessageGuard.Verdict.SEND);
    }

    @Test
    void anotherCountrysNumber_aLandline_orNotAPhone_isNotSent_andCounted_withNoRedisCall() {
        CustomerMessageGuard g = guard();
        for (String phone : List.of("+27821234567", "+447911123456", "+263242700000", "12345", "")) {
            assertThat(g.check(phone, CustomerMessageGuard.Kind.VOUCHER, MERCHANT))
                    .as(phone).isEqualTo(CustomerMessageGuard.Verdict.NOT_LOCAL_MOBILE);
        }
        assertThat(g.check(null, CustomerMessageGuard.Kind.VOUCHER, MERCHANT))
                .isEqualTo(CustomerMessageGuard.Verdict.NOT_LOCAL_MOBILE);
        assertThat(suppressed("not_local_mobile", "voucher")).isEqualTo(6.0);
        verifyNoInteractions(redis);
    }

    @Test
    void withLocalMobileOnlyOff_anotherCountrysNumber_isSentAgain() {
        redisAnswers(0);
        CustomerMessageGuard g = guard(new MessageProperties(false, null, null, null), redis);
        assertThat(g.permits("+27821234567", CustomerMessageGuard.Kind.POINTS, null)).isTrue();
    }

    // ------------------------------------------------------------------ budgets

    @Test
    @SuppressWarnings("unchecked")
    void bothBudgets_areTakenInOneScript_keyedByAHashOfThePhone_neverThePhone() {
        redisAnswers(0);
        guard().check(ZW_MOBILE, CustomerMessageGuard.Kind.POINTS, MERCHANT);

        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(redis).execute(any(RedisScript.class), keys.capture(), args.capture());
        assertThat(keys.getValue()).containsExactly(
                "loyalty:msg:budget:phone:" + CustomerMessageGuard.sha256(ZW_MOBILE),
                "loyalty:msg:budget:merchant:" + MERCHANT);
        assertThat(String.join(",", keys.getValue())).doesNotContain("771234567");
        // The window in ms, then each key's limit: the defaults, 20 a phone and 10000 a merchant.
        assertThat(args.getValue()).containsExactly(Long.toString(Duration.ofHours(24).toMillis()), "20", "10000");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSameNumberInTwoSpellings_sharesOneBudget() {
        redisAnswers(0);
        CustomerMessageGuard g = guard();
        g.check(ZW_MOBILE, CustomerMessageGuard.Kind.POINTS, null);
        g.check("0771234567", CustomerMessageGuard.Kind.POINTS, null);
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(redis, org.mockito.Mockito.times(2)).execute(any(RedisScript.class), keys.capture(), any(Object[].class));
        assertThat(keys.getAllValues().get(0)).isEqualTo(keys.getAllValues().get(1));
    }

    @Test
    void overTheRecipientBudget_isNotSent_andCounted() {
        redisAnswers(1);
        assertThat(guard().check(ZW_MOBILE, CustomerMessageGuard.Kind.POINTS, MERCHANT))
                .isEqualTo(CustomerMessageGuard.Verdict.RECIPIENT_BUDGET);
        assertThat(suppressed("recipient_budget", "points")).isEqualTo(1.0);
    }

    @Test
    void overTheMerchantBudget_isNotSent_andCounted() {
        redisAnswers(2);
        assertThat(guard().check(ZW_MOBILE, CustomerMessageGuard.Kind.GUEST_CHECKOUT, MERCHANT))
                .isEqualTo(CustomerMessageGuard.Verdict.MERCHANT_BUDGET);
        assertThat(suppressed("merchant_budget", "guest_checkout")).isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void withNoMerchant_onlyThePhonesBudgetIsTaken() {
        redisAnswers(1);
        assertThat(guard().check(ZW_MOBILE, CustomerMessageGuard.Kind.POINTS, null))
                .isEqualTo(CustomerMessageGuard.Verdict.RECIPIENT_BUDGET);
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(any(RedisScript.class), keys.capture(), any(Object[].class));
        assertThat(keys.getValue()).hasSize(1).allMatch(k -> k.startsWith("loyalty:msg:budget:phone:"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBudgetOfZero_isOff_andBothOff_askRedisNothing() {
        redisAnswers(1);
        CustomerMessageGuard noRecipient = guard(new MessageProperties(null, 0, null, null), redis);
        assertThat(noRecipient.check(ZW_MOBILE, CustomerMessageGuard.Kind.POINTS, MERCHANT))
                .as("index 1 is now the merchant's key").isEqualTo(CustomerMessageGuard.Verdict.MERCHANT_BUDGET);
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(any(RedisScript.class), keys.capture(), any(Object[].class));
        assertThat(keys.getValue()).containsExactly("loyalty:msg:budget:merchant:" + MERCHANT);

        StringRedisTemplate untouched = mock(StringRedisTemplate.class);
        CustomerMessageGuard off = guard(new MessageProperties(null, 0, 0, null), untouched);
        assertThat(off.permits(ZW_MOBILE, CustomerMessageGuard.Kind.POINTS, MERCHANT)).isTrue();
        verifyNoInteractions(untouched);
    }

    // ------------------------------------------------------------------ fail open

    @Test
    @SuppressWarnings("unchecked")
    void redisFailing_sendsAnyway_andCountsIt() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("down"));
        assertThat(guard().check(ZW_MOBILE, CustomerMessageGuard.Kind.VOUCHER, MERCHANT))
                .isEqualTo(CustomerMessageGuard.Verdict.SEND);
        assertThat(unavailable("voucher")).isEqualTo(1.0);
    }

    @Test
    void noRedisAtAll_sendsAnyway_andCountsIt() {
        assertThat(guard(MessageProperties.defaults(), null).check(ZW_MOBILE,
                CustomerMessageGuard.Kind.POINTS, MERCHANT)).isEqualTo(CustomerMessageGuard.Verdict.SEND);
        assertThat(unavailable("points")).isEqualTo(1.0);
    }

    @Test
    void notLocal_isDecidedEvenWithoutRedis() {
        assertThat(guard(MessageProperties.defaults(), null).check("+27821234567",
                CustomerMessageGuard.Kind.POINTS, MERCHANT)).isEqualTo(CustomerMessageGuard.Verdict.NOT_LOCAL_MOBILE);
    }

    // ------------------------------------------------------------------ metrics and the test guard

    @Test
    void everySeries_isRegisteredAtZero_atStartup() {
        guard();
        for (CustomerMessageGuard.Kind kind : CustomerMessageGuard.Kind.values()) {
            for (String reason : List.of("not_local_mobile", "recipient_budget", "merchant_budget")) {
                assertThat(suppressed(reason, kind.tag())).as(reason + "/" + kind).isZero();
            }
            assertThat(unavailable(kind.tag())).as(kind.tag()).isZero();
        }
    }

    @Test
    void permitAll_letsEverythingThrough_andTouchesNothing() {
        CustomerMessageGuard g = CustomerMessageGuard.permitAll();
        assertThat(g.permits("+27821234567", CustomerMessageGuard.Kind.POINTS, MERCHANT)).isTrue();
        assertThat(g.permits(null, CustomerMessageGuard.Kind.POINTS, null)).isTrue();
    }

    @Test
    void theProperties_defaultAndRefuseNegativeBudgets() {
        MessageProperties d = MessageProperties.defaults();
        assertThat(d.localMobileOnly()).isTrue();
        assertThat(d.recipientBudget()).isEqualTo(20);
        assertThat(d.merchantBudget()).isEqualTo(10000);
        assertThat(d.window()).isEqualTo(Duration.ofHours(24));
        assertThatCode(() -> new MessageProperties(null, -1, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> new MessageProperties(null, null, null, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

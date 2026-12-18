package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The open voucher-order caps and the refusal-evidence budget (2026-12-17,
 * "Outage risks are bounded").
 */
class VoucherOrderAndRefusalBoundsTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private static final String PAYER = "+263771234567";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final VoucherPurchaseOrderRepository orders = mock(VoucherPurchaseOrderRepository.class);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static UUID asPosKey() {
        UUID key = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken(CallerDetails.POS_KEY_SUBJECT_PREFIX + key, null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), null, key, null, false));
        SecurityContextHolder.getContext().setAuthentication(auth);
        return key;
    }

    private static UUID asCashier() {
        UUID me = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken("cashier@shop.co.zw", null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), null, me, null, false));
        SecurityContextHolder.getContext().setAuthentication(auth);
        return me;
    }

    private VoucherOrderLimits limits(CapacityProperties props) {
        return new VoucherOrderLimits(props, orders, registry, Clock.fixed(NOW, ZoneOffset.UTC), false);
    }

    private double limit(String check, String caller, String outcome) {
        var c = registry.find(VoucherOrderLimits.METRIC).tag("check", check).tag("caller", caller)
                .tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    @Test
    void theOrderSeries_areRegisteredAtZero() {
        limits(CapacityProperties.defaults());
        for (String check : List.of("caller", "payer")) {
            for (String caller : List.of("pos_key", "staff")) {
                assertThat(limit(check, caller, "would_refuse")).isZero();
                assertThat(limit(check, caller, "refused")).isZero();
            }
        }
    }

    @Test
    void aPerson_withTenOpenOrders_isRefused_untilTheFirstExpires() {
        UUID me = asCashier();
        when(orders.countOpenByIssuer(me, NOW)).thenReturn(10L);
        when(orders.firstOpenExpiryByIssuer(me, NOW)).thenReturn(NOW.plus(Duration.ofMinutes(20)));

        assertThatThrownBy(() -> limits(CapacityProperties.defaults()).requireRoomForOrder(PAYER))
                .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("VOUCHER_ORDER_LIMIT_REACHED");
                    assertThat(e.getMessage()).isEqualTo(VoucherOrderLimits.VOUCHER_ORDER_LIMIT_MESSAGE);
                    assertThat(e.getRetryAfterSeconds()).isEqualTo(1201);
                });
        assertThat(limit("caller", "staff", "refused")).isEqualTo(1);
    }

    @Test
    void thePayerPhone_isCappedToo() {
        UUID me = asCashier();
        when(orders.countOpenByIssuer(me, NOW)).thenReturn(0L);
        when(orders.countOpenByPayer(PAYER, NOW)).thenReturn(10L);

        assertThatThrownBy(() -> limits(CapacityProperties.defaults()).requireRoomForOrder(PAYER))
                .isInstanceOf(TooManyRequestsException.class);
        assertThat(limit("payer", "staff", "refused")).isEqualTo(1);
    }

    @Test
    void aTillsPosKey_isOnlyCounted_inWatchMode() {
        UUID key = asPosKey();
        when(orders.countOpenByIssuer(key, NOW)).thenReturn(40L);
        when(orders.countOpenByPayer(PAYER, NOW)).thenReturn(40L);

        assertThatCode(() -> limits(CapacityProperties.defaults()).requireRoomForOrder(PAYER))
                .doesNotThrowAnyException();
        assertThat(limit("caller", "pos_key", "would_refuse")).isEqualTo(1);
        assertThat(limit("payer", "pos_key", "would_refuse")).isEqualTo(1);
        verify(orders, never()).firstOpenExpiryByIssuer(key, NOW);
    }

    @Test
    void aPosKey_isRefused_onlyWhenItsCellEnforces() {
        UUID key = asPosKey();
        when(orders.countOpenByIssuer(key, NOW)).thenReturn(10L);
        CapacityProperties enforce = new CapacityProperties(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, LimitMode.ENFORCE, null, null, null, null);
        assertThatThrownBy(() -> limits(enforce).requireRoomForOrder(PAYER))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void underTheCap_orOff_nothingHappens() {
        UUID me = asCashier();
        when(orders.countOpenByIssuer(me, NOW)).thenReturn(9L);
        when(orders.countOpenByPayer(PAYER, NOW)).thenReturn(9L);
        limits(CapacityProperties.defaults()).requireRoomForOrder(PAYER);
        VoucherOrderLimits.off().requireRoomForOrder(PAYER);
        assertThat(limit("caller", "staff", "refused")).isZero();
    }

    // ------------------------------------------------------------------ refusal evidence

    private final FixedWindowCounter counter = mock(FixedWindowCounter.class);

    private RefusalEvidenceBudget budget(int perHour) {
        CapacityProperties p = new CapacityProperties(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, perHour, null, null);
        return new RefusalEvidenceBudget(p, counter, registry, false);
    }

    private double evidence(String reason, String outcome) {
        var c = registry.find(RefusalEvidenceBudget.METRIC).tag("reason", reason).tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    @Test
    void theEvidenceSeries_areRegisteredAtZero() {
        budget(20);
        for (String reason : List.of("expired", "revoked", "already_redeemed")) {
            for (String outcome : List.of("recorded", "not_recorded", "unchecked")) {
                assertThat(evidence(reason, outcome)).isZero();
            }
        }
    }

    @Test
    void pastTheHourlyBudget_noRowIsWritten() {
        UUID me = asCashier();
        when(counter.count(anyList(), anyList()))
                .thenReturn(List.of(new FixedWindowCounter.Window(20, 1000)))
                .thenReturn(List.of(new FixedWindowCounter.Window(21, 900)));
        RefusalEvidenceBudget b = budget(20);

        assertThat(b.record(RefusalEvidenceBudget.ALREADY_REDEEMED, null)).isTrue();
        assertThat(b.record(RefusalEvidenceBudget.ALREADY_REDEEMED, null)).isFalse();
        assertThat(evidence("already_redeemed", "recorded")).isEqualTo(1);
        assertThat(evidence("already_redeemed", "not_recorded")).isEqualTo(1);
        verify(counter, org.mockito.Mockito.times(2)).count(
                List.of("loyalty:voucher:refusal:" + FixedWindowCounter.ref("user:" + me)),
                List.of(Duration.ofHours(1)));
    }

    @Test
    void aPartner_isKeyedByThePartner() {
        UUID partner = UUID.randomUUID();
        when(counter.count(anyList(), anyList())).thenReturn(List.of(new FixedWindowCounter.Window(1, 1000)));
        budget(20).record(RefusalEvidenceBudget.EXPIRED, partner);
        verify(counter).count(List.of("loyalty:voucher:refusal:" + FixedWindowCounter.ref("partner:" + partner)),
                List.of(Duration.ofHours(1)));
    }

    @Test
    void redisDown_orNoCaller_records() {
        asCashier();
        when(counter.count(anyList(), anyList())).thenReturn(null);
        assertThat(budget(20).record(RefusalEvidenceBudget.REVOKED, null)).isTrue();
        assertThat(evidence("revoked", "unchecked")).isEqualTo(1);

        SecurityContextHolder.clearContext();
        assertThat(budget(20).record(RefusalEvidenceBudget.REVOKED, null)).isTrue();
    }

    @Test
    void zeroIsNoCap_andOffRecordsEverything() {
        asCashier();
        assertThat(budget(0).record(RefusalEvidenceBudget.EXPIRED, null)).isTrue();
        assertThat(RefusalEvidenceBudget.off().record(RefusalEvidenceBudget.EXPIRED, null)).isTrue();
        verifyNoInteractions(counter);
    }
}

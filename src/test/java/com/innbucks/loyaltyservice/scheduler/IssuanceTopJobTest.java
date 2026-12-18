package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.service.IssuanceGuard;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The top issuers by points, as a FIXED set of gauge series (2026-12-18, "See
 * who did it"): the points per rank always present, and which id holds each
 * rank, overwritten every refresh so a subject that leaves the list leaves the
 * series.
 */
class IssuanceTopJobTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);

    @Test
    void everyRankIsRegisteredAtZero_beforeAnyRefresh() {
        job(3);
        for (String scope : List.of("merchant", "shop")) {
            for (String window : List.of("1h", "24h")) {
                for (String rank : List.of("1", "2", "3")) {
                    assertThat(points(scope, window, rank)).isZero();
                }
            }
        }
        assertThat(registry.find(IssuanceTopJob.POINTS_METRIC).gauges()).hasSize(12);
        assertThat(registry.find(IssuanceTopJob.SUBJECT_METRIC).gauges()).isEmpty();
    }

    @Test
    void aRefresh_setsThePointsAndWhoHoldsEachRank() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(transactions.topIssuingMerchantsSince(eq(NOW.minusSeconds(3600)), any(), eq(3)))
                .thenReturn(rows(new Object[]{first, new BigDecimal("5000.0000")},
                        new Object[]{second, new BigDecimal("120.5000")}));
        IssuanceTopJob job = job(3);

        job.refresh();

        assertThat(points("merchant", "1h", "1")).isEqualTo(5000.0);
        assertThat(points("merchant", "1h", "2")).isEqualTo(120.5);
        assertThat(points("merchant", "1h", "3")).isZero();
        assertThat(subject("merchant", "1h", "1", first.toString())).isEqualTo(1.0);
        assertThat(subject("merchant", "1h", "2", second.toString())).isEqualTo(1.0);
        assertThat(registry.find(IssuanceTopJob.REFRESHED_METRIC).gauge().value()).isEqualTo(NOW.getEpochSecond());
        // The budgets' own definition of "issued".
        verify(transactions).topIssuingShopsSince(NOW.minusSeconds(86400), IssuanceGuard.NON_EARNING_TYPE_NAMES, 3);
    }

    @Test
    void aSubjectThatLeavesTheList_leavesTheSeries() {
        UUID gone = UUID.randomUUID();
        when(transactions.topIssuingShopsSince(any(), any(), anyInt()))
                .thenReturn(rows(new Object[]{gone, new BigDecimal("10")}))
                .thenReturn(rows(new Object[]{gone, new BigDecimal("10")}))
                .thenReturn(List.of());
        IssuanceTopJob job = job(2);
        job.refresh();
        assertThat(registry.find(IssuanceTopJob.SUBJECT_METRIC).tag("id", gone.toString()).gauges()).hasSize(2);

        job.refresh();

        assertThat(registry.find(IssuanceTopJob.SUBJECT_METRIC).tag("id", gone.toString()).gauges()).isEmpty();
        assertThat(points("shop", "1h", "1")).isZero();
    }

    @Test
    void aFailedRefresh_keepsThePreviousValues_andNeverThrows() {
        UUID first = UUID.randomUUID();
        when(transactions.topIssuingMerchantsSince(any(), any(), anyInt()))
                .thenReturn(rows(new Object[]{first, new BigDecimal("7")}))
                .thenReturn(rows(new Object[]{first, new BigDecimal("7")}))
                // The next refresh: the hour answers, then the day fails.
                .thenReturn(rows(new Object[]{first, new BigDecimal("99")}))
                .thenThrow(new RuntimeException("db down"));
        IssuanceTopJob job = job(1);
        job.refresh();
        assertThatCode(job::refresh).doesNotThrowAnyException();
        // Nothing of the half-done refresh is shown.
        assertThat(points("merchant", "1h", "1")).isEqualTo(7.0);
        assertThat(points("merchant", "24h", "1")).isEqualTo(7.0);
    }

    @Test
    void switchedOff_queriesNothing() {
        new IssuanceTopJob(transactions, registry, Clock.fixed(NOW, ZoneOffset.UTC), false, 10).refresh();
        verifyNoInteractions(transactions);
    }

    @Test
    void theSizeIsBounded_soTheSeriesAre() {
        assertThatThrownBy(() -> job(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> job(IssuanceTopJob.MAX_SIZE + 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void itRunsUnderShedLock_everyFiveMinutesByDefault() throws Exception {
        var refresh = IssuanceTopJob.class.getMethod("refresh");
        assertThat(refresh.getAnnotation(Scheduled.class).cron()).isEqualTo("${loyalty.issuance-top.cron:0 */5 * * * *}");
        assertThat(refresh.getAnnotation(net.javacrumbs.shedlock.spring.annotation.SchedulerLock.class).name())
                .isEqualTo("issuanceTop");
    }

    private IssuanceTopJob job(int size) {
        return new IssuanceTopJob(transactions, registry, Clock.fixed(NOW, ZoneOffset.UTC), true, size);
    }

    private static List<Object[]> rows(Object[]... rows) {
        return new ArrayList<>(List.of(rows));
    }

    private double points(String scope, String window, String rank) {
        Gauge g = registry.find(IssuanceTopJob.POINTS_METRIC).tags("scope", scope, "window", window, "rank", rank)
                .gauge();
        return g.value();
    }

    private double subject(String scope, String window, String rank, String id) {
        return registry.find(IssuanceTopJob.SUBJECT_METRIC)
                .tags("scope", scope, "window", window, "rank", rank, "id", id).gauge().value();
    }
}

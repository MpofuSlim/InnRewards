package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.service.IssuanceGuard;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * Who issued the most points, in Prometheus, cheaply (2026-12-18, "See who did
 * it" in CLAUDE.md). The issuance budgets ({@link IssuanceGuard}) say a subject
 * crossed a limit; nothing showed which merchant or shop was issuing most while
 * under it, so a bot ramping up stayed invisible until it hit a ceiling.
 *
 * <p>Every {@code loyalty.issuance-top.cron} (5 minutes) four grouped queries
 * (merchant and shop, last hour and last 24 hours, the budgets' own "issued":
 * {@code LoyaltyTransactionRepository.TOP_ISSUING_*_SQL}) refresh a FIXED set of
 * series, so the cardinality never depends on how many merchants exist:
 * <ul>
 *   <li>{@code loyalty.issuance.top.points{scope=merchant|shop, window=1h|24h,
 *       rank="1".."N"}}: the points issued by the subject at that rank, 0 when
 *       there is none. 4N series, always present, stable for alert rules
 *       ({@code for:} keeps working when the leader changes);</li>
 *   <li>{@code loyalty.issuance.top.subject{scope, window, rank, id}} = 1: WHO is
 *       at that rank, the merchant or shop id. At most 4N series at any moment
 *       ({@link MultiGauge} with overwrite: a subject that left the list is
 *       removed), joined onto the points in an alert with
 *       {@code * on(scope, window, rank) group_left(id)};</li>
 *   <li>{@code loyalty.issuance.top.refreshed} = the epoch second of the last
 *       refresh on this pod: under ShedLock only one replica refreshes each tick,
 *       so with several replicas read the pod with the latest value.</li>
 * </ul>
 * A failed refresh keeps the previous values and logs a WARN; it never throws.
 */
@Component
public class IssuanceTopJob {

    private static final Logger log = LoggerFactory.getLogger(IssuanceTopJob.class);

    static final String POINTS_METRIC = "loyalty.issuance.top.points";
    static final String SUBJECT_METRIC = "loyalty.issuance.top.subject";
    static final String REFRESHED_METRIC = "loyalty.issuance.top.refreshed";
    static final List<String> SCOPES = List.of("merchant", "shop");
    static final Map<String, Duration> WINDOWS = windows();
    static final int MAX_SIZE = 25;

    private final LoyaltyTransactionRepository transactions;
    private final MeterRegistry meters;
    private final Clock clock;
    private final boolean enabled;
    private final int size;
    private final Map<String, DoubleAdder> points = new ConcurrentHashMap<>();
    private final AtomicLong refreshed = new AtomicLong();
    private final MultiGauge subjects;

    @Autowired
    public IssuanceTopJob(LoyaltyTransactionRepository transactions, ObjectProvider<MeterRegistry> meters,
                          @Value("${loyalty.issuance-top.enabled:true}") boolean enabled,
                          @Value("${loyalty.issuance-top.size:10}") int size) {
        this(transactions, meters.getIfAvailable(), Clock.systemUTC(), enabled, size);
    }

    IssuanceTopJob(LoyaltyTransactionRepository transactions, MeterRegistry meters, Clock clock,
                   boolean enabled, int size) {
        if (size < 1 || size > MAX_SIZE) {
            throw new IllegalArgumentException("loyalty.issuance-top.size must be 1 to " + MAX_SIZE);
        }
        this.transactions = transactions;
        this.meters = meters;
        this.clock = clock;
        this.enabled = enabled;
        this.size = size;
        if (meters != null) {
            for (String scope : SCOPES) {
                for (String window : WINDOWS.keySet()) {
                    for (int rank = 1; rank <= size; rank++) {
                        DoubleAdder cell = new DoubleAdder();
                        points.put(key(scope, window, rank), cell);
                        Gauge.builder(POINTS_METRIC, cell, DoubleAdder::sum)
                                .description("Points issued by the merchant or shop at this rank in the window")
                                .tags("scope", scope, "window", window, "rank", Integer.toString(rank))
                                .register(meters);
                    }
                }
            }
            Gauge.builder(REFRESHED_METRIC, refreshed, AtomicLong::get)
                    .description("Epoch second of the last top-issuer refresh on this pod")
                    .register(meters);
            this.subjects = MultiGauge.builder(SUBJECT_METRIC)
                    .description("Which merchant or shop is at this rank of points issued in the window (value 1)")
                    .register(meters);
        } else {
            this.subjects = null;
        }
    }

    @Scheduled(cron = "${loyalty.issuance-top.cron:0 */5 * * * *}")
    @SchedulerLock(name = "issuanceTop", lockAtMostFor = "PT4M", lockAtLeastFor = "PT1M")
    public void refresh() {
        if (!enabled || meters == null) {
            return;
        }
        try {
            Instant now = clock.instant();
            // Every query first, then every gauge: a refresh that fails half way
            // changes nothing, so the series never mix two refreshes.
            Map<String, Double> staged = new java.util.HashMap<>();
            List<MultiGauge.Row<?>> rows = new ArrayList<>();
            for (String scope : SCOPES) {
                for (Map.Entry<String, Duration> window : WINDOWS.entrySet()) {
                    Instant since = now.minus(window.getValue());
                    List<Object[]> top = "merchant".equals(scope)
                            ? transactions.topIssuingMerchantsSince(since, IssuanceGuard.NON_EARNING_TYPE_NAMES, size)
                            : transactions.topIssuingShopsSince(since, IssuanceGuard.NON_EARNING_TYPE_NAMES, size);
                    for (int rank = 1; rank <= size; rank++) {
                        Object[] row = top != null && rank <= top.size() ? top.get(rank - 1) : null;
                        double value = row == null ? 0 : toDouble(row[1]);
                        staged.put(key(scope, window.getKey(), rank), value);
                        if (row != null && row[0] != null) {
                            rows.add(MultiGauge.Row.of(Tags.of("scope", scope, "window", window.getKey(),
                                    "rank", Integer.toString(rank), "id", row[0].toString()), 1));
                        }
                    }
                }
            }
            staged.forEach((k, value) -> {
                DoubleAdder cell = points.get(k);
                cell.reset();
                cell.add(value);
            });
            subjects.register(rows, true);
            refreshed.set(now.getEpochSecond());
        } catch (RuntimeException e) {
            log.warn("Top-issuer refresh failed; keeping the previous values: {}", e.getMessage());
        }
    }

    private static Map<String, Duration> windows() {
        Map<String, Duration> w = new java.util.LinkedHashMap<>();
        w.put("1h", Duration.ofHours(1));
        w.put("24h", Duration.ofHours(24));
        return java.util.Collections.unmodifiableMap(w);
    }

    private static String key(String scope, String window, int rank) {
        return scope + "|" + window + "|" + rank;
    }

    private static double toDouble(Object value) {
        if (value instanceof BigDecimal b) {
            return b.doubleValue();
        }
        return value instanceof Number n ? n.doubleValue() : 0;
    }
}

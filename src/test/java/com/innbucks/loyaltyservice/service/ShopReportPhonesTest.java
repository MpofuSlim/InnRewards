package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.DataExposureMetrics;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who sees customer phones whole on the per-shop points report (2026-12-17,
 * bot-abuse batch 5): staff whole, a cashier signed in as a person masked, a POS
 * key whole unless the host masks it, each call counted.
 */
class ShopReportPhonesTest {

    private static final UUID SHOP = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String PHONE = "+263771234567";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DataExposureMetrics metrics = new DataExposureMetrics(registry);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void everySeries_isRegisteredAtZero() {
        assertThat(count("staff", "whole")).isZero();
        assertThat(count("cashier", "masked")).isZero();
        assertThat(count("pos_key", "whole")).isZero();
        assertThat(count("pos_key", "masked")).isZero();
        for (String endpoint : List.of("redeem", "transfer", "viewed")) {
            assertThat(registry.get(DataExposureMetrics.VOUCHER_NOT_OWNER_HIDDEN).tag("endpoint", endpoint)
                    .counter().count()).isZero();
        }
    }

    @Test
    void aCashierSignedInAsAPerson_getsEveryPhoneMasked_andNothingElseChanges() {
        as("person@test.local", UUID.randomUUID(), "ROLE_SHOP_USER");
        Dtos.ShopPointsReport report = report();

        Dtos.ShopPointsReport seen = phones(false).forCaller(report);

        assertThat(seen.byPhone()).extracting(Dtos.PointsByPhoneRow::phoneNumber).containsExactly("****4567");
        assertThat(seen.transactions().getContent()).extracting(Dtos.ShopTransactionDetail::phoneNumber)
                .containsExactly("****4567", null);
        // Everything but the phones is the report as built.
        assertThat(seen.byPhone().get(0).pointsIssued()).isEqualTo(report.byPhone().get(0).pointsIssued());
        assertThat(seen.byPhoneTotal()).isEqualTo(7);
        assertThat(seen.transactions().getTotalElements()).isEqualTo(312);
        assertThat(seen.transactions().getContent().get(0).userId())
                .isEqualTo(report.transactions().getContent().get(0).userId());
        assertThat(seen.pointsIssued()).isEqualTo(report.pointsIssued());
        assertThat(count("cashier", "masked")).isEqualTo(1);
    }

    @Test
    void staffAboveTheTill_seeWholePhones() {
        for (String role : List.of("ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SUPER_ADMIN")) {
            as("admin@test.local", UUID.randomUUID(), role);
            assertThat(phones(false).forCaller(report()).byPhone().get(0).phoneNumber()).isEqualTo(PHONE);
        }
        as("dev@test.local", UUID.randomUUID(), ReportsPermissions.READ);
        assertThat(phones(false).forCaller(report()).byPhone().get(0).phoneNumber()).isEqualTo(PHONE);
        // A cashier who is also a shop admin is staff.
        as("both@test.local", UUID.randomUUID(), "ROLE_SHOP_USER", "ROLE_SHOP_ADMIN");
        assertThat(phones(false).forCaller(report()).byPhone().get(0).phoneNumber()).isEqualTo(PHONE);
        assertThat(count("staff", "whole")).isEqualTo(5);
    }

    @Test
    void aPosKey_keepsWholePhonesByDefault_andIsCounted() {
        UUID key = UUID.randomUUID();
        as(CallerDetails.POS_KEY_SUBJECT_PREFIX + key, key, "ROLE_SHOP_USER");

        Dtos.ShopPointsReport seen = phones(false).forCaller(report());

        assertThat(seen.byPhone().get(0).phoneNumber()).isEqualTo(PHONE);
        assertThat(seen.transactions().getContent().get(0).phoneNumber()).isEqualTo(PHONE);
        assertThat(count("pos_key", "whole")).isEqualTo(1);
        assertThat(count("pos_key", "masked")).isZero();
    }

    @Test
    void aPosKey_isMaskedWhenTheHostSaysSo() {
        UUID key = UUID.randomUUID();
        as(CallerDetails.POS_KEY_SUBJECT_PREFIX + key, key, "ROLE_SHOP_USER");

        Dtos.ShopPointsReport seen = phones(true).forCaller(report());

        assertThat(seen.byPhone().get(0).phoneNumber()).isEqualTo("****4567");
        assertThat(count("pos_key", "masked")).isEqualTo(1);
    }

    @Test
    void aPosKey_isWarnedAboutOnceAnHour() {
        UUID key = UUID.randomUUID();
        MutableClock clock = new MutableClock();
        ShopReportPhones phones = new ShopReportPhones(metrics, false, clock);
        as(CallerDetails.POS_KEY_SUBJECT_PREFIX + key, key, "ROLE_SHOP_USER");

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(ShopReportPhones.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> lines =
                new ch.qos.logback.core.read.ListAppender<>();
        lines.start();
        logger.addAppender(lines);
        try {
            phones.forCaller(report());
            phones.forCaller(report());
            assertThat(lines.list).hasSize(1);
            assertThat(lines.list.get(0).getFormattedMessage()).contains(key.toString()).contains("WHOLE")
                    .doesNotContain(PHONE);
            clock.advance(Duration.ofMinutes(61));
            phones.forCaller(report());
            assertThat(lines.list).hasSize(2);
        } finally {
            logger.detachAppender(lines);
        }
        assertThat(count("pos_key", "whole")).isEqualTo(3);
    }

    @Test
    void aNullReport_staysNull() {
        as("person@test.local", UUID.randomUUID(), "ROLE_SHOP_USER");
        assertThat(phones(false).forCaller(null)).isNull();
    }

    // ---------------------------------------------------------------- fixtures

    private ShopReportPhones phones(boolean maskForPosKeys) {
        return new ShopReportPhones(metrics, maskForPosKeys, Clock.systemUTC());
    }

    private double count(String caller, String outcome) {
        return registry.get(DataExposureMetrics.SHOP_REPORT_PHONES).tag("caller", caller).tag("outcome", outcome)
                .counter().count();
    }

    private static void as(String subject, UUID userId, String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken(subject, null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(MERCHANT, SHOP, null, userId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static Dtos.ShopPointsReport report() {
        UUID user = UUID.randomUUID();
        Dtos.ShopTransactionDetail withPhone = new Dtos.ShopTransactionDetail(UUID.randomUUID(), Instant.now(),
                "PURCHASE", "POSTED", PHONE, user, SHOP, "Steers", new BigDecimal("25"), "USD",
                new BigDecimal("125"), "EARN", "POS-1", MERCHANT, null, null);
        Dtos.ShopTransactionDetail noAccount = new Dtos.ShopTransactionDetail(UUID.randomUUID(), Instant.now(),
                "PURCHASE", "POSTED", null, UUID.randomUUID(), SHOP, "Steers", new BigDecimal("5"), "USD",
                new BigDecimal("25"), "EARN", "POS-2", MERCHANT, null, null);
        PageResponse<Dtos.ShopTransactionDetail> txns = PageResponse.<Dtos.ShopTransactionDetail>builder()
                .content(List.of(withPhone, noAccount)).page(0).size(20).totalElements(312).totalPages(16)
                .first(true).last(false).build();
        return new Dtos.ShopPointsReport(SHOP, "Steers", LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31),
                new BigDecimal("150"), BigDecimal.ZERO, new BigDecimal("150"), 312,
                List.of(new Dtos.PointsByPhoneRow(PHONE, new BigDecimal("150"), BigDecimal.ZERO,
                        new BigDecimal("150"), 2)), 7, txns);
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-17T08:00:00Z");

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

package com.innbucks.loyaltyservice.config;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The configuration half of "Outage risks are bounded" (2026-12-17): every app
 * connection's lock_timeout, migrations kept off it, the scheduler pool, and
 * the {@code loyalty.capacity.*} keys binding through the real binder.
 */
class OutageBoundsConfigTest {

    private static String yaml() throws Exception {
        try (InputStream in = OutageBoundsConfigTest.class.getResourceAsStream("/application.yaml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------ lock_timeout

    @Test
    void everyAppConnection_startsWithAFiveSecondLockTimeout_andMigrationsDoNot() throws Exception {
        String yaml = yaml();
        assertThat(yaml).contains("connection-init-sql: SET lock_timeout = '${DB_LOCK_TIMEOUT:5s}'");
        assertThat(yaml).contains("init-sqls: SET lock_timeout = 0");
    }

    @Test
    void afterMigrating_thePoolIsEvicted_soNoConnectionKeepsFlywaysSetting() {
        Flyway flyway = mock(Flyway.class);
        HikariDataSource ds = mock(HikariDataSource.class);
        HikariPoolMXBean pool = mock(HikariPoolMXBean.class);
        when(ds.getHikariPoolMXBean()).thenReturn(pool);

        FlywayLockTimeoutConfig.migrateThenEvict(flyway, ds);

        var order = inOrder(flyway, pool);
        order.verify(flyway).migrate();
        order.verify(pool).softEvictConnections();
    }

    @Test
    void aFailedMigration_stillEvicts_andStillFails() {
        Flyway flyway = mock(Flyway.class);
        doThrow(new IllegalStateException("lock")).when(flyway).migrate();
        HikariDataSource ds = mock(HikariDataSource.class);
        HikariPoolMXBean pool = mock(HikariPoolMXBean.class);
        when(ds.getHikariPoolMXBean()).thenReturn(pool);

        assertThatThrownBy(() -> FlywayLockTimeoutConfig.migrateThenEvict(flyway, ds))
                .isInstanceOf(IllegalStateException.class);
        verify(pool).softEvictConnections();
    }

    @Test
    void aWrappedPool_isFound_andAnythingElseIsLeftAlone() throws Exception {
        HikariDataSource hikari = mock(HikariDataSource.class);
        HikariPoolMXBean pool = mock(HikariPoolMXBean.class);
        when(hikari.getHikariPoolMXBean()).thenReturn(pool);
        DataSource wrapper = mock(DataSource.class);
        when(wrapper.isWrapperFor(HikariDataSource.class)).thenReturn(true);
        when(wrapper.unwrap(HikariDataSource.class)).thenReturn(hikari);

        assertThat(FlywayLockTimeoutConfig.evictPool(wrapper)).isTrue();
        verify(pool).softEvictConnections();
        assertThat(FlywayLockTimeoutConfig.evictPool(mock(DataSource.class))).isFalse();
        assertThat(FlywayLockTimeoutConfig.evictPool(null)).isFalse();
    }

    // ------------------------------------------------------------------ the scheduler pool

    @Test
    void scheduledJobs_runOnAPoolOfFour() throws Exception {
        assertThat(yaml()).contains("size: ${LOYALTY_SCHEDULER_POOL_SIZE:4}");
    }

    // ------------------------------------------------------------------ binding

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LoyaltyConfig.class);

    @Test
    void theCapacityKeys_bind_andMissingOnesDefault() {
        runner.withPropertyValues("loyalty.capacity.export-max-rows=5000",
                        "loyalty.capacity.export-statement-timeout=45s",
                        "loyalty.capacity.max-active-rules=30",
                        "loyalty.capacity.voucher-order-pos-key-mode=ENFORCE",
                        "loyalty.capacity.refusal-evidence-per-hour=0")
                .run(ctx -> {
                    CapacityProperties p = ctx.getBean(CapacityProperties.class);
                    assertThat(p.exportMaxRows()).isEqualTo(5000);
                    assertThat(p.exportStatementTimeout()).isEqualTo(Duration.ofSeconds(45));
                    assertThat(p.maxActiveRules()).isEqualTo(30);
                    assertThat(p.voucherOrderPosKeyMode()).isEqualTo(LimitMode.ENFORCE);
                    assertThat(p.refusalEvidencePerHour()).isZero();
                    assertThat(p.exportMaxConcurrent()).isEqualTo(2);
                    assertThat(p.voucherOrderStaffMode()).isEqualTo(LimitMode.ENFORCE);
                });
    }

    @Test
    void theDefaults_watchTheTill_andEnforceThePortal() {
        runner.run(ctx -> {
            CapacityProperties p = ctx.getBean(CapacityProperties.class);
            assertThat(p).isEqualTo(CapacityProperties.defaults());
            assertThat(p.voucherOrderPosKeyMode()).isEqualTo(LimitMode.WATCH);
            assertThat(p.voucherOrderStaffMode()).isEqualTo(LimitMode.ENFORCE);
            assertThat(p.exportMaxConcurrent()).isEqualTo(2);
            assertThat(p.exportMaxPerCaller()).isEqualTo(1);
            assertThat(p.exportMaxRows()).isEqualTo(100_000);
            assertThat(p.maxActiveRules()).isEqualTo(20);
            assertThat(p.maxActiveCampaigns()).isEqualTo(20);
            assertThat(p.maxMerchantsPerOrganization()).isEqualTo(50);
            assertThat(p.voucherOrderRetentionDays()).isEqualTo(30);
            assertThat(p.voucherOrderMaxOpenPerCaller()).isEqualTo(10);
            assertThat(p.refusalEvidencePerHour()).isEqualTo(20);
        });
    }

    @Test
    void aBadValue_failsTheBoot() {
        runner.withPropertyValues("loyalty.capacity.voucher-order-retention-days=3")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("loyalty.capacity.max-active-campaigns=101")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void theShippedYaml_namesEveryKey_withItsEnvVariable_andTheRecordsDefault() throws Exception {
        String yaml = yaml();
        for (String line : new String[] {
                "export-max-concurrent: ${LOYALTY_EXPORT_MAX_CONCURRENT:2}",
                "export-max-per-caller: ${LOYALTY_EXPORT_MAX_PER_CALLER:1}",
                "export-max-rows: ${LOYALTY_EXPORT_MAX_ROWS:100000}",
                "export-page-size: ${LOYALTY_EXPORT_PAGE_SIZE:500}",
                "export-statement-timeout: ${LOYALTY_EXPORT_STATEMENT_TIMEOUT:30s}",
                "export-retry-after-seconds: ${LOYALTY_EXPORT_RETRY_AFTER_SECONDS:30}",
                "max-active-rules: ${LOYALTY_MAX_ACTIVE_RULES:20}",
                "max-active-campaigns: ${LOYALTY_MAX_ACTIVE_CAMPAIGNS:20}",
                "max-merchants-per-organization: ${LOYALTY_MAX_MERCHANTS_PER_ORGANIZATION:50}",
                "voucher-order-retention-days: ${LOYALTY_VOUCHER_ORDER_RETENTION_DAYS:30}",
                "voucher-order-purge-enabled: ${LOYALTY_VOUCHER_ORDER_PURGE_ENABLED:true}",
                "voucher-order-max-open-per-caller: ${LOYALTY_VOUCHER_ORDER_MAX_OPEN_PER_CALLER:10}",
                "voucher-order-max-open-per-payer: ${LOYALTY_VOUCHER_ORDER_MAX_OPEN_PER_PAYER:10}",
                "voucher-order-pos-key-mode: ${LOYALTY_VOUCHER_ORDER_POS_KEY_MODE:watch}",
                "voucher-order-staff-mode: ${LOYALTY_VOUCHER_ORDER_STAFF_MODE:enforce}",
                "refusal-evidence-per-hour: ${LOYALTY_REFUSAL_EVIDENCE_PER_HOUR:20}",
                "sweep-page-size: ${LOYALTY_SWEEP_PAGE_SIZE:500}",
                "sweep-max-pages: ${LOYALTY_SWEEP_MAX_PAGES:200}",
                "voucher-order-purge-cron: ${LOYALTY_VOUCHER_ORDER_PURGE_CRON:0 55 3 * * *}"}) {
            assertThat(yaml).as(line).contains(line);
        }
    }
}

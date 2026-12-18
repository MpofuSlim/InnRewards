package com.innbucks.loyaltyservice.config;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.sql.SQLException;

/**
 * Keeps the pool's {@code lock_timeout} off the migrations, and the migrations'
 * off the pool (2026-12-17, "Outage risks are bounded" in CLAUDE.md).
 *
 * <p>Every pooled connection starts with {@code SET lock_timeout = '5s'}
 * ({@code spring.datasource.hikari.connection-init-sql}). Flyway borrows its
 * connections from the same pool, so without care a migration whose
 * {@code ALTER TABLE} or {@code CREATE INDEX} queues behind a live
 * transaction would fail after 5 s, where it used to wait. So Flyway runs
 * {@code SET lock_timeout = 0} on every connection it takes
 * ({@code spring.flyway.init-sqls}): migrations behave exactly as before, and
 * one that wants a bound sets its own {@code SET LOCAL lock_timeout}.
 *
 * <p>That {@code SET} is a session setting: the connection would go back to the
 * pool unbounded and stay so until its max-lifetime. This strategy migrates and
 * then soft-evicts the pool, so every connection Flyway touched is closed and
 * the app's connections are all freshly opened with the init SQL. At that point
 * nothing else is using the pool (migration runs before the JPA context).
 */
@Configuration
public class FlywayLockTimeoutConfig {

    private static final Logger log = LoggerFactory.getLogger(FlywayLockTimeoutConfig.class);

    @Bean
    public FlywayMigrationStrategy flywayMigrationStrategy(ObjectProvider<DataSource> dataSource) {
        return flyway -> migrateThenEvict(flyway, dataSource.getIfAvailable());
    }

    /** Migrates, then (whatever the outcome) evicts the connections the migration used. */
    static void migrateThenEvict(Flyway flyway, DataSource dataSource) {
        try {
            flyway.migrate();
        } finally {
            evictPool(dataSource);
        }
    }

    /** Soft-evicts every pooled connection, so the next ones run the pool's init SQL. Never throws. */
    static boolean evictPool(DataSource dataSource) {
        if (dataSource == null) {
            return false;
        }
        try {
            HikariDataSource hikari = dataSource instanceof HikariDataSource h ? h
                    : dataSource.isWrapperFor(HikariDataSource.class) ? dataSource.unwrap(HikariDataSource.class)
                    : null;
            if (hikari == null) {
                return false;
            }
            HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
            if (pool == null) {
                return false; // the pool never started: nothing to evict
            }
            pool.softEvictConnections();
            return true;
        } catch (SQLException | RuntimeException e) {
            log.warn("Could not evict the pool after migrating; connections Flyway used keep lock_timeout 0 "
                    + "until their max-lifetime", e);
            return false;
        }
    }
}

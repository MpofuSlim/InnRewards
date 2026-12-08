package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.entity.Invoice;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.InvoiceRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.service.InvoicingService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FC-80 / V77 against real Postgres: one invoice per merchant per period.
 * Before V77 nothing in the database stopped a second row, so two writers that
 * both passed the service's "already invoiced" check both billed the merchant.
 *
 * <p>The race is FORCED: a holder transaction inserts the same period and holds
 * it uncommitted, the generate runs until Postgres shows it waiting on the
 * index, and only then does the holder commit. The generate cannot have seen
 * the holder's row in its pre-check; the index is what refuses it, and the
 * caller gets {@code INVOICE_EXISTS}, never a 500.
 */
class InvoiceUniquePeriodIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenants;
    @Autowired MerchantRepository merchants;
    @Autowired VoucherRepository vouchers;
    @Autowired InvoiceRepository invoices;
    @Autowired InvoicingService invoicing;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    private Merchant merchant;
    private final LocalDate start = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).minusMonths(3);
    private final LocalDate end = start.plusMonths(1).minusDays(1);

    @BeforeEach
    void seed() {
        Tenant t = new Tenant();
        t.setCode("uqp-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("Unique period");
        UUID tenantId = tenants.save(t).getId();

        Merchant m = new Merchant();
        m.setTenantId(tenantId);
        m.setName("Unique period merchant " + UUID.randomUUID());
        m.setFeeIssuedType(Merchant.FeeType.FIXED);
        m.setFeeIssuedFixed(new BigDecimal("0.50"));
        merchant = merchants.save(m);

        Voucher v = new Voucher();
        v.setTenantId(tenantId);
        v.setMerchantId(merchant.getId());
        v.setCode("8" + String.format("%015d", ThreadLocalRandom.current().nextLong(1_000_000_000_000_000L)));
        v.setSignature("test-signature");
        v.setAssigneePhone("+263771234560");
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setValue(new BigDecimal("5.00"));
        v.setCurrency("USD");
        v.setStatus(Voucher.Status.ISSUED);
        v.setIssuedAt(start.plusDays(2).atStartOfDay().toInstant(ZoneOffset.UTC));
        v.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        vouchers.save(v);

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "finance@innbucks.co.zw", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void insertRaw(Merchant m, LocalDate from, LocalDate to) {
        jdbc.update("""
                INSERT INTO invoices (id, tenant_id, merchant_id, invoice_number, period_start, period_end,
                                      total_amount, currency, status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, 1.00, 'USD', 'PENDING', now())""",
                UUID.randomUUID(), m.getTenantId(), m.getId(),
                "INV-UQ-" + ThreadLocalRandom.current().nextInt(100_000_000, 999_999_999), from, to);
    }

    @Test
    void theDatabaseRefusesASecondInvoiceForOneMerchantAndPeriod() {
        insertRaw(merchant, start, end);
        assertThatThrownBy(() -> insertRaw(merchant, start, end)).isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uq_invoices_merchant_period");
        // Another period of the same merchant is fine.
        insertRaw(merchant, end.plusDays(1), end.plusDays(1));
    }

    @Test
    void twoGeneratesRacingForOnePeriod_billOnce_andTheLoserIsInvoiceExists() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                insertRaw(merchant, start, end);
                held.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();

            var auth = SecurityContextHolder.getContext().getAuthentication();
            Future<Object> generate = pool.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(auth);
                try {
                    return invoicing.generateClosedPeriod(merchants.findById(merchant.getId()).orElseThrow(),
                            start, end, today);
                } catch (Exception e) {
                    return e;
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            awaitAWaiter();
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);

            Object outcome = generate.get(30, TimeUnit.SECONDS);
            assertThat(outcome).isInstanceOfSatisfying(LoyaltyException.class,
                    e -> assertThat(e.getCode()).isEqualTo("INVOICE_EXISTS"));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM invoices WHERE merchant_id = ? AND period_start = ? AND period_end = ?",
                Integer.class, merchant.getId(), start, end)).isEqualTo(1);
    }

    @Test
    void aManualGenerate_thenTheNightlyRun_neverBillTheSameDayTwice() {
        // The operator generates the month; the run that would bill it (any day
        // of the next month) finds it covered.
        Optional<Invoice> manual = invoicing.generateClosedPeriod(merchant, start, end, LocalDate.now(ZoneOffset.UTC));
        assertThat(manual).isPresent();
        merchant.setBillingCycle(Merchant.BillingCycle.MONTHLY);
        merchants.save(merchant);

        invoicing.runPeriodicForAllMerchants(end.plusDays(1));

        assertThat(invoices.findByMerchantIdOrderByPeriodEndDesc(merchant.getId())).hasSize(1);
    }

    @Test
    void v77_refusesToRunOverExistingDuplicates_andChangesNothing() throws IOException {
        String sql;
        try (InputStream in = getClass().getResourceAsStream(
                "/db/migration/V77__invoice_one_per_merchant_period.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String duplicateCheck = sql.substring(sql.indexOf("DO $$"), sql.indexOf("END $$;") + "END $$;".length());

        // Inside one transaction that is rolled back: drop the index, plant a
        // duplicate, and run V77's check exactly as Flyway would.
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            jdbc.execute("DROP INDEX uq_invoices_merchant_period");
            insertRaw(merchant, start, end);
            insertRaw(merchant, start, end);
            jdbc.execute(duplicateCheck);
        })).hasMessageContaining("V77: 1 merchant billing period(s) already have more than one invoice");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_indexes WHERE indexname = 'uq_invoices_merchant_period'",
                Integer.class)).as("the rollback put the index back").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM invoices WHERE merchant_id = ?", Integer.class,
                merchant.getId())).isZero();

        // And over clean data the check passes.
        tx.executeWithoutResult(status -> jdbc.execute(duplicateCheck));
    }

    /** Waits until a session of this database is blocked on a lock (the generate's insert). */
    private void awaitAWaiter() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM pg_stat_activity
                     WHERE datname = current_database() AND wait_event_type = 'Lock'""", Integer.class);
            if (waiting != null && waiting >= 1) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("expected the generate to wait on the holder's row");
    }
}

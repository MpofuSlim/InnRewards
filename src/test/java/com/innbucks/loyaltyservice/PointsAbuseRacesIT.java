package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.config.TransferProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.PointsLedgerRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.QrService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.TransferService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.service.WalletService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * FC-84 (security review 2026-12-08) against real Postgres: the three paths
 * whose holes only show under concurrency.
 *
 * <ul>
 *   <li>The per-operator daily adjustment ceiling: parallel adjustments each
 *       read the same 24-hour total and all passed. The race is FORCED: a holder
 *       transaction takes the operator's advisory lock, every adjustment is
 *       started and seen waiting on it in {@code pg_stat_activity}, then the
 *       holder commits. Without the lock nothing waits and the case fails.</li>
 *   <li>The per-sender transfer count, the same way.</li>
 *   <li>A burst of bad QR consumes from one customer, three times the pool:
 *       each used to hold a connection and wait for a second (the fraud row's
 *       REQUIRES_NEW), so the pool ran dry and the consumes failed with
 *       "could not get a connection" instead of their refusal.</li>
 * </ul>
 */
class PointsAbuseRacesIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenants;
    @Autowired MerchantService merchantService;
    @Autowired UserService userService;
    @Autowired TransactionService transactionService;
    @Autowired TransferService transferService;
    @Autowired WalletService walletService;
    @Autowired QrService qrService;
    @Autowired PointsLedgerRepository ledger;
    @Autowired TransferProperties transferProperties;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @MockitoBean UserServiceClient userServiceClient;

    private UUID tenantId;
    private UUID merchantId;

    @BeforeEach
    void seed() {
        when(userServiceClient.getCustomerTier(anyString()))
                .thenAnswer(inv -> Optional.of(new com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO(
                        inv.getArgument(0), 1, 2)));
        Tenant t = new Tenant();
        t.setCode("fc84-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("FC-84 races");
        tenantId = tenants.save(t).getId();
        merchantId = merchantService.create(tenantId,
                new Dtos.MerchantRequest("FC-84 Store " + UUID.randomUUID().toString().substring(0, 6), "Retail",
                        "USD", Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null))).id();
    }

    @AfterEach
    void restoreTransferLimits() {
        transferService.setLimits(transferProperties, ledger);
    }

    private static String uniquePhone() {
        return "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
    }

    private LoyaltyUser customer() {
        return userService.findOrEnrol(tenantId, uniquePhone(), merchantId);
    }

    private static void as(String phone, UUID userUuid, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("it-caller", null,
                java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(null, null, phone, userUuid));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    // ------------------------------------------------------------ adjustments

    @Test
    void parallelAdjustmentsByOneOperator_stayUnderTheDailyCeiling() throws Exception {
        LoyaltyUser target = customer();
        UUID operator = UUID.randomUUID();
        // Defaults: 5000 a single adjustment, 20000 a day per operator. Ten at
        // 5000 in parallel: exactly four fit.
        List<Object> outcomes = forcedRace("adjustment-operator:" + operator, 10, () -> {
            as(null, operator, "ROLE_MERCHANT_ADMIN");
            return transactionService.adjust(tenantId, target.getId(), merchantId, new BigDecimal("5000"),
                    "counter fix");
        });

        assertThat(outcomes).filteredOn(o -> o instanceof Dtos.TransactionResponse).hasSize(4);
        assertThat(outcomes).filteredOn(o -> o instanceof LoyaltyException)
                .hasSize(6)
                .allSatisfy(e -> assertThat(((LoyaltyException) e).getCode())
                        .isEqualTo("ADJUSTMENT_DAILY_LIMIT_EXCEEDED"));
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(ABS(points_delta)), 0) FROM loyalty_transactions "
                + "WHERE posted_by = ? AND type = 'ADJUSTMENT'", BigDecimal.class, operator))
                .isEqualByComparingTo("20000");
    }

    @Test
    void parallelAdjustmentsToOneCustomer_byManyOperators_stopAtTheCustomersCountCap() throws Exception {
        // 2026-12-16: at most 10 adjustments a customer receives in 24 hours
        // (each texts them). Fifteen operators, each under their own lock, all
        // queue on the customer's: exactly ten land.
        LoyaltyUser target = customer();
        List<Object> outcomes = forcedRace("adjustment-customer:" + target.getId(), 15, () -> {
            as(null, UUID.randomUUID(), "ROLE_MERCHANT_ADMIN");
            return transactionService.adjust(tenantId, target.getId(), merchantId, BigDecimal.ONE, "fix");
        });

        assertThat(outcomes).filteredOn(o -> o instanceof Dtos.TransactionResponse).hasSize(10);
        assertThat(outcomes).filteredOn(o -> o instanceof LoyaltyException)
                .hasSize(5)
                .allSatisfy(e -> assertThat(((LoyaltyException) e).getCode())
                        .isEqualTo("ADJUSTMENT_CUSTOMER_LIMIT_EXCEEDED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_transactions "
                + "WHERE user_id = ? AND type = 'ADJUSTMENT'", Long.class, target.getId())).isEqualTo(10L);
    }

    // ------------------------------------------------------------ transfers

    @Test
    void parallelTransfersFromOneSender_stayUnderTheSendersLimit() throws Exception {
        LoyaltyUser sender = customer();
        LoyaltyUser recipient = customer();
        transactionService.adjust(tenantId, sender.getId(), merchantId, new BigDecimal("1000"), "funding");
        transferService.setLimits(new TransferProperties(null, 3, null), ledger);
        UUID fromWallet = walletService.mainWallet(sender.getPhoneNumber()).getId();

        List<Object> outcomes = forcedRace("transfer-sender:" + fromWallet, 8, () -> {
            as(sender.getPhoneNumber(), UUID.randomUUID(), "ROLE_CUSTOMER");
            return transferService.transfer(tenantId, new Dtos.TransferRequest(sender.getId(), recipient.getId(),
                    null, new BigDecimal("10"), "gift"));
        });

        assertThat(outcomes).filteredOn(o -> o instanceof BigDecimal).hasSize(3);
        assertThat(outcomes).filteredOn(o -> o instanceof LoyaltyException)
                .hasSize(5)
                .allSatisfy(e -> {
                    assertThat(((LoyaltyException) e).getCode()).isEqualTo("TRANSFER_LIMIT_REACHED");
                    assertThat(((LoyaltyException) e).getStatus().value()).isEqualTo(429);
                });
        assertThat(walletService.totalBalance(recipient.getPhoneNumber())).isEqualByComparingTo("30");
    }

    @Test
    void aDustTransfer_isRefused_andCreatesNoAccountForTheNumber() {
        LoyaltyUser sender = customer();
        transactionService.adjust(tenantId, sender.getId(), merchantId, new BigDecimal("100"), "funding");
        String stranger = uniquePhone();
        as(sender.getPhoneNumber(), UUID.randomUUID(), "ROLE_CUSTOMER");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> transferService.transfer(tenantId,
                        new Dtos.TransferRequest(sender.getId(), null, stranger, new BigDecimal("0.00004"), null)))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TRANSFER_WHOLE_POINTS_ONLY"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_users WHERE phone_number = ?",
                Integer.class, stranger)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE phone_number = ?",
                Integer.class, stranger)).isZero();
    }

    // ------------------------------------------------------------ QR consume

    @Test
    void aBurstOfBadQrConsumes_neverExhaustsThePool_andEveryRefusalLeavesEvidence() throws Exception {
        LoyaltyUser scanner = customer();
        int burst = 60;   // three times the it-profile pool (20)
        ExecutorService pool = Executors.newFixedThreadPool(burst);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> results = new ArrayList<>();
        try {
            for (int i = 0; i < burst; i++) {
                String token = "no-such-token-" + UUID.randomUUID();
                results.add(pool.submit(() -> {
                    as(scanner.getPhoneNumber(), UUID.randomUUID(), "ROLE_CUSTOMER");
                    try {
                        go.await();
                        return qrService.consume(tenantId, new Dtos.QrConsumeRequest(token, "sig", scanner.getId(),
                                null));
                    } catch (Exception e) {
                        return e;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            go.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> f : results) {
                outcomes.add(f.get(60, TimeUnit.SECONDS));
            }
            assertThat(outcomes).allSatisfy(o -> {
                assertThat(o).as("every consume got its own refusal, never a pool timeout")
                        .isInstanceOf(LoyaltyException.class);
                assertThat(((LoyaltyException) o).getCode()).isEqualTo("NOT_FOUND");
            });
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fraud_attempts WHERE user_id = ? "
                + "AND reason = 'QR_NOT_FOUND'", Integer.class, scanner.getId()))
                .as("the evidence survived every refusal").isEqualTo(burst);
    }

    // ------------------------------------------------------------ helpers

    /**
     * Holds {@code lockKey}'s advisory lock, starts {@code n} calls, waits until
     * they are all blocked on it, then lets them go. Each outcome is the call's
     * result or the exception it threw.
     */
    private List<Object> forcedRace(String lockKey, int n, Callable<Object> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n + 1);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))",
                        Integer.class, lockKey);
                held.countDown();
                try {
                    assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            List<Future<Object>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                results.add(pool.submit(() -> {
                    try {
                        return call.call();
                    } catch (Exception e) {
                        return e;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            awaitWaiters(n);
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> f : results) {
                outcomes.add(f.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** Waits until at least {@code n} sessions of this database are blocked on a lock. */
    private void awaitWaiters(int n) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM pg_stat_activity
                     WHERE datname = current_database() AND wait_event_type = 'Lock'""", Integer.class);
            if (waiting != null && waiting >= n) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the calls never queued on the lock");
    }
}

package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.service.VoucherPurchaseService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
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
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FC-82 against real Postgres: one card-machine approval code confirms ONE
 * voucher order per merchant in 24 hours, also when two confirmations race.
 *
 * <p>The race is FORCED, not hoped for: a holder transaction takes the
 * (merchant, code) advisory lock first, both confirmations are started and seen
 * waiting on it in {@code pg_stat_activity}, and only then is the holder
 * committed. Without the lock and the look (the code before FC-82) both orders
 * end PAID on one slip.
 */
class CardApprovalCodeReuseIT extends PostgresIntegrationTestBase {

    @Autowired VoucherPurchaseService purchases;
    @Autowired VoucherPurchaseOrderRepository orders;
    @Autowired TenantRepository tenants;
    @Autowired MerchantRepository merchants;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @MockitoBean UserServiceClient userServiceClient;

    private UUID tenantId;
    private UUID merchantA;
    private UUID merchantB;

    @BeforeEach
    void seed() {
        Tenant t = new Tenant();
        t.setCode("fc82-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("FC-82 card codes");
        tenantId = tenants.save(t).getId();
        merchantA = merchant("Alpha Gifts");
        merchantB = merchant("Beta Gifts");
    }

    private UUID merchant(String name) {
        Merchant m = new Merchant();
        m.setTenantId(tenantId);
        m.setName(name + " " + UUID.randomUUID().toString().substring(0, 6));
        m.setCurrency("USD");
        return merchants.save(m).getId();
    }

    private static void asSuperAdmin() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("it-cashier@example.test", null,
                        List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
    }

    private String order(UUID merchantId) {
        asSuperAdmin();
        return purchases.create(tenantId, new Dtos.PurchaseVoucherRequest(merchantId, null,
                new BigDecimal("5.00"), "USD", null, "+263771234567", "Tendai Moyo", null,
                "Tawanda Mpofu", "+263782608767", null, null, null)).orderRef();
    }

    private VoucherPurchaseOrder reload(String ref) {
        return orders.findByOrderRef(ref).orElseThrow();
    }

    @Test
    void theIndexServingTheLookup_exists() {
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_indexes WHERE tablename = 'voucher_purchase_orders' "
                        + "AND indexname = 'idx_vpo_card_approval_code'", Integer.class)).isEqualTo(1);
    }

    @Test
    void aSecondOrderWithTheSameCode_atTheSameMerchant_isRefused_anotherMerchantIsNot() {
        String first = order(merchantA);
        String second = order(merchantA);
        String elsewhere = order(merchantB);

        purchases.confirmCardPos(tenantId, first, "A1B2C3", null);
        assertThatThrownBy(() -> purchases.confirmCardPos(tenantId, second, "a1b2c3", null))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("APPROVAL_CODE_ALREADY_USED");
                    assertThat(ex.getStatus().value()).isEqualTo(409);
                });
        assertThat(reload(second).getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        assertThat(reload(second).getVoucherId()).isNull();

        // The same order's double-click is still a replay, not a refusal.
        assertThat(purchases.confirmCardPos(tenantId, first, "A1B2C3", null).status()).isEqualTo("PAID");
        // A code is the merchant's own: another merchant's slip may carry it.
        assertThat(purchases.confirmCardPos(tenantId, elsewhere, "A1B2C3", null).status()).isEqualTo("PAID");
        // Another code at the first merchant is fine.
        assertThat(purchases.confirmCardPos(tenantId, second, "D4E5F6", null).status()).isEqualTo("PAID");
    }

    @Test
    void aCodeUsedMoreThan24HoursAgo_mayBeUsedAgain() {
        String old = order(merchantA);
        String fresh = order(merchantA);
        purchases.confirmCardPos(tenantId, old, "Q1W2E3", null);
        jdbc.update("UPDATE voucher_purchase_orders SET paid_at = now() - interval '25 hours' WHERE order_ref = ?",
                old);

        assertThat(purchases.confirmCardPos(tenantId, fresh, "Q1W2E3", null).status()).isEqualTo("PAID");
    }

    @Test
    void twoConfirmationsOfOneCodeRacing_onlyOneOrderIsPaid() throws Exception {
        String one = order(merchantA);
        String two = order(merchantA);
        String code = "R4C3E2";

        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended("
                        + "'card-approval:' || ? || ':' || ?, 0))", Integer.class, merchantA.toString(), code);
                held.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();

            List<Future<Object>> results = new ArrayList<>();
            for (String ref : List.of(one, two)) {
                results.add(pool.submit(() -> {
                    asSuperAdmin();
                    try {
                        return purchases.confirmCardPos(tenantId, ref, code, null);
                    } catch (Exception e) {
                        return e;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            awaitWaiters(2);
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);

            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> f : results) {
                outcomes.add(f.get(30, TimeUnit.SECONDS));
            }
            assertThat(outcomes).filteredOn(o -> o instanceof Dtos.VoucherPurchaseOrderResponse).hasSize(1);
            assertThat(outcomes).filteredOn(o -> o instanceof LoyaltyException)
                    .singleElement()
                    .satisfies(e -> assertThat(((LoyaltyException) e).getCode()).isEqualTo("APPROVAL_CODE_ALREADY_USED"));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM voucher_purchase_orders WHERE merchant_id = ? "
                + "AND paid_via = 'CARD_POS' AND card_approval_code = ?", Integer.class, merchantA, code))
                .as("one slip, one paid order").isEqualTo(1);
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
        throw new AssertionError("the confirmations never queued on the approval code's lock");
    }
}

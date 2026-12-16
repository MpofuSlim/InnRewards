package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.config.IssuanceProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The issuance limits (2026-12-16) against real Postgres: the three budget sums
 * count only POSTED issuing rows of their subject inside the window (a reversed
 * earn, a transfer's credit leg, an adjustment and a burn never count), each sum
 * uses its index, the transfer value window counts only the sender's own
 * {@code transfer-out} rows, and an ENFORCED refusal leaves nothing behind, not
 * even the PENDING account the earn made for a new phone.
 */
class IssuanceBudgetPostgresIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenants;
    @Autowired MerchantService merchantService;
    @Autowired UserService userService;
    @Autowired WalletService walletService;
    @Autowired TransactionService transactionService;
    @Autowired TransferService transferService;
    @Autowired IssuanceGuard issuanceGuard;
    @Autowired LoyaltyTransactionRepository transactions;
    @Autowired LoyaltyMetrics metrics;
    @Autowired MeterRegistry meterRegistry;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @MockitoBean UserServiceClient userServiceClient;

    private UUID tenantId;
    private UUID merchantId;
    private UUID otherMerchantId;
    private UUID customerId;
    private final UUID poster = UUID.randomUUID();
    private final UUID shop = UUID.randomUUID();
    private final Instant now = Instant.now();

    @BeforeEach
    void seed() {
        when(userServiceClient.getCustomerTier(anyString()))
                .thenAnswer(inv -> Optional.of(new CustomerTierResponseDTO(inv.getArgument(0), 1, 2)));
        Tenant t = new Tenant();
        t.setCode("issuance-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("Issuance budgets");
        tenantId = tenants.save(t).getId();
        merchantId = merchant("Budget Store");
        otherMerchantId = merchant("Other Store");
        customerId = userService.findOrEnrol(tenantId, uniquePhone(), merchantId).getId();
    }

    @AfterEach
    void restoreTheConfiguredGuard() {
        transactionService.setIssuanceGuard(issuanceGuard);
    }

    private UUID merchant(String name) {
        return merchantService.create(tenantId, new Dtos.MerchantRequest(name + " " + UUID.randomUUID(), "Retail",
                "USD", Merchant.BillingCycle.MONTHLY,
                new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null),
                new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null))).id();
    }

    private static String uniquePhone() {
        return "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
    }

    /** One loyalty_transactions row, written as the earn and its neighbours write them. */
    private void row(UUID merchant, UUID postedBy, UUID shopId, TransactionType type, String status,
                     String points, Duration age) {
        jdbc.update("""
                INSERT INTO loyalty_transactions (id, tenant_id, merchant_id, user_id, type, currency,
                                                  points_delta, status, created_at, posted_by, shop_id)
                VALUES (?, ?, ?, ?, ?, 'USD', ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), tenantId, merchant, customerId, type.name(), new BigDecimal(points),
                status, Timestamp.from(now.minus(age)), postedBy, shopId);
    }

    private BigDecimal byPoster(UUID p) {
        return transactions.sumIssuedByPosterSince(p, now.minus(Duration.ofHours(24)),
                IssuanceGuard.NON_EARNING_TYPE_NAMES);
    }

    private BigDecimal atShop(UUID s) {
        return transactions.sumIssuedAtShopSince(tenantId, s, now.minus(Duration.ofHours(24)),
                IssuanceGuard.NON_EARNING_TYPE_NAMES);
    }

    private BigDecimal byMerchant(UUID m) {
        return transactions.sumIssuedByMerchantSince(m, now.minus(Duration.ofHours(24)),
                IssuanceGuard.NON_EARNING_TYPE_NAMES);
    }

    // ------------------------------------------------------------------ the sums

    @Test
    @DisplayName("each budget counts only POSTED issuing rows of its subject, inside the window")
    void theBudgetSums_countOnlyIssuance() {
        Duration hour = Duration.ofHours(1);
        // Counted by poster, shop and merchant.
        row(merchantId, poster, shop, TransactionType.PURCHASE, "POSTED", "100", hour);
        row(merchantId, poster, shop, TransactionType.QR_PAY, "POSTED", "50", Duration.ofHours(23));
        // Never counted: reversed, a reversal's compensation, a transfer's credit
        // leg, a burn, a 0-point earn, and an earn from before the window.
        row(merchantId, poster, shop, TransactionType.PURCHASE, "REVERSED", "1000", hour);
        row(merchantId, poster, shop, TransactionType.ADJUSTMENT, "POSTED", "2000", hour);
        row(merchantId, poster, shop, TransactionType.TRANSFER, "POSTED", "3000", hour);
        row(merchantId, poster, shop, TransactionType.REDEMPTION, "POSTED", "-500", hour);
        row(merchantId, poster, shop, TransactionType.PURCHASE, "POSTED", "0", hour);
        row(merchantId, poster, shop, TransactionType.PURCHASE, "POSTED", "7000", Duration.ofHours(25));
        // Another poster at another shop of the merchant: the merchant's only.
        UUID otherShop = UUID.randomUUID();
        row(merchantId, UUID.randomUUID(), otherShop, TransactionType.CARD_PAYMENT, "POSTED", "11", hour);
        // The poster at another merchant: the poster's only.
        row(otherMerchantId, poster, UUID.randomUUID(), TransactionType.PURCHASE, "POSTED", "13", hour);
        // A server-to-server earn: no poster, no shop.
        row(merchantId, null, null, TransactionType.PURCHASE, "POSTED", "17", hour);

        assertThat(byPoster(poster)).isEqualByComparingTo("163");     // 100 + 50 + 13
        assertThat(atShop(shop)).isEqualByComparingTo("150");          // 100 + 50
        assertThat(atShop(otherShop)).isEqualByComparingTo("11");
        assertThat(byMerchant(merchantId)).isEqualByComparingTo("178"); // 100 + 50 + 11 + 17
        assertThat(byMerchant(otherMerchantId)).isEqualByComparingTo("13");
        assertThat(byPoster(UUID.randomUUID())).isEqualByComparingTo("0");
    }

    @Test
    void aShopIsSummedWithinItsTenant() {
        row(merchantId, poster, shop, TransactionType.PURCHASE, "POSTED", "100", Duration.ofHours(1));
        assertThat(transactions.sumIssuedAtShopSince(UUID.randomUUID(), shop, now.minus(Duration.ofHours(24)),
                IssuanceGuard.NON_EARNING_TYPE_NAMES)).isEqualByComparingTo("0");
    }

    // ------------------------------------------------------------------ the indexes

    @Test
    @DisplayName("EXPLAIN: each budget sum can use its index (V81 for the poster)")
    void eachSumUsesItsIndex() {
        assertThat(explain(LoyaltyTransactionRepository.ISSUED_BY_POSTER_SQL))
                .contains("idx_txn_posted_by_created_at");
        assertThat(explain(LoyaltyTransactionRepository.ISSUED_AT_SHOP_SQL))
                .contains("idx_txn_tenant_shop_created");
        assertThat(explain(LoyaltyTransactionRepository.ISSUED_BY_MERCHANT_SQL))
                .contains("idx_txn_merchant_created_at");
    }

    /**
     * The repository's own statement with literal binds, under
     * {@code enable_seqscan = off} for this transaction only: on a test-sized
     * table the planner would rightly prefer a scan, so this proves the index
     * MATCHES the predicate, not that it wins at any particular row count.
     */
    private String explain(String sql) {
        String literal = sql
                .replace(":poster", "'" + poster + "'::uuid")
                .replace(":tenantId", "'" + tenantId + "'::uuid")
                .replace(":shopId", "'" + shop + "'::uuid")
                .replace(":merchantId", "'" + merchantId + "'::uuid")
                .replace(":since", "TIMESTAMPTZ '2026-01-01 00:00:00+00'")
                .replace(":excluded", "'ADJUSTMENT','REDEMPTION','TRANSFER'");
        return new TransactionTemplate(transactionManager).execute(status -> {
            jdbc.execute("SET LOCAL enable_seqscan = off");
            return String.join("\n", jdbc.queryForList("EXPLAIN " + literal, String.class));
        });
    }

    // ------------------------------------------------------------------ the transfer window

    @Test
    @DisplayName("the transfer value window counts only the sender's own transfer-out rows inside the window")
    void theTransferWindow_countsOnlyTheSendersTransferOut() {
        UUID sender = walletService.mainWallet(uniquePhone()).getId();
        UUID other = walletService.mainWallet(uniquePhone()).getId();
        ledger(sender, "transfer-out", "-100", Duration.ofHours(1));
        ledger(sender, "transfer-out", "-50", Duration.ofHours(23));
        ledger(sender, "transfer-out", "-7000", Duration.ofHours(25));   // before the window
        ledger(sender, "transfer-in", "300", Duration.ofHours(1));       // received, not sent
        ledger(sender, "earn:PURCHASE", "1000", Duration.ofHours(1));
        ledger(sender, "reverse:refund", "-40", Duration.ofHours(1));
        ledger(other, "transfer-out", "-999", Duration.ofHours(1));      // another sender

        assertThat(transferService.pointsSentInWindow(sender)).isEqualByComparingTo("150");
        assertThat(transferService.pointsSentInWindow(other)).isEqualByComparingTo("999");
        assertThat(transferService.pointsSentInWindow(UUID.randomUUID())).isEqualByComparingTo("0");
    }

    private void ledger(UUID walletId, String reason, String delta, Duration age) {
        jdbc.update("""
                INSERT INTO points_ledger (id, tenant_id, wallet_id, transaction_id, delta, balance_after, reason,
                                           created_at)
                VALUES (?, ?, ?, NULL, ?, 0, ?, ?)
                """, UUID.randomUUID(), tenantId, walletId, new BigDecimal(delta), reason,
                Timestamp.from(now.minus(age)));
    }

    // ------------------------------------------------------------------ end to end

    private Dtos.TransactionRequest earn(String phone, TransactionType type) {
        return new Dtos.TransactionRequest(merchantId, null, phone, type, new BigDecimal("10"), "USD",
                "IT-" + UUID.randomUUID());
    }

    private double typeCount(String outcome) {
        return meterRegistry.get("loyalty.issuance.limit").tag("check", "type").tag("outcome", outcome)
                .counter().count();
    }

    @Test
    @DisplayName("the shipped guard is in WATCH: a TRANSFER-typed earn posts as before and is counted")
    void theShippedGuard_watches() {
        assertThat(issuanceGuard.properties()).isEqualTo(IssuanceProperties.defaults());
        String phone = uniquePhone();
        double before = typeCount("would_refuse");

        transactionService.post(tenantId, merchantId, earn(phone, TransactionType.TRANSFER), null,
                EarnChannel.CHECKOUT_S2S);

        assertThat(typeCount("would_refuse")).isEqualTo(before + 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_transactions WHERE merchant_id = ? "
                + "AND type = 'TRANSFER'", Long.class, merchantId)).isEqualTo(1L);
    }

    @Test
    @DisplayName("ENFORCE: a refused earn writes nothing, not even the new phone's PENDING account")
    void anEnforcedRefusal_writesNothing() {
        transactionService.setIssuanceGuard(new IssuanceGuard(new IssuanceProperties(LimitMode.ENFORCE,
                LimitMode.ENFORCE, null, LimitMode.ENFORCE, null, LimitMode.ENFORCE, null, LimitMode.ENFORCE,
                null, null, null, null), transactions, metrics));
        String phone = uniquePhone();
        long rowsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_transactions", Long.class);

        assertThatThrownBy(() -> transactionService.post(tenantId, merchantId,
                earn(phone, TransactionType.ADJUSTMENT), null, EarnChannel.CHECKOUT_S2S))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("EARN_TYPE_NOT_ALLOWED"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_transactions", Long.class))
                .isEqualTo(rowsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_users WHERE phone_number = ?", Long.class,
                phone)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE phone_number = ?", Long.class, phone))
                .isZero();

        // The same guard lets an ordinary earn through.
        LoyaltyUser customer = userService.findOrEnrol(tenantId, uniquePhone(), merchantId);
        transactionService.post(tenantId, merchantId, new Dtos.TransactionRequest(merchantId, customer.getId(),
                null, TransactionType.PURCHASE, new BigDecimal("10"), "USD", "IT-" + UUID.randomUUID()), null,
                EarnChannel.CHECKOUT_S2S);
    }
}

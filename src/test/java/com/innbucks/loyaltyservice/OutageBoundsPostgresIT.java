package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.ReportingService;
import com.innbucks.loyaltyservice.service.RuleAdminService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * "Outage risks are bounded" (2026-12-17) against real Postgres: every pooled
 * connection waits at most 5 s for a lock and the wait's refusal is a 503
 * TRY_AGAIN; the unpaid-order purge deletes only what it may; the export's
 * keyset pages read every row exactly once; the earn path's two bounded rule
 * reads return what the single query did; the open-order counts; V84's indexes.
 */
class OutageBoundsPostgresIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenants;
    @Autowired MerchantService merchantService;
    @Autowired RuleAdminService ruleAdmin;
    @Autowired UserService userService;
    @Autowired LoyaltyRuleRepository rules;
    @Autowired LoyaltyTransactionRepository transactions;
    @Autowired VoucherPurchaseOrderRepository orders;
    @Autowired ReportingService reporting;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactionManager;

    @MockitoBean UserServiceClient userServiceClient;

    private UUID tenantId;
    private UUID merchantId;

    @BeforeEach
    void seed() {
        when(userServiceClient.getCustomerTier(anyString()))
                .thenAnswer(inv -> Optional.of(new CustomerTierResponseDTO(inv.getArgument(0), 1, 2)));
        Tenant t = new Tenant();
        t.setCode("outage-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("Outage bounds");
        tenantId = tenants.save(t).getId();
        merchantId = merchantService.create(tenantId, new Dtos.MerchantRequest("Bounds Store " + UUID.randomUUID(),
                "Retail", "USD", Merchant.BillingCycle.MONTHLY,
                new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null),
                new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null))).id();
    }

    // ------------------------------------------------------------------ lock_timeout

    @Test
    void everyPooledConnection_hasTheFiveSecondLockTimeout() {
        assertThat(jdbc.queryForObject("SHOW lock_timeout", String.class)).isEqualTo("5s");
    }

    @Test
    void aLockWaitPastTheTimeout_isRefused_andAnswered503TryAgain() throws Exception {
        long key = Math.floorMod(System.nanoTime(), 1_000_000_000L);
        // A second session holds the lock (a raw connection, outside the pool's settings).
        try (Connection holder = dataSource.getConnection(); Statement st = holder.createStatement()) {
            st.execute("SELECT pg_advisory_lock(" + key + ")");
            long start = System.nanoTime();
            Throwable thrown = null;
            try {
                new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                        jdbc.queryForObject("SELECT pg_advisory_xact_lock(" + key + ")::text", String.class));
            } catch (RuntimeException e) {
                thrown = e;
            } finally {
                st.execute("SELECT pg_advisory_unlock(" + key + ")");
            }
            Duration waited = Duration.ofNanos(System.nanoTime() - start);
            // Through JdbcTemplate Spring does NOT translate 55P03 (it arrives as an
            // UncategorizedSQLException); through JPA Hibernate makes it a lock
            // exception. Either way the handler must find the SQLState and answer 503.
            assertThat(thrown).isNotNull();
            assertThat(sqlState(thrown)).isEqualTo("55P03");
            assertThat(waited).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(15));
            org.springframework.http.ResponseEntity<? extends com.innbucks.loyaltyservice.dto.ApiResult<?>> resp =
                    thrown instanceof PessimisticLockingFailureException plf
                            ? new GlobalExceptionHandler().handle(plf)
                            : new GlobalExceptionHandler().handle((Exception) thrown);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(resp.getBody().getCode()).isEqualTo("TRY_AGAIN");
        }
    }

    private static String sqlState(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof java.sql.SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ the order purge

    private VoucherPurchaseOrder order(Instant expiresAt, java.util.function.Consumer<VoucherPurchaseOrder> shape) {
        VoucherPurchaseOrder o = new VoucherPurchaseOrder();
        o.setOrderRef("VCH-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase());
        o.setTenantId(tenantId);
        o.setMerchantId(merchantId);
        o.setAmount(new BigDecimal("5.0000"));
        o.setCurrency("USD");
        o.setPayerPhone("+263771234567");
        o.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        o.setUsageLimit(1);
        o.setExpiresAt(expiresAt);
        o.setCreatedAt(expiresAt.minus(30, ChronoUnit.MINUTES));
        shape.accept(o);
        return orders.save(o);
    }

    @Test
    void thePurge_deletesOnlyOldUnpaidOrders() {
        Instant old = Instant.now().minus(40, ChronoUnit.DAYS);
        Instant cutoff = Instant.now().minus(30, ChronoUnit.DAYS);
        UUID abandoned = order(old, o -> { }).getId();
        UUID recent = order(Instant.now().minus(5, ChronoUnit.DAYS), o -> { }).getId();
        UUID paid = order(old, o -> {
            o.setStatus(VoucherPurchaseOrder.Status.PAID);
            o.setPaidAt(old);
            o.setPaymentRef("PAY-1");
        }).getId();
        UUID partner = order(old, o -> o.setPartnerId(UUID.randomUUID())).getId();
        UUID payAtRedeem = order(old, o -> {
            o.setPartnerId(UUID.randomUUID());
            o.setPayAtRedeem(true);
            o.setReservedCode("RES-" + UUID.randomUUID());
        }).getId();
        UUID liveWindow = order(old, o -> o.setElectronicPaymentUntil(Instant.now())).getId();
        UUID withRef = order(old, o -> o.setPaymentRef("PAY-2")).getId();

        int deleted = new TransactionTemplate(transactionManager).execute(s -> orders.purgeUnpaidBefore(cutoff, 500));

        Set<UUID> left = orders.findAllById(List.of(abandoned, recent, paid, partner, payAtRedeem, liveWindow, withRef))
                .stream().map(VoucherPurchaseOrder::getId).collect(Collectors.toSet());
        assertThat(left).doesNotContain(abandoned)
                .contains(recent, paid, partner, payAtRedeem, liveWindow, withRef);
        assertThat(deleted).isGreaterThanOrEqualTo(1);
    }

    @Test
    void theOpenOrderCounts_seeOnlyOpenStaffOrders_andV84sIndexesExist() {
        UUID issuer = UUID.randomUUID();
        Instant now = Instant.now();
        order(now.plus(20, ChronoUnit.MINUTES), o -> o.setIssuerUserId(issuer));
        order(now.plus(10, ChronoUnit.MINUTES), o -> o.setIssuerUserId(issuer));
        order(now.minus(1, ChronoUnit.MINUTES), o -> o.setIssuerUserId(issuer));          // expired
        order(now.plus(20, ChronoUnit.MINUTES), o -> {                                     // paid
            o.setIssuerUserId(issuer);
            o.setStatus(VoucherPurchaseOrder.Status.PAID);
        });

        assertThat(orders.countOpenByIssuer(issuer, now)).isEqualTo(2);
        assertThat(orders.firstOpenExpiryByIssuer(issuer, now))
                .isCloseTo(now.plus(10, ChronoUnit.MINUTES), org.assertj.core.api.Assertions.within(1, ChronoUnit.SECONDS));

        // On a near-empty table the planner may pick any index, so pin V84's
        // definition rather than a plan.
        String def = jdbc.queryForObject(
                "SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_vpo_issuer_open'", String.class);
        assertThat(def).contains("issuer_user_id").contains("expires_at").contains("PENDING_PAYMENT");
        String purgeDef = jdbc.queryForObject(
                "SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_vpo_unpaid_expires'", String.class);
        assertThat(purgeDef).contains("expires_at").contains("paid_at IS NULL");
    }

    // ------------------------------------------------------------------ the export's keyset pages

    @Test
    void theExportKeyset_readsEveryRowOnce_evenWithIdenticalTimestamps() {
        UUID userId = userService.findOrEnrol(tenantId,
                "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L)), merchantId).getId();
        Instant at = LocalDate.now(ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC).plusSeconds(3600);
        for (int i = 0; i < 7; i++) {
            LoyaltyTransaction t = new LoyaltyTransaction();
            t.setTenantId(tenantId);
            t.setMerchantId(merchantId);
            t.setUserId(userId);
            t.setType(TransactionType.PURCHASE);
            t.setPointsDelta(BigDecimal.ONE);
            t.setReference("KEYSET-" + i + "-" + UUID.randomUUID());
            t.setCreatedAt(i < 4 ? at : at.plusSeconds(i)); // four share one instant
            transactions.save(t);
        }

        StringWriter out = new StringWriter();
        reporting.setCapacity(new com.innbucks.loyaltyservice.config.CapacityProperties(null, null, null, 2, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        try {
            ReportingService.ExportResult r = reporting.writeCsv(out, tenantId, Set.of(merchantId),
                    LocalDate.now(ZoneOffset.UTC), LocalDate.now(ZoneOffset.UTC));
            assertThat(r.rows()).isEqualTo(7);
            assertThat(r.truncated()).isFalse();
        } finally {
            reporting.setCapacity(com.innbucks.loyaltyservice.config.CapacityProperties.defaults());
        }
        List<String> ids = out.toString().lines().skip(1).map(l -> l.split(",")[0]).toList();
        assertThat(ids).hasSize(7).doesNotHaveDuplicates();
    }

    // ------------------------------------------------------------------ the earn path's rule reads

    @Test
    void theBoundedRuleReads_returnTheMerchantsRulesFirst_thenTheTenantWideOnes() {
        Dtos.RuleRequest global = new Dtos.RuleRequest(null, TransactionType.PURCHASE, BigDecimal.ONE, null, null,
                "MAIN", null, null, null, null, null);
        Dtos.RuleRequest own = new Dtos.RuleRequest(merchantId, TransactionType.PURCHASE, new BigDecimal("2"),
                null, null, "MAIN", null, null, null, null, null);
        LoyaltyRule g = ruleAdmin.createRule(tenantId, null, global);
        LoyaltyRule m = ruleAdmin.createRule(tenantId, merchantId, own);

        List<LoyaltyRule> applicable = rules.findApplicable(tenantId, merchantId, TransactionType.PURCHASE);
        assertThat(applicable).extracting(LoyaltyRule::getId).containsExactly(m.getId(), g.getId());
        assertThat(rules.findApplicable(tenantId, null, TransactionType.PURCHASE))
                .extracting(LoyaltyRule::getId).containsExactly(g.getId());
        assertThat(rules.findApplicableOfMerchant(tenantId, merchantId, TransactionType.PURCHASE, PageRequest.of(0, 1)))
                .hasSize(1);
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.ExportAuditRecord;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.ExportAuditRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.RuleAdminService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.MerchantFixtures;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The export record (V87) through the real chain and Postgres: the trigger
 * refuses UPDATE and DELETE whoever asks; a completed and a truncated export
 * each write exactly one row with the rows the client got; a failed audit write
 * leaves the CSV byte for byte the same; no till, cashier or support-portal
 * token can reach an export or the record; the record is SUPER_ADMIN's.
 *
 * <p>The row cap is 3 in this class, so a fifth earn makes a truncated export.
 */
@TestPropertySource(properties = "loyalty.capacity.export-max-rows=3")
class ExportAuditFlowIT extends ControllerSecurityTestBase {

    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;
    @MockitoSpyBean ExportAuditRepository exportAudit;

    @Autowired MerchantService merchantService;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired TransactionService transactionService;
    @Autowired ShopRepository shopRepository;
    @Autowired JdbcTemplate jdbc;

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;

    @BeforeEach
    void seed() {
        reset(exportAudit);
        asPlatform();
        tenantId = newTenant("export-audit");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Audit Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        ruleAdminService.createRule(tenantId, merchantId, new Dtos.RuleRequest(null, TransactionType.PURCHASE,
                BigDecimal.ONE, BigDecimal.ONE, null, null, null, null));
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName("Audit Cafe Samora Machel");
        shopId = shopRepository.save(shop).getId();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------ append-only

    @Test
    void theTrigger_refusesUpdateAndDelete_whoeverAsks() {
        ExportAuditRecord r = new ExportAuditRecord();
        r.setExportKind("transactions");
        r.setOutcome("completed");
        r.setCallerKind("SUPER_ADMIN");
        r.setTenantId(tenantId);
        r.setStartedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        r.setFinishedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        r.setRowsWritten(7L);
        Long id = exportAudit.save(r).getId();

        assertThatThrownBy(() -> jdbc.update("UPDATE export_audit SET rows_written = 0 WHERE id = ?", id))
                .hasStackTraceContaining("export_audit is append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM export_audit WHERE id = ?", id))
                .hasStackTraceContaining("export_audit is append-only");
        assertThat(jdbc.queryForObject("SELECT rows_written FROM export_audit WHERE id = ?", Long.class, id))
                .isEqualTo(7L);
        // The CHECKs hold the vocabulary.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO export_audit (export_kind, outcome, caller_kind, "
                + "started_at, finished_at) VALUES ('payouts', 'completed', 'OTHER', now(), now())"))
                .hasStackTraceContaining("chk_export_audit_kind");
    }

    // ------------------------------------------------------------ one row per export

    @Test
    void aCompletedExport_writesExactlyOneRow_withItsRowCount() throws Exception {
        earn(2);
        MvcResult r = mockMvc.perform(export(superAdmin()).header("X-Real-IP", "196.27.110.14"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(r.getResponse().getContentAsString().lines()).hasSize(3);

        List<Map<String, Object>> rows = rowsForTenant();
        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.get(0);
        assertThat(row.get("export_kind")).isEqualTo("transactions");
        assertThat(row.get("outcome")).isEqualTo("completed");
        assertThat(((Number) row.get("rows_written")).longValue()).isEqualTo(2L);
        assertThat(row.get("caller_kind")).isEqualTo("SUPER_ADMIN");
        assertThat(row.get("caller_subject")).isEqualTo("super@test.local");
        assertThat(row.get("scope_level")).isEqualTo("TENANT");
        assertThat(row.get("client_ip")).isEqualTo("196.27.110.14");
        assertThat((String) row.get("filters")).contains("\"from\":\"" + today() + "\"");
    }

    @Test
    void aTruncatedExport_writesExactlyOneRow_markedTruncated() throws Exception {
        earn(5);
        mockMvc.perform(export(superAdmin()))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Export-Truncated", "true"))
                .andExpect(header().string("X-Export-Row-Limit", "3"));

        List<Map<String, Object>> rows = rowsForTenant();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("outcome")).isEqualTo("truncated");
        assertThat(((Number) rows.get(0).get("rows_written")).longValue()).isEqualTo(3L);
    }

    @Test
    void anAuditWriteThatFails_leavesTheCsvByteForByteTheSame() throws Exception {
        earn(2);
        String clean = mockMvc.perform(export(superAdmin())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(rowsForTenant()).hasSize(1);

        doThrow(new org.springframework.dao.DataAccessResourceFailureException("audit table gone"))
                .when(exportAudit).save(any());
        MvcResult r = mockMvc.perform(export(superAdmin()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("transactions.csv")))
                .andReturn();

        assertThat(r.getResponse().getContentAsString()).isEqualTo(clean);
        assertThat(rowsForTenant()).as("the second attempt's row was lost, the file was not").hasSize(1);
    }

    @Test
    void aReadOnlyReader_isRecordedAsOne() throws Exception {
        earn(1);
        mockMvc.perform(export(bearer(TestJwtFactory.builder("dev@innbucks.co.zw").role("PRODUCT_OFFICER")
                        .permissions(List.of("loyalty-reports:read")).sign(jwtSecret))))
                .andExpect(status().isOk());
        assertThat(rowsForTenant()).singleElement()
                .satisfies(row -> assertThat(row.get("caller_kind")).isEqualTo("REPORTS_READER"));
    }

    // ------------------------------------------------------------ partners never reach an export

    @Test
    void noTillCashierOrSupportPortalToken_reachesAnExportOrTheRecord() throws Exception {
        earn(1);
        UUID keyId = UUID.randomUUID();
        List<String> partners = List.of(
                bearer(TestJwtFactory.posKey(keyId, merchantId, shopId, jwtSecret)),
                bearer(TestJwtFactory.shopUser("cashier@shop.example", merchantId, shopId, jwtSecret)),
                bearer(TestJwtFactory.builder("agent@bank.example").role("CALL_CENTER_AGENT")
                        .permissions(List.of("loyalty-support:read", "loyalty-support:manage",
                                "loyalty-support:supervise")).sign(jwtSecret)));
        for (String token : partners) {
            mockMvc.perform(export(token)).andExpect(status().isForbidden());
            mockMvc.perform(get("/loyalty/reports/vouchers/export").headers(headers(token)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/loyalty/reports/vouchers/export/operator").headers(headers(token)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/loyalty/reports/exports/audit").headers(headers(token)))
                    .andExpect(status().isForbidden());
        }
        assertThat(rowsForTenant()).as("refused before the export ran: nothing recorded").isEmpty();
    }

    // ------------------------------------------------------------ the read

    @Test
    void theRecord_isSuperAdminsOnly_newestFirst_andFiltersByTenant() throws Exception {
        earn(1);
        mockMvc.perform(export(superAdmin())).andExpect(status().isOk());
        mockMvc.perform(export(superAdmin())).andExpect(status().isOk());

        mockMvc.perform(get("/loyalty/reports/exports/audit").header("Authorization", superAdmin())
                        .param("tenantId", tenantId.toString()).param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.size").value(100))
                .andExpect(jsonPath("$.data.content[0].kind").value("transactions"))
                .andExpect(jsonPath("$.data.content[0].outcome").value("completed"))
                .andExpect(jsonPath("$.data.content[0].rowsWritten").value(1))
                .andExpect(jsonPath("$.data.content[0].tenantId").value(tenantId.toString()))
                .andExpect(jsonPath("$.data.content[0].filters.from").value(today().toString()));

        mockMvc.perform(get("/loyalty/reports/exports/audit").header("Authorization",
                        bearer(TestJwtFactory.merchantAdmin("admin@westgate.co.zw", jwtSecret))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/loyalty/reports/exports/audit").header("Authorization",
                        bearer(TestJwtFactory.builder("dev@innbucks.co.zw").role("PRODUCT_OFFICER")
                                .permissions(List.of("loyalty-reports:read")).sign(jwtSecret))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/loyalty/reports/exports/audit").header("Authorization", superAdmin())
                        .param("kind", "payouts"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_EXPORT_KIND"));
    }

    // ------------------------------------------------------------ helpers

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder export(String authorization) {
        return get("/loyalty/reports/transactions/export").headers(headers(authorization))
                .param("from", today().toString()).param("to", today().toString());
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }

    private List<Map<String, Object>> rowsForTenant() {
        return jdbc.queryForList("SELECT * FROM export_audit WHERE tenant_id = ? ORDER BY id DESC", tenantId);
    }

    private void earn(int n) {
        asPlatform();
        for (int i = 0; i < n; i++) {
            String phone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime() + i, 10_000_000L));
            transactionService.post(tenantId, merchantId,
                    new Dtos.TransactionRequest(merchantId, null, phone, TransactionType.PURCHASE,
                            new BigDecimal("10"), "USD", "SEED-" + UUID.randomUUID()),
                    EarnChannel.CHECKOUT_S2S);
        }
        SecurityContextHolder.clearContext();
    }

    private static void asPlatform() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "it-fixture", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
    }

    private String superAdmin() {
        return bearer(TestJwtFactory.superAdmin(jwtSecret));
    }

    private HttpHeaders headers(String authorization) {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", authorization);
        h.set("X-Tenant-Id", tenantId.toString());
        return h;
    }
}

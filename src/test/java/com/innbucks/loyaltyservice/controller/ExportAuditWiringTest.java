package com.innbucks.loyaltyservice.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.loyaltyservice.entity.ExportAuditRecord;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.repository.ExportAuditRepository;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.security.VoucherCodeVisibility;
import com.innbucks.loyaltyservice.service.ExportAuditService;
import com.innbucks.loyaltyservice.service.ExportGate;
import com.innbucks.loyaltyservice.service.KillSwitches;
import com.innbucks.loyaltyservice.service.ReportingService;
import com.innbucks.loyaltyservice.service.SuperAppService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.Writer;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The export audit (V87) wired into the three CSV exports, through MVC and the
 * real exception handler: exactly one row per attempt with the outcome and the
 * rows the client got, refusals recorded, and a failed audit write leaving the
 * CSV byte for byte what it would have been.
 */
class ExportAuditWiringTest {

    private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final String HEADER = "id,createdAt,type,amount,pointsDelta,merchantId,shopId,userId,reference,invoiceNumber\n";
    private static final String ROW_A = "a,2026-12-01T08:00:00Z,PURCHASE,1.00,1.0000,,,u,R1,\n";
    private static final String ROW_B = "b,2026-12-01T08:00:01Z,PURCHASE,1.00,1.0000,,,u,R2,\n";

    private final ReportingService reporting = mock(ReportingService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final ExportAuditRepository repo = mock(ExportAuditRepository.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private ReportingController reports;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        TenantContext tenants = mock(TenantContext.class);
        when(tenants.requireTenantId()).thenReturn(TENANT);
        reports = new ReportingController(reporting, mock(SuperAppService.class), tenants,
                merchantAuthz, new VoucherCodeVisibility(merchantAuthz));
        reports.setExportAudit(new ExportAuditService(repo, new ObjectMapper(), null, meters));
        mvc = MockMvcBuilders.standaloneSetup(reports)
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    /** The service writes the header and two rows, telling the writer after each page. */
    private void twoRows(boolean truncated) {
        doAnswer(inv -> {
            Writer out = inv.getArgument(0);
            if (truncated && out instanceof ReportingService.TruncationAware t) {
                t.truncatedAt(2);
            }
            out.write(HEADER);
            out.write(ROW_A);
            out.write(ROW_B);
            out.flush();
            ((ReportingService.RowsWrittenAware) out).rowsWritten(2);
            return new ReportingService.ExportResult(2, truncated);
        }).when(reporting).writeCsv(any(), eq(TENANT), any(), any(), any());
    }

    private MvcResult transactionsExport() throws Exception {
        return mvc.perform(get("/loyalty/reports/transactions/export")
                        .param("from", "2026-12-01").param("to", "2026-12-01")
                        .header("X-Real-IP", "196.27.110.14"))
                .andReturn();
    }

    private ExportAuditRecord theOneRow() {
        ArgumentCaptor<ExportAuditRecord> c = ArgumentCaptor.forClass(ExportAuditRecord.class);
        verify(repo, times(1)).save(c.capture());
        return c.getValue();
    }

    @Test
    void aCompletedExport_writesExactlyOneRow_withTheRowsTheClientGot() throws Exception {
        twoRows(false);
        MvcResult r = transactionsExport();

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getContentAsString()).isEqualTo(HEADER + ROW_A + ROW_B);
        ExportAuditRecord row = theOneRow();
        assertThat(row.getExportKind()).isEqualTo("transactions");
        assertThat(row.getOutcome()).isEqualTo("completed");
        assertThat(row.getRowsWritten()).isEqualTo(2L);
        assertThat(row.getScopeLevel()).isEqualTo("TENANT");
        assertThat(row.getTenantId()).isEqualTo(TENANT);
        assertThat(row.getClientIp()).isEqualTo("196.27.110.14");
        assertThat(row.getFilters()).isEqualTo("{\"from\":\"2026-12-01\",\"to\":\"2026-12-01\"}");
    }

    @Test
    void aTruncatedExport_isRecordedTruncated_andStillCarriesItsHeaders() throws Exception {
        twoRows(true);
        MvcResult r = transactionsExport();

        assertThat(r.getResponse().getHeader("X-Export-Truncated")).isEqualTo("true");
        assertThat(r.getResponse().getContentAsString()).isEqualTo(HEADER + ROW_A + ROW_B);
        ExportAuditRecord row = theOneRow();
        assertThat(row.getOutcome()).isEqualTo("truncated");
        assertThat(row.getRowsWritten()).isEqualTo(2L);
    }

    @Test
    void anAuditWriteThatFails_leavesTheCsvIntact() throws Exception {
        twoRows(false);
        MvcResult clean = transactionsExport();
        String expected = clean.getResponse().getContentAsString();

        when(repo.save(any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db gone"));
        MvcResult r = transactionsExport();

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getContentAsString()).isEqualTo(expected).isEqualTo(HEADER + ROW_A + ROW_B);
        assertThat(r.getResponse().getHeader("Content-Disposition")).contains("transactions.csv");
        assertThat(r.getResolvedException()).isNull();
        assertThat(meters.get(ExportAuditService.METRIC_WRITE_FAILED).counter().count()).isEqualTo(1.0);
    }

    @Test
    void aFailureMidStream_isRecordedFailed_withTheRowsAlreadySent() {
        doAnswer(inv -> {
            Writer out = inv.getArgument(0);
            out.write(HEADER);
            out.write(ROW_A);
            out.flush();
            ((ReportingService.RowsWrittenAware) out).rowsWritten(1);
            throw new java.io.UncheckedIOException("CSV export interrupted", new java.io.IOException("reset"));
        }).when(reporting).writeCsv(any(), eq(TENANT), any(), any(), any());

        assertThatThrownBy(this::transactionsExport).hasRootCauseInstanceOf(java.io.IOException.class);
        ExportAuditRecord row = theOneRow();
        assertThat(row.getOutcome()).isEqualTo("failed");
        assertThat(row.getRowsWritten()).isEqualTo(1L);
    }

    @Test
    void thePausedSwitch_isRecorded_beforeTheTenantIsRead() throws Exception {
        KillSwitches switches = mock(KillSwitches.class);
        doThrow(LoyaltyException.serviceUnavailable(KillSwitches.FEATURE_PAUSED, "Report exports are paused."))
                .when(switches).require(KillSwitches.Feature.EXPORTS);
        reports.setKillSwitches(switches);

        mvc.perform(get("/loyalty/reports/vouchers/export/operator"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("FEATURE_PAUSED"));
        ExportAuditRecord row = theOneRow();
        assertThat(row.getExportKind()).isEqualTo("vouchers_operator");
        assertThat(row.getOutcome()).isEqualTo("paused");
        assertThat(row.getScopeLevel()).isNull();
        assertThat(row.getRowsWritten()).isZero();
        verifyNoInteractions(reporting);
    }

    @Test
    void aBusyGate_isRecordedRefusedBusy_andTheClientStillGetsIts429() throws Exception {
        ExportGate gate = mock(ExportGate.class);
        when(gate.acquire(any())).thenThrow(
                new TooManyRequestsException(ExportGate.EXPORT_BUSY, ExportGate.EXPORT_BUSY_MESSAGE, 30));
        reports.setExportGate(gate);
        when(repo.save(any())).thenThrow(new IllegalStateException("audit down too"));

        mvc.perform(get("/loyalty/reports/transactions/export").param("from", "2026-12-01").param("to", "2026-12-01"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.code").value("EXPORT_BUSY"));
        ArgumentCaptor<ExportAuditRecord> c = ArgumentCaptor.forClass(ExportAuditRecord.class);
        verify(repo).save(c.capture());
        assertThat(c.getValue().getOutcome()).isEqualTo("refused_busy");
        assertThat(c.getValue().getScopeLevel()).isEqualTo("TENANT");
    }

    @Test
    void someoneElsesMerchant_isRecordedRefused_withTheScopeItAskedFor() throws Exception {
        UUID other = UUID.randomUUID();
        doThrow(LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "You don't administer this merchant"))
                .when(merchantAuthz).requireCallerMayReadMerchant(TENANT, other);

        mvc.perform(get("/loyalty/reports/vouchers/export").param("merchantId", other.toString())
                        .param("phone", "0777224008"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_MERCHANT_OWNER"));
        ExportAuditRecord row = theOneRow();
        assertThat(row.getExportKind()).isEqualTo("vouchers");
        assertThat(row.getOutcome()).isEqualTo("refused");
        assertThat(row.getScopeLevel()).isEqualTo("MERCHANT");
        assertThat(row.getMerchantId()).isEqualTo(other);
        assertThat(row.getFilters()).contains("\"phone\":\"****4008\"").doesNotContain("0777224008");
    }
}

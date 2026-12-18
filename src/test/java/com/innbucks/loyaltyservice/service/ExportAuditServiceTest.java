package com.innbucks.loyaltyservice.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.loyaltyservice.dto.VoucherReportFilters;
import com.innbucks.loyaltyservice.entity.ExportAuditRecord;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.repository.ExportAuditRepository;
import com.innbucks.loyaltyservice.repository.ExportAuditSearch;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The export record (V87): one row per attempt, written once at its end, what a
 * row holds and never holds, how a refusal is classified, the metric series at
 * 0, and that a failed write never throws.
 */
class ExportAuditServiceTest {

    private static final UUID USER = UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final ExportAuditRepository repo = mock(ExportAuditRepository.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ExportAuditService service = new ExportAuditService(repo, new ObjectMapper(), null, meters);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private static void as(String subject, UUID userId, String... authorities) {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(subject, null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(null, null, null, userId, null, false));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void fromAddress(String... realIp) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/loyalty/reports/vouchers/export");
        for (String ip : realIp) {
            req.addHeader("X-Real-IP", ip);
        }
        req.addHeader("X-Forwarded-For", "6.6.6.6");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    private ExportAuditRecord saved() {
        ArgumentCaptor<ExportAuditRecord> c = ArgumentCaptor.forClass(ExportAuditRecord.class);
        verify(repo).save(c.capture());
        return c.getValue();
    }

    private double audited(String kind, String outcome) {
        return meters.get(ExportAuditService.METRIC_AUDITED).tag("kind", kind).tag("outcome", outcome).counter().count();
    }

    // ---------------------------------------------------------------- one row per attempt

    @Test
    void aCompletedExport_isOneRow_withTheCallerScopeFiltersAddressAndRows() {
        as("admin@westgate.co.zw", USER, "ROLE_MERCHANT_ADMIN");
        fromAddress("196.27.110.14");
        UUID merchant = UUID.randomUUID();
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_TRANSACTIONS,
                ExportAuditService.transactionFilters(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 17), merchant));
        a.scope("MERCHANT", TENANT, merchant, null);
        a.completed(1834, false);
        a.close();
        a.close();

        ExportAuditRecord r = saved();
        assertThat(r.getExportKind()).isEqualTo("transactions");
        assertThat(r.getOutcome()).isEqualTo("completed");
        assertThat(r.getRowsWritten()).isEqualTo(1834L);
        assertThat(r.getCallerKind()).isEqualTo("MERCHANT_ADMIN");
        assertThat(r.getCallerUserId()).isEqualTo(USER);
        assertThat(r.getCallerSubject()).isEqualTo("admin@westgate.co.zw");
        assertThat(r.getScopeLevel()).isEqualTo("MERCHANT");
        assertThat(r.getTenantId()).isEqualTo(TENANT);
        assertThat(r.getMerchantId()).isEqualTo(merchant);
        assertThat(r.getClientIp()).as("X-Real-IP, never X-Forwarded-For").isEqualTo("196.27.110.14");
        assertThat(r.getFilters()).isEqualTo(
                "{\"from\":\"2026-12-01\",\"to\":\"2026-12-17\",\"merchantId\":\"" + merchant + "\"}");
        assertThat(r.getStartedAt()).isNotNull();
        assertThat(r.getFinishedAt()).isAfterOrEqualTo(r.getStartedAt());
        assertThat(audited("transactions", "completed")).isEqualTo(1.0);
    }

    @Test
    void aTruncatedExport_recordsTheRowsItWrote() {
        as("ops@innbucks.co.zw", USER, "ROLE_SUPER_ADMIN", "loyalty-reports:read");
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_VOUCHERS_OPERATOR, Map.of());
        a.scope("OPERATOR", null, null, null);
        a.completed(100_000, true);
        a.close();

        ExportAuditRecord r = saved();
        assertThat(r.getOutcome()).isEqualTo("truncated");
        assertThat(r.getRowsWritten()).isEqualTo(100_000L);
        assertThat(r.getCallerKind()).as("SUPER_ADMIN's wildcard also holds the read permission")
                .isEqualTo("SUPER_ADMIN");
        assertThat(r.getFilters()).isNull();
        assertThat(r.getClientIp()).as("outside a request").isNull();
    }

    @Test
    void aFailureAfterTheFirstByte_keepsItsOutcomeAndRows_whateverIsThrown() {
        as("reader@innbucks.co.zw", USER, "loyalty-reports:read");
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_VOUCHERS, Map.of());
        a.failed(500);
        a.thrown(new java.io.UncheckedIOException("client went away", new java.io.IOException()));
        a.close();

        ExportAuditRecord r = saved();
        assertThat(r.getOutcome()).isEqualTo("failed");
        assertThat(r.getRowsWritten()).isEqualTo(500L);
        assertThat(r.getCallerKind()).isEqualTo("REPORTS_READER");
    }

    @Test
    void refusals_areClassifiedFromTheExceptionThatCarriedThem() {
        assertThat(ExportAuditService.classify(LoyaltyException.serviceUnavailable(KillSwitches.FEATURE_PAUSED,
                "Report exports are paused"))).isEqualTo("paused");
        assertThat(ExportAuditService.classify(new TooManyRequestsException(ExportGate.EXPORT_BUSY,
                ExportGate.EXPORT_BUSY_MESSAGE, 30))).isEqualTo("refused_busy");
        assertThat(ExportAuditService.classify(LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "not yours")))
                .isEqualTo("refused");
        assertThat(ExportAuditService.classify(LoyaltyException.badRequest("RANGE_INVERTED", "x")))
                .isEqualTo("refused");
        assertThat(ExportAuditService.classify(new AccessDeniedException("no"))).isEqualTo("refused");
        assertThat(ExportAuditService.classify(new LoyaltyException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN", "x")))
                .as("a server-side 5xx before the first byte").isEqualTo("failed");
        assertThat(ExportAuditService.classify(new IllegalStateException("boom"))).isEqualTo("failed");
    }

    @Test
    void aRefusedAttempt_isARowWithZeroRows() {
        as("admin@westgate.co.zw", USER, "ROLE_MERCHANT_ADMIN");
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_VOUCHERS, Map.of());
        a.thrown(new TooManyRequestsException(ExportGate.EXPORT_BUSY, ExportGate.EXPORT_BUSY_MESSAGE, 30));
        a.close();
        ExportAuditRecord r = saved();
        assertThat(r.getOutcome()).isEqualTo("refused_busy");
        assertThat(r.getRowsWritten()).isZero();
        assertThat(r.getScopeLevel()).isNull();
    }

    // ---------------------------------------------------------------- what a row never holds

    @Test
    void aCustomerPhone_isNeverStoredWhole_inTheFiltersOrTheSubject() {
        as("+263771234567", USER, "ROLE_SHOP_ADMIN");
        VoucherReportFilters f = new VoucherReportFilters.Builder()
                .phone("0777224008").q("7183502649174053").issuedBy("0772 000 111").campaign("spring-2026")
                .currency("USD").build();
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_VOUCHERS,
                ExportAuditService.voucherFilters(Voucher.Status.ISSUED, null, null, f));
        a.completed(3, false);
        a.close();

        ExportAuditRecord r = saved();
        assertThat(r.getFilters())
                .contains("\"status\":\"ISSUED\"", "\"phone\":\"****4008\"", "\"q\":\"****4053\"",
                        "\"issuedBy\":\"****0111\"", "\"campaign\":\"spring-2026\"", "\"currency\":\"USD\"")
                .doesNotContain("0777224008", "7183502649174053", "772000111");
        assertThat(r.getCallerSubject()).isEqualTo("****4567");
        assertThat(r.getCallerKind()).isEqualTo("SHOP_ADMIN");
    }

    @Test
    void anIssuedByThatIsAnEmail_isKept_andLongTextIsCapped() {
        VoucherReportFilters f = new VoucherReportFilters.Builder()
                .issuedBy("nyanyiwast").campaign("x".repeat(500)).build();
        Map<String, Object> m = ExportAuditService.voucherFilters(null, null, null, f);
        assertThat(m.get("issuedBy")).isEqualTo("nyanyiwast");
        assertThat((String) m.get("campaign")).hasSize(ExportAuditService.MAX_FILTER_TEXT);
        assertThat(m).doesNotContainKeys("status", "phone", "q", "from");
    }

    @Test
    void conflictingRealIpHeaders_recordNoAddress() {
        as("admin@westgate.co.zw", USER, "ROLE_MERCHANT_ADMIN");
        fromAddress("196.27.110.14", "41.190.32.7");
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_TRANSACTIONS, Map.of());
        a.completed(0, false);
        a.close();
        assertThat(saved().getClientIp()).isNull();
    }

    // ---------------------------------------------------------------- never breaks the export

    @Test
    void aFailedWrite_neverThrows_andIsCounted() {
        when(repo.save(any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_TRANSACTIONS, Map.of());
        a.completed(12, false);
        assertThatCode(a::close).doesNotThrowAnyException();
        assertThat(meters.get(ExportAuditService.METRIC_WRITE_FAILED).counter().count()).isEqualTo(1.0);
        assertThat(audited("transactions", "completed")).isZero();
    }

    @Test
    void aServiceBuiltByHand_recordsNothing() {
        ExportAuditService off = ExportAuditService.off();
        ExportAuditService.Attempt a = off.begin(ExportAuditService.KIND_TRANSACTIONS, Map.of());
        a.completed(1, false);
        assertThatCode(a::close).doesNotThrowAnyException();
        verifyNoInteractions(repo);
    }

    @Test
    void everySeries_isRegisteredAtZero() {
        for (String kind : ExportAuditService.KINDS) {
            for (String outcome : ExportAuditService.OUTCOMES) {
                assertThat(audited(kind, outcome)).as(kind + "/" + outcome).isZero();
            }
        }
        assertThat(meters.get(ExportAuditService.METRIC_WRITE_FAILED).counter().count()).isZero();
        assertThat(meters.get(ExportAuditService.METRIC_AUDITED).counters()).hasSize(18);
    }

    // ---------------------------------------------------------------- the refusal budget

    private static FixedWindowCounter counterAt(long count) {
        FixedWindowCounter c = mock(FixedWindowCounter.class);
        when(c.count(any(), any())).thenReturn(List.of(new FixedWindowCounter.Window(count, 3_600_000L)));
        return c;
    }

    @Test
    void refusalsPastTheCallersHourlyBudget_areCountedNotWritten_butExportsAlwaysAre() {
        as("admin@westgate.co.zw", USER, "ROLE_MERCHANT_ADMIN");
        service.setRefusalBudget(counterAt(61), 60);

        ExportAuditService.Attempt busy = service.begin(ExportAuditService.KIND_VOUCHERS, Map.of());
        busy.thrown(new TooManyRequestsException(ExportGate.EXPORT_BUSY, ExportGate.EXPORT_BUSY_MESSAGE, 30));
        busy.close();
        verify(repo, times(0)).save(any());
        assertThat(meters.get(ExportAuditService.METRIC_REFUSAL_SKIPPED).tag("outcome", "refused_busy")
                .counter().count()).isEqualTo(1.0);

        ExportAuditService.Attempt done = service.begin(ExportAuditService.KIND_VOUCHERS, Map.of());
        done.completed(4, false);
        done.close();
        assertThat(saved().getOutcome()).as("a file someone took is never skipped").isEqualTo("completed");
    }

    @Test
    void refusalsWithinTheBudget_orWithRedisDown_areWritten() {
        as("admin@westgate.co.zw", USER, "ROLE_MERCHANT_ADMIN");
        service.setRefusalBudget(counterAt(60), 60);
        ExportAuditService.Attempt a = service.begin(ExportAuditService.KIND_VOUCHERS, Map.of());
        a.thrown(LoyaltyException.serviceUnavailable(KillSwitches.FEATURE_PAUSED, "paused"));
        a.close();

        FixedWindowCounter down = mock(FixedWindowCounter.class);
        when(down.count(any(), any())).thenReturn(null);
        service.setRefusalBudget(down, 60);
        ExportAuditService.Attempt b = service.begin(ExportAuditService.KIND_VOUCHERS, Map.of());
        b.thrown(LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "x"));
        b.close();

        verify(repo, times(2)).save(any());
        for (String outcome : ExportAuditService.REFUSALS) {
            assertThat(meters.get(ExportAuditService.METRIC_REFUSAL_SKIPPED).tag("outcome", outcome)
                    .counter().count()).isZero();
        }
    }

    // ---------------------------------------------------------------- the read

    @Test
    void theRead_isNewestFirst_cappedAt100_andTheDaysAreWhole() {
        Page<ExportAuditRecord> empty = new PageImpl<>(List.of());
        ArgumentCaptor<ExportAuditSearch.Filter> f = ArgumentCaptor.forClass(ExportAuditSearch.Filter.class);
        when(repo.search(f.capture(), anyInt(), anyInt())).thenReturn(empty);

        service.search(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 18), USER, "Vouchers", TENANT,
                "REFUSED_BUSY", -3, 5000);

        verify(repo).search(any(), org.mockito.ArgumentMatchers.eq(0), org.mockito.ArgumentMatchers.eq(100));
        ExportAuditSearch.Filter got = f.getValue();
        assertThat(got.from()).hasToString("2026-12-01T00:00:00Z");
        assertThat(got.to()).as("to is the whole day").hasToString("2026-12-19T00:00:00Z");
        assertThat(got.exportKind()).isEqualTo("vouchers");
        assertThat(got.outcome()).isEqualTo("refused_busy");
        assertThat(got.callerUserId()).isEqualTo(USER);
        assertThat(got.tenantId()).isEqualTo(TENANT);

        service.search(null, null, null, null, null, null, 0, 0);
        verify(repo).search(any(), org.mockito.ArgumentMatchers.eq(0), org.mockito.ArgumentMatchers.eq(20));
    }

    @Test
    void theRead_refusesAnInvertedRange_andUnknownNames() {
        assertThatThrownBy(() -> service.search(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 1),
                null, null, null, null, 0, 20)).hasFieldOrPropertyWithValue("code", "RANGE_INVERTED");
        assertThatThrownBy(() -> service.search(null, null, null, "payouts", null, null, 0, 20))
                .hasFieldOrPropertyWithValue("code", "UNKNOWN_EXPORT_KIND");
        assertThatThrownBy(() -> service.search(null, null, null, null, null, "maybe", 0, 20))
                .hasFieldOrPropertyWithValue("code", "UNKNOWN_EXPORT_OUTCOME");
        verify(repo, times(0)).search(any(), anyInt(), anyInt());
    }
}

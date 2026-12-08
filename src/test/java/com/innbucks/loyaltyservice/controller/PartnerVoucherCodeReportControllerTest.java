package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.dto.VoucherReportDtos.VoucherDetail;
import com.innbucks.loyaltyservice.dto.VoucherReportDtos.VoucherReport;
import com.innbucks.loyaltyservice.dto.VoucherReportDtos.VoucherSummary;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.security.VoucherCodeVisibility;
import com.innbucks.loyaltyservice.service.ReportingService;
import com.innbucks.loyaltyservice.service.SuperAppService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The voucher reports and the single-voucher detail give a PARTNER voucher's
 * last 4 only to that merchant's own staff (FC-79 follow-up, owner decision
 * 2026-12-08). The report service sets {@code codeLast4} wherever it withholds
 * a partner code; the controller keeps it only where the caller's readable
 * merchants hold the voucher's merchant. Another merchant's admin, a
 * whole-tenant admin and read-only access get neither the code nor the last 4.
 */
class PartnerVoucherCodeReportControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID ESCROW = UUID.randomUUID();
    private static final UUID ORDINARY = UUID.randomUUID();
    private static final String ORDINARY_CODE = "5630219487361501";

    private final ReportingService reporting = mock(ReportingService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        TenantContext tenants = mock(TenantContext.class);
        when(tenants.requireTenantId()).thenReturn(TENANT);
        ReportingController reports = new ReportingController(reporting, mock(SuperAppService.class), tenants,
                merchantAuthz, new VoucherCodeVisibility(merchantAuthz));
        mvc = MockMvcBuilders.standaloneSetup(reports)
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        // What the service returns to a caller from whom the partner code is withheld.
        VoucherReport report = report(partnerRow(), ordinaryRow());
        when(reporting.vouchersForTenant(eq(TENANT), any(), any(), any(), any(), any(), any())).thenReturn(report);
        when(reporting.vouchersForMerchant(eq(TENANT), eq(ESCROW), any(), any(), any(), any(), any()))
                .thenReturn(report);
        when(reporting.vouchersForOperator(any(), any(), any(), any(), any())).thenReturn(report);
        when(reporting.voucherDetail(eq(TENANT), anyString(), any())).thenReturn(partnerRow());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theEscrowMerchantsOwnAdmin_keepsTheLast4_onTheReportsAndTheDetail() throws Exception {
        as("ROLE_MERCHANT_ADMIN");
        readable(ESCROW);

        for (String path : List.of("/loyalty/reports/vouchers/tenant", "/loyalty/reports/vouchers/merchant/" + ESCROW)) {
            rows(path)
                    .andExpect(jsonPath("$.data.vouchers.content[0].code").value(nullValue()))
                    .andExpect(jsonPath("$.data.vouchers.content[0].codeLast4").value("8368"))
                    .andExpect(jsonPath("$.data.vouchers.content[1].code").value(ORDINARY_CODE))
                    .andExpect(jsonPath("$.data.vouchers.content[1].codeLast4").doesNotExist());
        }
        detail()
                .andExpect(jsonPath("$.data.code").value(nullValue()))
                .andExpect(jsonPath("$.data.codeLast4").value("8368"));
    }

    @Test
    void anotherMerchantsAdmin_getsNeither() throws Exception {
        as("ROLE_SHOP_ADMIN");
        readable(ORDINARY);

        rows("/loyalty/reports/vouchers/tenant")
                .andExpect(jsonPath("$.data.vouchers.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.vouchers.content[0].codeLast4").doesNotExist());
        detail()
                .andExpect(jsonPath("$.data.code").value(nullValue()))
                .andExpect(jsonPath("$.data.codeLast4").doesNotExist());
    }

    @Test
    void aWholeTenantAdmin_getsNeither() throws Exception {
        as("ROLE_TENANT_ADMIN");
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        rows("/loyalty/reports/vouchers/merchant/" + ESCROW)
                .andExpect(jsonPath("$.data.vouchers.content[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.vouchers.content[1].code").value(ORDINARY_CODE));
        detail().andExpect(jsonPath("$.data.codeLast4").doesNotExist());
    }

    @Test
    void readOnlyAccess_getsNoCodeAndNoLast4_onEveryReport() throws Exception {
        as("ROLE_PRODUCT_OFFICER", ReportsPermissions.READ);
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        for (String path : List.of("/loyalty/reports/vouchers/tenant", "/loyalty/reports/vouchers/operator")) {
            rows(path)
                    .andExpect(jsonPath("$.data.vouchers.content[0].code").value(nullValue()))
                    .andExpect(jsonPath("$.data.vouchers.content[0].codeLast4").doesNotExist())
                    .andExpect(jsonPath("$.data.vouchers.content[1].code").value(nullValue()))
                    .andExpect(jsonPath("$.data.vouchers.content[1].codeLast4").doesNotExist());
        }
        detail()
                .andExpect(jsonPath("$.data.code").value(nullValue()))
                .andExpect(jsonPath("$.data.codeLast4").doesNotExist());
    }

    // ------------------------------------------------------------ helpers

    private ResultActions rows(String path) throws Exception {
        return mvc.perform(get(path)).andExpect(status().isOk());
    }

    private ResultActions detail() throws Exception {
        return mvc.perform(get("/loyalty/reports/vouchers/detail/{id}", UUID.randomUUID())).andExpect(status().isOk());
    }

    private void readable(UUID... merchants) {
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(Set.copyOf(Arrays.asList(merchants)));
    }

    private static VoucherReport report(VoucherDetail... rows) {
        PageResponse<VoucherDetail> page = PageResponse.<VoucherDetail>builder()
                .content(List.of(rows)).page(0).size(20).totalElements(rows.length).totalPages(1)
                .first(true).last(true).build();
        VoucherSummary summary = new VoucherSummary(rows.length, Map.of(), Map.of(), BigDecimal.ZERO,
                0, BigDecimal.ZERO, rows.length, 0, 0, 0.0);
        return new VoucherReport("TENANT", TENANT, "MWOS", Instant.EPOCH, Instant.now(), summary, page);
    }

    private static VoucherDetail partnerRow() {
        return detail(ESCROW, null, "8368");
    }

    private static VoucherDetail ordinaryRow() {
        return detail(ORDINARY, ORDINARY_CODE, null);
    }

    private static VoucherDetail detail(UUID merchant, String code, String last4) {
        return new VoucherDetail(UUID.randomUUID(), code, "ISSUED",
                TENANT, merchant, "Merchant", null, null, null, null, null,
                null, null, null,
                UUID.randomUUID(), "+263771234567", "Tawanda Mpofu",
                "SINGLE_USE", new BigDecimal("20.00"), "USD", 1, "WHATSAPP", null,
                Instant.parse("2026-12-01T08:00:00Z"), null, null, null, null, false,
                null, null,
                null, null, null,
                0, null,
                "CASH", "VCH-4F9A1C22B7D3", new BigDecimal("20.00"), "MERCHANT", last4);
    }

    private static void as(String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(null, null, null, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

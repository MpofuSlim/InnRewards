package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.security.VoucherCodeVisibility;
import com.innbucks.loyaltyservice.service.EligibilityDeferral;
import com.innbucks.loyaltyservice.service.VoucherGuessGuard;
import com.innbucks.loyaltyservice.service.VoucherService;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A caller whose voucher codes are withheld ({@code loyalty-reports:read}) may
 * not order a voucher list by the hidden code (FC-79): together with a search,
 * the order rebuilds the code. {@code GET /loyalty/vouchers?status=} answers it
 * with the bean-validation 400; the reports do the same in the service
 * ({@code VoucherCodeReportExposureTest}). The Swagger examples quote the real
 * message.
 */
class VoucherCodeSortRefusalTest {

    private static final UUID TENANT = UUID.randomUUID();

    private final VoucherService voucherService = mock(VoucherService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        TenantContext tenants = mock(TenantContext.class);
        when(tenants.requireTenantId()).thenReturn(TENANT);
        MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
        when(voucherService.findByStatus(any(), any(), any(), any(Pageable.class))).thenReturn(Page.empty());
        mvc = MockMvcBuilders.standaloneSetup(new VoucherController(voucherService, tenants,
                        mock(VoucherGuessGuard.class), merchantAuthz, mock(EligibilityDeferral.class),
                        new VoucherCodeVisibility(merchantAuthz)))
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aReader_cannotSortTheVoucherListByCode() throws Exception {
        as("ROLE_PRODUCT_OFFICER", ReportsPermissions.READ);

        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED").param("sort", "code,asc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.sort").value(ReportsPermissions.CODE_SORT_REFUSED));
        verify(voucherService, never()).findByStatus(any(), any(), any(), any(Pageable.class));
    }

    @Test
    void aReader_maySortByAnythingElse_andAnAdminMaySortByCode() throws Exception {
        as("ROLE_PRODUCT_OFFICER", ReportsPermissions.READ);
        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED").param("sort", "issuedAt,desc"))
                .andExpect(status().isOk());

        as("ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED").param("sort", "code"))
                .andExpect(status().isOk());

        as("ROLE_MERCHANT_ADMIN");
        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED").param("sort", "code"))
                .andExpect(status().isOk());
    }

    @Test
    void theSwaggerExamples_quoteTheRealRefusal() throws Exception {
        List<Method> handlers = List.of(
                VoucherController.class.getMethod("findByStatus", com.innbucks.loyaltyservice.entity.Voucher.Status.class,
                        Pageable.class),
                handler(ReportingController.class, "vouchersOperator"),
                handler(ReportingController.class, "vouchersTenant"),
                handler(ReportingController.class, "vouchersMerchant"),
                handler(ReportingController.class, "vouchersShop"));
        for (Method handler : handlers) {
            List<String> badRequestExamples = Arrays.stream(handler.getAnnotation(ApiResponses.class).value())
                    .filter(r -> r.responseCode().equals("400"))
                    .map(ApiResponse::content)
                    .flatMap(Arrays::stream)
                    .flatMap(c -> Arrays.stream(c.examples()))
                    .map(ExampleObject::value)
                    .toList();
            assertThat(badRequestExamples).as(handler.getName())
                    .anySatisfy(v -> assertThat(v).contains(ReportsPermissions.CODE_SORT_REFUSED)
                            .contains("\"Validation failed\"").contains("\"sort\""));
        }
    }

    private static Method handler(Class<?> type, String name) {
        return Arrays.stream(type.getMethods()).filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
    }

    private static void as(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "caller@test.local", null, Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.security.VoucherCodeVisibility;
import com.innbucks.loyaltyservice.service.EligibilityDeferral;
import com.innbucks.loyaltyservice.service.ReportingService;
import com.innbucks.loyaltyservice.service.SuperAppService;
import com.innbucks.loyaltyservice.service.VoucherGuessGuard;
import com.innbucks.loyaltyservice.service.VoucherService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A merchant or shop admin never sees ANOTHER merchant's voucher code (FC-79).
 *
 * <p>A tenant is a brand that can hold merchants of several businesses, and the
 * customer reads list every voucher a customer holds in the tenant: the
 * by-phone active list and both customer dashboards. They handed a merchant or
 * shop admin of one merchant the spendable codes of every sibling merchant's
 * vouchers. Now another merchant's voucher keeps everything but its code.
 * Driven through the real handlers and the real {@link VoucherCodeVisibility};
 * only the merchant scope ({@link MerchantAuthz#readableMerchants}) is a stub.
 */
class VoucherCodeOtherMerchantTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MINE = UUID.randomUUID();
    private static final UUID SIBLING = UUID.randomUUID();
    private static final String CUSTOMER = "+263771234567";
    private static final String STAFF = "+263772000111";
    private static final String MY_CODE = "4829137605128368";
    private static final String SIBLING_CODE = "5630219487361501";

    private final VoucherService voucherService = mock(VoucherService.class);
    private final SuperAppService superApp = mock(SuperAppService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        TenantContext tenants = mock(TenantContext.class);
        when(tenants.requireTenantId()).thenReturn(TENANT);
        VoucherCodeVisibility visibility = new VoucherCodeVisibility(merchantAuthz);
        VoucherController vouchers = new VoucherController(voucherService, tenants,
                mock(VoucherGuessGuard.class), merchantAuthz, mock(EligibilityDeferral.class), visibility);
        ReportingController reports = new ReportingController(mock(ReportingService.class), superApp,
                tenants, merchantAuthz, visibility);
        mvc = MockMvcBuilders.standaloneSetup(vouchers, reports)
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        List<Dtos.VoucherResponse> held = List.of(voucher(MY_CODE, MINE), voucher(SIBLING_CODE, SIBLING));
        when(voucherService.activeForPhone(eq(TENANT), anyString(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(held, Pageable.unpaged(), held.size()));
        Dtos.UserDashboard dashboard = new Dtos.UserDashboard(UUID.randomUUID(), new BigDecimal("120"),
                List.of(), held, List.of());
        when(superApp.dashboard(eq(TENANT), any(UUID.class))).thenReturn(dashboard);
        when(superApp.dashboardByPhone(eq(TENANT), anyString())).thenReturn(dashboard);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------ by-phone active list

    @Test
    void aShopAdmin_seesOnlyItsOwnMerchantsCode_onTheByPhoneList() throws Exception {
        as(STAFF, MINE, "ROLE_SHOP_ADMIN");
        readable(MINE);

        byPhone(CUSTOMER)
                .andExpect(jsonPath("$.data.content[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()))
                // Everything else about the sibling's voucher is still shown.
                .andExpect(jsonPath("$.data.content[1].merchantId").value(SIBLING.toString()))
                .andExpect(jsonPath("$.data.content[1].value").value(25.0))
                .andExpect(jsonPath("$.data.content[1].status").value("ISSUED"));
    }

    @Test
    void aMerchantAdmin_seesOnlyItsOrganizationsCodes_onTheByPhoneList() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(MINE);

        byPhone(CUSTOMER)
                .andExpect(jsonPath("$.data.content[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()));
    }

    @Test
    void aStaffMemberWhoseMerchantsAreUnknown_seesNoCode() throws Exception {
        as(STAFF, MINE, "ROLE_SHOP_ADMIN");
        readable();

        byPhone(CUSTOMER)
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()));
    }

    @Test
    void superAdmin_keepsEveryCode() throws Exception {
        as(STAFF, null, "ROLE_SUPER_ADMIN");
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        byPhone(CUSTOMER)
                .andExpect(jsonPath("$.data.content[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.content[1].code").value(SIBLING_CODE));
    }

    @Test
    void aStaffTokensPhoneClaim_unlocksNoOtherMerchantsCode() throws Exception {
        // A staff token's phone claim is not a proof the caller holds that
        // phone (FC-77), so naming "my own" number is no way to another
        // merchant's codes.
        as(CUSTOMER, MINE, "ROLE_SHOP_ADMIN");
        readable(MINE);

        byPhone(CUSTOMER)
                .andExpect(jsonPath("$.data.content[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()));
    }

    @Test
    void theCustomer_keepsEveryCodeOfTheirOwn() throws Exception {
        as(CUSTOMER, null, "ROLE_CUSTOMER");

        byPhone(CUSTOMER)
                .andExpect(jsonPath("$.data.content[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.content[1].code").value(SIBLING_CODE));
        verify(merchantAuthz, never()).readableMerchants(any());
    }

    @Test
    void aCashier_stillSeesNoCode_andCostsTheTillNoMerchantLookup() throws Exception {
        as(STAFF, MINE, "ROLE_SHOP_USER");

        byPhone(CUSTOMER)
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()));
        verify(merchantAuthz, never()).readableMerchants(any());
    }

    // ------------------------------------------------------------ customer dashboards

    @Test
    void aShopAdmin_seesOnlyItsOwnMerchantsCode_onTheDashboardById() throws Exception {
        as(STAFF, MINE, "ROLE_SHOP_ADMIN");
        readable(MINE);

        mvc.perform(get("/loyalty/reports/user/{id}", UUID.randomUUID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalPoints").value(120))
                .andExpect(jsonPath("$.data.activeVouchers[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.activeVouchers[1].code").value(nullValue()))
                .andExpect(jsonPath("$.data.activeVouchers[1].value").value(25.0));
    }

    @Test
    void aMerchantAdmin_seesOnlyItsOwnMerchantsCode_onTheDashboardByPhone() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(MINE);

        mvc.perform(get("/loyalty/reports/user/phone/{phone}", CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeVouchers[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.activeVouchers[1].code").value(nullValue()));
    }

    @Test
    void superAdmin_keepsEveryCode_onTheDashboard() throws Exception {
        as(STAFF, null, "ROLE_SUPER_ADMIN");
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        mvc.perform(get("/loyalty/reports/user/phone/{phone}", CUSTOMER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeVouchers[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.activeVouchers[1].code").value(SIBLING_CODE));
    }

    @Test
    void aStaffTokensPhoneClaim_unlocksNoOtherMerchantsCode_onTheDashboard() throws Exception {
        as(CUSTOMER, MINE, "ROLE_SHOP_ADMIN");
        readable(MINE);

        mvc.perform(get("/loyalty/reports/user/{id}", UUID.randomUUID()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeVouchers[0].code").value(MY_CODE))
                .andExpect(jsonPath("$.data.activeVouchers[1].code").value(nullValue()));
    }

    // ------------------------------------------------------------ helpers

    private ResultActions byPhone(String phone) throws Exception {
        return mvc.perform(get("/loyalty/vouchers/users/by-phone/{phone}/active", phone))
                .andExpect(status().isOk());
    }

    private void readable(UUID... merchants) {
        Set<UUID> ids = new LinkedHashSet<>(Arrays.asList(merchants));
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(ids);
    }

    private static void as(String phone, UUID merchantClaim, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(merchantClaim, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static Dtos.VoucherResponse voucher(String code, UUID merchant) {
        return new Dtos.VoucherResponse(UUID.randomUUID(), code, "ISSUED", "SINGLE_USE",
                merchant, null, null, null,
                UUID.randomUUID(), CUSTOMER, "Sedrick Nyanyiwa",
                null, null,
                null, null, null,
                1, new BigDecimal("25.00"), "USD", new BigDecimal("25.00"),
                Instant.parse("2026-12-01T08:00:00Z"), null, null, null, null,
                Instant.parse("2027-12-01T08:00:00Z"),
                null, null, new BigDecimal("25.00"), TENANT, "MERCHANT");
    }
}

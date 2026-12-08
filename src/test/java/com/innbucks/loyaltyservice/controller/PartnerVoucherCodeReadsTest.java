package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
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
import java.util.List;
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
 * A PARTNER voucher's code on the staff and customer reads (FC-79, owner
 * decisions 2026-12-08: "hide them, show the last 4", then the last 4 for the
 * escrow merchant's own staff only).
 *
 * <p>The escrow merchant's own admins get {@code code: null} and
 * {@code codeLast4}; another merchant's admin, a staff token carrying the
 * holder's phone, TENANT_ADMIN and read-only access get neither; SUPER_ADMIN
 * and the holder on their own customer session get the code; an ordinary
 * voucher is unaffected and gains no key; and the till's view (SHOP_USER) is
 * byte-for-byte what it was. Driven through the real handlers, the real
 * {@link VoucherService#toResponse} mapper and the real
 * {@link VoucherCodeVisibility}; the repositories behind them are stubs.
 */
class PartnerVoucherCodeReadsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID ESCROW = UUID.randomUUID();
    private static final UUID ORDINARY = UUID.randomUUID();
    private static final UUID PARTNER = UUID.randomUUID();
    private static final String HOLDER = "+263771234567";
    private static final String STAFF = "+263772000111";
    private static final String PARTNER_CODE = "4829137605128368";
    private static final String ORDINARY_CODE = "5630219487361501";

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

        // Mapped per request, under the caller's own security context, exactly
        // as the real service maps its rows.
        when(voucherService.activeForPhone(eq(TENANT), anyString(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(held(), Pageable.unpaged(), 2));
        when(voucherService.findByStatus(eq(TENANT), any(), eq(Voucher.Status.ISSUED), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(held(), Pageable.unpaged(), 2));
        when(superApp.dashboard(eq(TENANT), any(UUID.class))).thenAnswer(inv -> dashboard());
        when(superApp.dashboardByPhone(eq(TENANT), anyString())).thenAnswer(inv -> dashboard());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------ by-phone active list

    @Test
    void theEscrowMerchantsOwnAdmin_getsTheLast4_notTheCode() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(ESCROW, ORDINARY);

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").value("8368"))
                .andExpect(jsonPath("$.data.content[0].value").value(20.0))
                // An ordinary voucher is unaffected, and gains no key.
                .andExpect(jsonPath("$.data.content[1].code").value(ORDINARY_CODE))
                .andExpect(jsonPath("$.data.content[1].codeLast4").doesNotExist());
    }

    @Test
    void aShopAdminOfTheEscrowMerchant_getsTheLast4_too() throws Exception {
        as(STAFF, ESCROW, "ROLE_SHOP_ADMIN");
        readable(ESCROW);

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").value("8368"))
                // The ordinary voucher is another merchant's: FC-79 withholds it, with no last 4.
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[1].codeLast4").doesNotExist());
    }

    @Test
    void superAdmin_getsThePartnerCode_andNoLast4Key() throws Exception {
        as(STAFF, null, "ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(PARTNER_CODE))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.content[1].code").value(ORDINARY_CODE));
    }

    @Test
    void theHolder_onTheirOwnCustomerSession_getsThePartnerCode() throws Exception {
        as(HOLDER, null, "ROLE_CUSTOMER");

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(PARTNER_CODE))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist());
    }

    @Test
    void theEscrowMerchantsStaff_carryingTheHoldersPhone_getTheLast4_notTheCode() throws Exception {
        as(HOLDER, ESCROW, "ROLE_SHOP_ADMIN");
        readable(ESCROW);

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").value("8368"));
    }

    // ------------------------------------------------------------ FC-79 follow-up: nobody else gets the last 4

    @Test
    void anotherMerchantsAdmin_getsNeitherTheCodeNorTheLast4() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(ORDINARY);

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.content[0].value").value(20.0))
                .andExpect(jsonPath("$.data.content[1].code").value(ORDINARY_CODE));
    }

    @Test
    void anotherMerchantsStaff_carryingTheHoldersPhone_getNeither() throws Exception {
        as(HOLDER, ORDINARY, "ROLE_SHOP_ADMIN");
        readable(ORDINARY);

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist());
    }

    @Test
    void aWholeTenantCaller_getsNeither_butKeepsEveryOrdinaryCode() throws Exception {
        // readable null = every merchant, so nobody's own staff. In production the
        // only such callers on these reads are SUPER_ADMIN (who gets the code) and
        // read-only access (no code at all); this pins the rule for any other.
        as(STAFF, null, "ROLE_TENANT_ADMIN");
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        mvc.perform(get("/loyalty/reports/user/phone/{phone}", HOLDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeVouchers[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.activeVouchers[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.activeVouchers[1].code").value(ORDINARY_CODE));
        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.content[1].code").value(ORDINARY_CODE));
    }

    @Test
    void anotherMerchantsAdmin_getsNeither_onTheDashboardOrTheListByStatus() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(ORDINARY);

        mvc.perform(get("/loyalty/reports/user/phone/{phone}", HOLDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeVouchers[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.activeVouchers[0].codeLast4").doesNotExist());
        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.content[1].code").value(ORDINARY_CODE));
    }

    @Test
    void theTillsView_isUnchanged_noCodeAndNoLast4() throws Exception {
        // A cashier and a POS key are SHOP_USER: POS guide v2.4's shape, exactly.
        as(STAFF, ESCROW, "ROLE_SHOP_USER");

        byPhone()
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[1].codeLast4").doesNotExist());
    }

    // ------------------------------------------------------------ dashboards

    @Test
    void theEscrowMerchantsAdmin_getsTheLast4_onBothDashboards() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(ESCROW, ORDINARY);

        for (String path : List.of("/loyalty/reports/user/" + UUID.randomUUID(),
                "/loyalty/reports/user/phone/" + HOLDER)) {
            mvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.activeVouchers[0].code").value(nullValue()))
                    .andExpect(jsonPath("$.data.activeVouchers[0].codeLast4").value("8368"))
                    .andExpect(jsonPath("$.data.activeVouchers[1].code").value(ORDINARY_CODE))
                    .andExpect(jsonPath("$.data.activeVouchers[1].codeLast4").doesNotExist());
        }
    }

    @Test
    void superAdmin_getsThePartnerCode_onTheDashboard() throws Exception {
        as(STAFF, null, "ROLE_SUPER_ADMIN");
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        mvc.perform(get("/loyalty/reports/user/phone/{phone}", HOLDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeVouchers[0].code").value(PARTNER_CODE))
                .andExpect(jsonPath("$.data.activeVouchers[0].codeLast4").doesNotExist());
    }

    // ------------------------------------------------------------ GET /vouchers?status=

    @Test
    void byStatus_theEscrowMerchantsAdmin_getsTheLast4() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(ESCROW, ORDINARY);

        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").value("8368"))
                .andExpect(jsonPath("$.data.content[1].code").value(ORDINARY_CODE));
    }

    @Test
    void byStatus_readOnlyAccess_seesNoCode_andNoLast4() throws Exception {
        as(null, null, "ROLE_PRODUCT_OFFICER", ReportsPermissions.READ);
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist())
                .andExpect(jsonPath("$.data.content[1].code").value(nullValue()))
                .andExpect(jsonPath("$.data.content[1].codeLast4").doesNotExist());
    }

    @Test
    void byStatus_superAdmin_getsEveryCode() throws Exception {
        as(null, null, "ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        mvc.perform(get("/loyalty/vouchers").param("status", "ISSUED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].code").value(PARTNER_CODE))
                .andExpect(jsonPath("$.data.content[0].codeLast4").doesNotExist());
    }

    // ------------------------------------------------------------ helpers

    private ResultActions byPhone() throws Exception {
        return mvc.perform(get("/loyalty/vouchers/users/by-phone/{phone}/active", HOLDER))
                .andExpect(status().isOk());
    }

    private void readable(UUID... merchants) {
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(Set.copyOf(Arrays.asList(merchants)));
    }

    private static List<Dtos.VoucherResponse> held() {
        return List.of(VoucherService.toResponse(voucher(PARTNER_CODE, ESCROW, PARTNER)),
                VoucherService.toResponse(voucher(ORDINARY_CODE, ORDINARY, null)));
    }

    private static Dtos.UserDashboard dashboard() {
        return new Dtos.UserDashboard(UUID.randomUUID(), new BigDecimal("120"), List.of(), held(), List.of());
    }

    private static Voucher voucher(String code, UUID merchant, UUID partner) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(merchant);
        v.setPartnerId(partner);
        v.setCode(code);
        v.setStatus(Voucher.Status.ISSUED);
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setAssigneePhone(HOLDER);
        v.setAssignedUserId(UUID.randomUUID());
        v.setValue(new BigDecimal("20.00"));
        v.setCurrency("USD");
        v.setRemainingBalance(new BigDecimal("20.00"));
        v.setUsesRemaining(1);
        v.setIssuedAt(Instant.parse("2026-12-01T08:00:00Z"));
        return v;
    }

    private static void as(String phone, UUID merchantClaim, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(merchantClaim, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Voucher;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 2026-12-14: the app could not tell a partner voucher from an ordinary one, so
 * it offered a redeem button that answered a counted 404. A partner voucher now
 * carries {@code redeemableIn: "PARTNER"} for exactly the callers who see its
 * whole code (its holder on their own customer session, and SUPER_ADMIN), and
 * for nobody else: a till's view, a merchant admin's and the escrow merchant's
 * own staff gain no key. An ordinary voucher never carries it.
 *
 * <p>Same rig as {@code PartnerVoucherCodeReadsTest}: the real handlers, the
 * real mapper and the real {@code VoucherCodeVisibility}, stubbed repositories.
 */
class PartnerVoucherRedeemableInTest {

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

    @Test
    void theHolder_onTheirOwnCustomerSession_isToldWhereThePartnerVoucherIsSpent() throws Exception {
        as(HOLDER, null, "ROLE_CUSTOMER");

        byPhone()
                .andExpect(jsonPath("$.data.content[0].redeemableIn").value("PARTNER"))
                // An ordinary voucher never carries the key.
                .andExpect(jsonPath("$.data.content[1].redeemableIn").doesNotExist());
    }

    @Test
    void superAdmin_seesTheMarker_too() throws Exception {
        as(STAFF, null, "ROLE_SUPER_ADMIN");
        when(merchantAuthz.readableMerchants(TENANT)).thenReturn(null);

        byPhone()
                .andExpect(jsonPath("$.data.content[0].redeemableIn").value("PARTNER"))
                .andExpect(jsonPath("$.data.content[1].redeemableIn").doesNotExist());
    }

    @Test
    void theTillsView_gainsNoKey() throws Exception {
        as(STAFF, ESCROW, "ROLE_SHOP_USER");

        byPhone()
                .andExpect(jsonPath("$.data.content[0].redeemableIn").doesNotExist())
                .andExpect(jsonPath("$.data.content[1].redeemableIn").doesNotExist());
    }

    @Test
    void aTillTokenCarryingTheHoldersPhone_gainsNoKey() throws Exception {
        as(HOLDER, ESCROW, "ROLE_SHOP_USER");

        byPhone()
                .andExpect(jsonPath("$.data.content[0].redeemableIn").doesNotExist());
    }

    @Test
    void theEscrowMerchantsOwnAdmin_andAnotherMerchantsAdmin_gainNoKey() throws Exception {
        as(STAFF, null, "ROLE_MERCHANT_ADMIN");
        readable(ESCROW, ORDINARY);
        byPhone().andExpect(jsonPath("$.data.content[0].redeemableIn").doesNotExist());

        readable(ORDINARY);
        byPhone().andExpect(jsonPath("$.data.content[0].redeemableIn").doesNotExist());
    }

    @Test
    void theMapper_setsItOnlyOnAPartnerVoucher_forWhoeverSeesItsCode() {
        as(HOLDER, null, "ROLE_CUSTOMER");
        org.assertj.core.api.Assertions.assertThat(
                VoucherService.toResponse(voucher(PARTNER_CODE, ESCROW, PARTNER)).redeemableIn())
                .isEqualTo(VoucherService.PARTNER_REDEEMABLE_IN);
        org.assertj.core.api.Assertions.assertThat(
                VoucherService.toResponse(voucher(ORDINARY_CODE, ORDINARY, null)).redeemableIn()).isNull();

        as(STAFF, null, "ROLE_CUSTOMER");
        org.assertj.core.api.Assertions.assertThat(
                VoucherService.toResponse(voucher(PARTNER_CODE, ESCROW, PARTNER)).redeemableIn())
                .as("another customer is not the holder").isNull();
    }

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

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.DataExposureMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.AccessPolicy;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A customer who names a voucher that exists but is not theirs gets exactly the
 * answer a voucher that does not exist gets (2026-12-17, bot-abuse batch 5):
 * before, a 403 {@code NOT_VOUCHER_OWNER} (or {@code CROSS_TENANT}, or a 409
 * for a partner voucher) next to a 404 told a customer which ids and codes
 * exist. Transfer and mark-viewed here; the redeem is in
 * {@code VoucherRedemptionGuardsTest}. Staff answers are unchanged
 * ({@code VoucherTransferStaffTest}, {@code VoucherViewedMarkTest}).
 */
class ForeignVoucherAnswersTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID OTHER_TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String HOLDER_PHONE = "+263771111111";
    private static final String RECIPIENT_PHONE = "+263772222222";
    private static final String STRANGER_PHONE = "+263774444444";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final MerchantRepository merchants = mock(MerchantRepository.class);
    private final UserService userService = mock(UserService.class);
    private final NotificationGateway notifications = mock(NotificationGateway.class);
    private final MemberActivityNotifier memberNotifier = mock(MemberActivityNotifier.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private VoucherService service;

    @BeforeEach
    void setUp() {
        LoyaltyProperties props = mock(LoyaltyProperties.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
        when(props.voucher().secret()).thenReturn("test-voucher-secret");
        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setTenantId(TENANT);
        when(merchants.findById(MERCHANT)).thenReturn(Optional.of(m));

        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class),
                mock(VoucherRedemptionRepository.class), mock(MerchantService.class),
                new MerchantAuthz(merchants, mock(ShopRepository.class)),
                new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
                mock(com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository.class),
                mock(LoyaltyUserRepository.class), userService, notifications, mock(FraudService.class),
                new LoyaltyMetrics(new SimpleMeterRegistry()), memberNotifier, props,
                new ExchangeRateService(mock(com.innbucks.loyaltyservice.repository.ExchangeRateRepository.class),
                        new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
                        new BigDecimal("25")),
                mock(org.springframework.context.ApplicationEventPublisher.class));
        service.setDataExposureMetrics(new DataExposureMetrics(registry));
        when(vouchers.lockById(any())).thenReturn(Optional.empty());
        when(vouchers.findByCode(anyString())).thenReturn(Optional.empty());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ---------------------------------------------------------------- transfer

    @Test
    void anotherCustomersVoucher_isTheUnknownVouchersAnswer_wordForWord() {
        LoyaltyException unknown = transferRefusal(UUID.randomUUID());

        Voucher v = liveVoucher(TENANT, null);
        LoyaltyException hidden = transferRefusal(v.getId());

        assertThat(hidden.getStatus()).isEqualTo(unknown.getStatus());
        assertThat(hidden.getCode()).isEqualTo(unknown.getCode()).isEqualTo("404 NOT_FOUND");
        assertThat(hidden.getMessage()).isEqualTo(unknown.getMessage()).isEqualTo("voucher not found");
        assertThat(v.getAssigneePhone()).isEqualTo(HOLDER_PHONE);
        verifyNoInteractions(notifications, memberNotifier);
        assertThat(hidden(DataExposureMetrics.ENDPOINT_TRANSFER)).isEqualTo(1.0);
    }

    @Test
    void anotherTenantsOrAPartnerVoucher_isTheSame404_neverCrossTenantOr409() {
        // Both used to be answered before the owner check: 403 CROSS_TENANT and
        // 409 VOUCHER_NOT_TRANSFERABLE, each saying the id exists.
        assertThat(transferRefusal(liveVoucher(OTHER_TENANT, null).getId()).getCode()).isEqualTo("404 NOT_FOUND");
        assertThat(transferRefusal(liveVoucher(TENANT, UUID.randomUUID()).getId()).getCode())
                .isEqualTo("404 NOT_FOUND");
        assertThat(hidden(DataExposureMetrics.ENDPOINT_TRANSFER)).isEqualTo(2.0);
    }

    @Test
    void theHolder_keepsEveryAnswerTheyHad() {
        asCustomer(HOLDER_PHONE);
        Voucher otherTenant = liveVoucher(OTHER_TENANT, null);
        assertThatThrownBy(() -> service.transfer(TENANT, otherTenant.getId(), toPhone()))
                .extracting(e -> ((LoyaltyException) e).getCode()).isEqualTo("CROSS_TENANT");
        Voucher partner = liveVoucher(TENANT, UUID.randomUUID());
        assertThatThrownBy(() -> service.transfer(TENANT, partner.getId(), toPhone()))
                .extracting(e -> ((LoyaltyException) e).getCode()).isEqualTo("VOUCHER_NOT_TRANSFERABLE");

        Voucher own = liveVoucher(TENANT, null);
        recipient();
        service.transfer(TENANT, own.getId(), toPhone());
        assertThat(own.getAssigneePhone()).isEqualTo(RECIPIENT_PHONE);
        assertThat(hidden(DataExposureMetrics.ENDPOINT_TRANSFER)).isZero();
    }

    @Test
    void staff_keepTheirAnswers() {
        // SUPER_ADMIN naming another tenant's voucher: CROSS_TENANT, as before.
        authenticate("ROLE_SUPER_ADMIN", null, null);
        Voucher otherTenant = liveVoucher(OTHER_TENANT, null);
        assertThatThrownBy(() -> service.transfer(TENANT, otherTenant.getId(), toPhone()))
                .extracting(e -> ((LoyaltyException) e).getCode()).isEqualTo("CROSS_TENANT");
        // A token without CUSTOMER that is not an admin: NOT_VOUCHER_OWNER, as before.
        authenticate("ROLE_GATE_SCANNER", null, HOLDER_PHONE);
        Voucher v = liveVoucher(TENANT, null);
        assertThatThrownBy(() -> service.transfer(TENANT, v.getId(), toPhone()))
                .extracting(e -> ((LoyaltyException) e).getCode()).isEqualTo("NOT_VOUCHER_OWNER");
        assertThat(hidden(DataExposureMetrics.ENDPOINT_TRANSFER)).isZero();
    }

    // ---------------------------------------------------------------- mark viewed

    @Test
    void markViewed_anotherCustomersCode_isNotFound_andCounted_theHoldersIsMarked() {
        Voucher v = liveVoucher(TENANT, null);
        when(vouchers.findByCode(v.getCode())).thenReturn(Optional.of(v));

        asCustomer(STRANGER_PHONE);
        assertThat(service.markViewed(v.getCode())).isFalse();
        assertThat(service.markViewed("9999999999999995")).isFalse();
        assertThat(v.getViewedAt()).isNull();
        assertThat(hidden(DataExposureMetrics.ENDPOINT_VIEWED)).isEqualTo(1.0);

        asCustomer(HOLDER_PHONE);
        assertThat(service.markViewed(v.getCode())).isTrue();
        assertThat(v.getViewedAt()).isNotNull();
    }

    // ---------------------------------------------------------------- the decision

    @Test
    void theDecision_isForCustomersWithoutTheEndpointsStaffRoles_whoAreNotTheHolder() {
        asCustomer(STRANGER_PHONE);
        assertThat(AccessPolicy.customerNamesAnotherHoldersVoucher(() -> HOLDER_PHONE)).isTrue();
        assertThat(AccessPolicy.customerNamesAnotherHoldersVoucher(() -> null))
                .as("a voucher with no holder is nobody's, so not the caller's").isTrue();
        asCustomer(HOLDER_PHONE);
        assertThat(AccessPolicy.customerNamesAnotherHoldersVoucher(() -> HOLDER_PHONE)).isFalse();

        authenticate("ROLE_SHOP_USER", MERCHANT, STRANGER_PHONE);
        assertThat(AccessPolicy.customerNamesAnotherHoldersVoucher(() -> HOLDER_PHONE))
                .as("no CUSTOMER role: not a customer").isFalse();

        var mixed = new UsernamePasswordAuthenticationToken("x", null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"), new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        mixed.setDetails(new CallerDetails(MERCHANT, null, STRANGER_PHONE, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(mixed);
        assertThat(AccessPolicy.customerNamesAnotherHoldersVoucher(() -> HOLDER_PHONE,
                "ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN"))
                .as("staff of the endpoint keep their answer").isFalse();
        assertThat(AccessPolicy.customerNamesAnotherHoldersVoucher(() -> HOLDER_PHONE)).isTrue();
    }

    // ---------------------------------------------------------------- fixtures

    private LoyaltyException transferRefusal(UUID voucherId) {
        asCustomer(STRANGER_PHONE);
        try {
            service.transfer(TENANT, voucherId, toPhone());
        } catch (LoyaltyException e) {
            return e;
        }
        throw new AssertionError("transfer was not refused");
    }

    private double hidden(String endpoint) {
        return registry.get(DataExposureMetrics.VOUCHER_NOT_OWNER_HIDDEN).tag("endpoint", endpoint).counter().count();
    }

    private Voucher liveVoucher(UUID tenant, UUID partnerId) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(tenant);
        v.setMerchantId(MERCHANT);
        v.setPartnerId(partnerId);
        v.setCode("4829137605128368");
        v.setSignature("sig");
        v.setStatus(Voucher.Status.ISSUED);
        v.setAssignedUserId(UUID.randomUUID());
        v.setAssigneePhone(HOLDER_PHONE);
        v.setUsesRemaining(1);
        v.setIssuedAt(Instant.now().minus(1, ChronoUnit.DAYS));
        v.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setValue(new BigDecimal("10.0000"));
        v.setCurrency("USD");
        when(vouchers.lockById(v.getId())).thenReturn(Optional.of(v));
        return v;
    }

    private void recipient() {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(UUID.randomUUID());
        u.setPhoneNumber(RECIPIENT_PHONE);
        when(userService.findOrCreatePending(eq(TENANT), eq(RECIPIENT_PHONE), any())).thenReturn(u);
    }

    private static Dtos.VoucherTransferRequest toPhone() {
        return new Dtos.VoucherTransferRequest(null, RECIPIENT_PHONE, null);
    }

    private static void asCustomer(String phone) {
        authenticate("ROLE_CUSTOMER", null, phone);
    }

    private static void authenticate(String role, UUID merchantId, String phone) {
        var auth = new UsernamePasswordAuthenticationToken(
                "caller@test.local", null, List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(merchantId, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

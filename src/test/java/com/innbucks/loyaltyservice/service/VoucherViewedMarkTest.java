package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.VoucherCodeGuessException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FC-96 (security review 2026-12-08): who may mark a voucher VIEWED through
 * {@code POST /loyalty/vouchers/codes/{code}/viewed}. Before the fix any staff
 * token (SHOP_USER, SHOP_ADMIN, MERCHANT_ADMIN) marked ANY voucher in the
 * system, another business's and partner vouchers included.
 *
 * <p>Now: the holder (proven phone), SUPER_ADMIN, and staff of the voucher's
 * own merchant, through the REAL {@link MerchantAuthz} over mocked
 * repositories; a partner voucher is the holder's and SUPER_ADMIN's only.
 * Staff without the right get the unknown-code answer (no error, nothing
 * written), which is what POS guide v2.5 §10.1 promises a till. The
 * "another merchant" and "partner voucher" cases fail on the code before the fix.
 */
class VoucherViewedMarkTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT_A = UUID.randomUUID();
    private static final UUID MERCHANT_B = UUID.randomUUID();
    private static final UUID ORG_A = UUID.randomUUID();
    private static final UUID ORG_B = UUID.randomUUID();
    private static final String HOLDER = "+263786546765";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final MerchantRepository merchantRepo = mock(MerchantRepository.class);
    private VoucherService service;

    @BeforeEach
    void setUp() {
        merchant(MERCHANT_A, ORG_A);
        merchant(MERCHANT_B, ORG_B);
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class),
                mock(VoucherRedemptionRepository.class), mock(MerchantService.class),
                new MerchantAuthz(merchantRepo, mock(ShopRepository.class)),
                new SupportedCurrencies("USD", "USD"), mock(LoyaltyRuleRepository.class),
                mock(LoyaltyUserRepository.class), mock(UserService.class), mock(NotificationGateway.class),
                mock(FraudService.class), mock(LoyaltyMetrics.class), mock(MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null),
                new ExchangeRateService(mock(ExchangeRateRepository.class),
                        new SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
                mock(ApplicationEventPublisher.class));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void merchant(UUID id, UUID organization) {
        Merchant m = new Merchant();
        m.setId(id);
        m.setTenantId(TENANT);
        m.setOrganizationId(organization);
        when(merchantRepo.findById(id)).thenReturn(Optional.of(m));
    }

    private Voucher voucher(UUID merchantId, UUID partnerId) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(merchantId);
        v.setPartnerId(partnerId);
        v.setCode("40" + Long.toString(Math.abs(System.nanoTime() % 100_000_000_000_000L)));
        v.setStatus(Voucher.Status.ISSUED);
        v.setAssigneePhone(HOLDER);
        v.setIssuedAt(Instant.now());
        when(vouchers.findByCode(v.getCode())).thenReturn(Optional.of(v));
        return v;
    }

    private static void as(String role, CallerDetails details) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(details);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void tillOf(UUID merchantId) {
        as("ROLE_SHOP_USER", new CallerDetails(merchantId, UUID.randomUUID(), null, UUID.randomUUID()));
    }

    private static void assertMarked(Voucher v) {
        assertThat(v.getViewedAt()).isNotNull();
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.VIEWED);
    }

    private static void assertUntouched(Voucher v) {
        assertThat(v.getViewedAt()).isNull();
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.ISSUED);
    }

    @Test
    void aTill_marksItsOwnMerchantsVoucher() {
        Voucher v = voucher(MERCHANT_A, null);
        tillOf(MERCHANT_A);

        assertThat(service.markViewed(v.getCode())).isTrue();
        assertMarked(v);
    }

    @Test
    void aTillOfAnotherMerchant_getsTheUnknownCodeAnswer_andMarksNothing() {
        Voucher v = voucher(MERCHANT_A, null);
        tillOf(MERCHANT_B);

        // No exception (the controller answers 200 as for an unknown code); nothing written.
        service.markViewed(v.getCode());
        assertUntouched(v);
    }

    @Test
    void aSupervisorOfAnotherMerchant_marksNothing() {
        Voucher v = voucher(MERCHANT_A, null);
        as("ROLE_SHOP_ADMIN", new CallerDetails(MERCHANT_B, UUID.randomUUID(), null, UUID.randomUUID()));

        service.markViewed(v.getCode());
        assertUntouched(v);
    }

    @Test
    void aMerchantAdmin_marksOnlyItsOwnBusinesssVouchers() {
        Voucher theirs = voucher(MERCHANT_B, null);
        Voucher own = voucher(MERCHANT_A, null);
        as("ROLE_MERCHANT_ADMIN", new CallerDetails(null, null, null, UUID.randomUUID(), ORG_A));

        service.markViewed(theirs.getCode());
        service.markViewed(own.getCode());

        assertUntouched(theirs);
        assertMarked(own);
    }

    @Test
    void aPartnerVoucher_isNeverMarkedByStaff_evenItsEscrowMerchants() {
        Voucher partner = voucher(MERCHANT_A, UUID.randomUUID());
        tillOf(MERCHANT_A);
        service.markViewed(partner.getCode());
        assertUntouched(partner);

        as("ROLE_MERCHANT_ADMIN", new CallerDetails(null, null, null, UUID.randomUUID(), ORG_A));
        service.markViewed(partner.getCode());
        assertUntouched(partner);
    }

    @Test
    void aPartnerVoucher_isMarkedByItsHolder_andBySuperAdmin() {
        Voucher byHolder = voucher(MERCHANT_A, UUID.randomUUID());
        as("ROLE_CUSTOMER", new CallerDetails(null, null, HOLDER, UUID.randomUUID()));
        service.markViewed(byHolder.getCode());
        assertMarked(byHolder);

        Voucher byOwner = voucher(MERCHANT_A, UUID.randomUUID());
        as("ROLE_SUPER_ADMIN", new CallerDetails(null, null, null, UUID.randomUUID()));
        service.markViewed(byOwner.getCode());
        assertMarked(byOwner);
    }

    @Test
    void superAdmin_marksAnyMerchantsVoucher() {
        Voucher v = voucher(MERCHANT_B, null);
        as("ROLE_SUPER_ADMIN", new CallerDetails(null, null, null, UUID.randomUUID()));

        service.markViewed(v.getCode());
        assertMarked(v);
    }

    @Test
    void theHolder_marksTheirOwn_andAnotherCustomerIsStillTheCountedRefusal() {
        Voucher v = voucher(MERCHANT_A, null);
        as("ROLE_CUSTOMER", new CallerDetails(null, null, "+263770000111", UUID.randomUUID()));
        assertThatThrownBy(() -> service.markViewed(v.getCode()))
                .isInstanceOfSatisfying(VoucherCodeGuessException.class, e -> {
                    assertThat(e.getStatus().value()).isEqualTo(403);
                    assertThat(e.getCode()).isEqualTo("NOT_VOUCHER_OWNER");
                    assertThat(e.getMessage()).isEqualTo("you can only act on your own vouchers");
                });
        assertUntouched(v);

        as("ROLE_CUSTOMER", new CallerDetails(null, null, HOLDER, UUID.randomUUID()));
        service.markViewed(v.getCode());
        assertMarked(v);
    }

    @Test
    void aStaffTokenCarryingTheHoldersPhone_isStillJudgedAsStaff() {
        // FC-77: a staff token's phone claim proves nothing, so a till of
        // another merchant typing the holder's number on its own account
        // marks nothing.
        Voucher v = voucher(MERCHANT_A, null);
        as("ROLE_SHOP_USER", new CallerDetails(MERCHANT_B, UUID.randomUUID(), HOLDER, UUID.randomUUID()));

        service.markViewed(v.getCode());
        assertUntouched(v);
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedeemScope;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@code GET /loyalty/users/me/vouchers/{voucherId}/where} (2026-12-14): who gets
 * an answer, and which merchants are listed. Every listed merchant is chosen by
 * {@link VoucherService#acceptsAt}, the redeem's own predicate; the end-to-end
 * proof that a listed merchant redeems and an unlisted one is refused
 * {@code WRONG_MERCHANT} is {@code VoucherPlacesPostgresIT}.
 */
class VoucherPlacesServiceTest {

    private static final String HOLDER = "+263771112233";
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID BUSINESS = UUID.randomUUID();

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherService voucherService = mock(VoucherService.class);
    private final MerchantRepository merchants = mock(MerchantRepository.class);
    private final MerchantService merchantService = mock(MerchantService.class);
    private final ShopRepository shops = mock(ShopRepository.class);
    private final VoucherPlacesService service =
            new VoucherPlacesService(vouchers, voucherService, merchants, merchantService, shops);

    private Merchant chickenInn;
    private Merchant pizzaInn;
    private Merchant otherBusiness;
    private Merchant escrow;
    private Merchant bakersInn;

    @BeforeEach
    void seed() {
        chickenInn = merchant("Chicken Inn", BUSINESS);
        pizzaInn = merchant("Pizza Inn", BUSINESS);
        bakersInn = merchant("bakers Inn", BUSINESS);
        otherBusiness = merchant("Another Business", UUID.randomUUID());
        escrow = merchant("Partner Storefront", BUSINESS);
        escrow.setEscrowMode(true);
        when(merchants.findByTenantIdAndStatus(TENANT, Merchant.Status.ACTIVE))
                .thenReturn(List.of(otherBusiness, pizzaInn, escrow, chickenInn, bakersInn));
        when(shops.findByTenantIdAndMerchantIdInAndStatus(eq(TENANT), anyCollection(), eq(Shop.Status.ACTIVE),
                any(Pageable.class))).thenReturn(List.of());
        customer(HOLDER);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static Merchant merchant(String name, UUID organization) {
        Merchant m = new Merchant();
        m.setId(UUID.randomUUID());
        m.setTenantId(TENANT);
        m.setName(name);
        m.setCategory("F&B");
        m.setOrganizationId(organization);
        m.setStatus(Merchant.Status.ACTIVE);
        return m;
    }

    private static Shop shop(Merchant m, String name) {
        Shop s = new Shop();
        s.setId(UUID.randomUUID());
        s.setTenantId(TENANT);
        s.setMerchantId(m.getId());
        s.setName(name);
        s.setAddress(name + " street");
        return s;
    }

    private Voucher voucher(Merchant issuer, VoucherRedeemScope scope) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(issuer == null ? null : issuer.getId());
        v.setRedeemScope(scope);
        v.setAssigneePhone(HOLDER);
        when(vouchers.findById(v.getId())).thenReturn(Optional.of(v));
        when(voucherService.holderPhone(v)).thenReturn(HOLDER);
        return v;
    }

    private static void customer(String phone) {
        var auth = new UsernamePasswordAuthenticationToken("customer@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, phone, null));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static List<UUID> ids(Dtos.VoucherPlacesResponse r) {
        return r.merchants().stream().map(Dtos.VoucherPlaceMerchant::merchantId).toList();
    }

    private static void assertNotFound(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LoyaltyException.class, e -> {
            assertThat(e.getStatus().value()).isEqualTo(404);
            assertThat(e.getCode()).isEqualTo("404 NOT_FOUND");
            assertThat(e.getMessage()).isEqualTo("voucher not found");
        });
    }

    @Test
    void aMerchantVoucher_listsItsOwnMerchantOnly() {
        Voucher v = voucher(chickenInn, VoucherRedeemScope.MERCHANT);

        Dtos.VoucherPlacesResponse r = service.placesFor(v.getId());

        assertThat(r.voucherId()).isEqualTo(v.getId());
        assertThat(r.redeemScope()).isEqualTo("MERCHANT");
        assertThat(r.redeemableIn()).isNull();
        assertThat(ids(r)).containsExactly(chickenInn.getId());
        assertThat(r.truncated()).isFalse();
    }

    @Test
    void aBrandVoucher_listsItsOwnBusiness_lessEscrowAndExclusions_byName() {
        Voucher v = voucher(chickenInn, VoucherRedeemScope.BRAND);
        v.setExcludedMerchantIds(new ArrayList<>(List.of(pizzaInn.getId())));

        Dtos.VoucherPlacesResponse r = service.placesFor(v.getId());

        // Case-insensitive by name: bakers, Chicken. Never the other business,
        // the escrow storefront or the excluded merchant.
        assertThat(ids(r)).containsExactly(bakersInn.getId(), chickenInn.getId());
    }

    @Test
    void eachListedMerchantIsOneTheRedeemsPredicateAccepts_andNoOther() {
        Voucher v = voucher(chickenInn, VoucherRedeemScope.BRAND);

        Dtos.VoucherPlacesResponse r = service.placesFor(v.getId());

        for (Merchant m : List.of(otherBusiness, pizzaInn, escrow, chickenInn, bakersInn)) {
            boolean accepted = VoucherService.acceptsAt(v, TENANT, m.getId(), () -> m, () -> chickenInn);
            assertThat(ids(r).contains(m.getId())).as(m.getName()).isEqualTo(accepted);
        }
    }

    @Test
    void shopsAreGroupedUnderTheirMerchant_activeOnly_andAMerchantMayHaveNone() {
        Voucher v = voucher(chickenInn, VoucherRedeemScope.BRAND);
        Shop westgate = shop(chickenInn, "Chicken Inn Westgate");
        when(shops.findByTenantIdAndMerchantIdInAndStatus(eq(TENANT), anyCollection(), eq(Shop.Status.ACTIVE),
                any(Pageable.class))).thenReturn(List.of(westgate));

        Dtos.VoucherPlacesResponse r = service.placesFor(v.getId());

        Dtos.VoucherPlaceMerchant chicken = r.merchants().stream()
                .filter(m -> m.merchantId().equals(chickenInn.getId())).findFirst().orElseThrow();
        assertThat(chicken.shops()).containsExactly(
                new Dtos.VoucherPlaceShop(westgate.getId(), "Chicken Inn Westgate", "Chicken Inn Westgate street"));
        Dtos.VoucherPlaceMerchant bakers = r.merchants().stream()
                .filter(m -> m.merchantId().equals(bakersInn.getId())).findFirst().orElseThrow();
        assertThat(bakers.shops()).isEmpty();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<UUID>> asked = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(shops).findByTenantIdAndMerchantIdInAndStatus(eq(TENANT), asked.capture(),
                eq(Shop.Status.ACTIVE), page.capture());
        assertThat(asked.getValue()).containsExactlyInAnyOrder(chickenInn.getId(), pizzaInn.getId(), bakersInn.getId());
        assertThat(page.getValue().getPageSize()).isEqualTo(VoucherPlacesService.MAX_SHOPS + 1);
    }

    @Test
    void moreThanTwoHundredShops_isCutAndSaysSo() {
        Voucher v = voucher(chickenInn, VoucherRedeemScope.MERCHANT);
        List<Shop> many = new ArrayList<>();
        for (int i = 0; i <= VoucherPlacesService.MAX_SHOPS; i++) {
            many.add(shop(chickenInn, "Shop " + i));
        }
        when(shops.findByTenantIdAndMerchantIdInAndStatus(eq(TENANT), anyCollection(), eq(Shop.Status.ACTIVE),
                any(Pageable.class))).thenReturn(many);

        Dtos.VoucherPlacesResponse r = service.placesFor(v.getId());

        assertThat(r.truncated()).isTrue();
        assertThat(r.merchants().get(0).shops()).hasSize(VoucherPlacesService.MAX_SHOPS);
    }

    @Test
    void aPartnerVoucher_isSpentThroughItsPartner_andListsNoMerchant() {
        Voucher v = voucher(escrow, VoucherRedeemScope.MERCHANT);
        v.setPartnerId(UUID.randomUUID());

        Dtos.VoucherPlacesResponse r = service.placesFor(v.getId());

        assertThat(r.redeemableIn()).isEqualTo("PARTNER");
        assertThat(r.merchants()).isEmpty();
        verifyNoInteractions(merchants, shops);
    }

    @Test
    void aPartnerVoucherHeldUnderAnotherSpelling_isStillTheHolders() {
        Voucher v = voucher(escrow, VoucherRedeemScope.MERCHANT);
        v.setPartnerId(UUID.randomUUID());
        when(voucherService.holderPhone(v)).thenReturn("0771112233");

        assertThat(service.placesFor(v.getId()).redeemableIn()).isEqualTo("PARTNER");
    }

    @Test
    void aVoucherWithNoMerchant_isAcceptedByEveryActiveMerchant_asTheRedeemTreatsIt() {
        Voucher v = voucher(null, VoucherRedeemScope.MERCHANT);

        assertThat(ids(service.placesFor(v.getId())))
                .containsExactlyInAnyOrder(otherBusiness.getId(), pizzaInn.getId(), escrow.getId(),
                        chickenInn.getId(), bakersInn.getId());
    }

    @Test
    void anUnknownVoucher_andAnotherCustomersVoucher_areTheSame404() {
        assertNotFound(() -> service.placesFor(UUID.randomUUID()));

        Voucher someoneElses = voucher(chickenInn, VoucherRedeemScope.BRAND);
        when(voucherService.holderPhone(someoneElses)).thenReturn("+263779998877");
        assertNotFound(() -> service.placesFor(someoneElses.getId()));
        verifyNoInteractions(merchants, shops);
    }

    @Test
    void aVoucherWithNoHolder_isNobodys() {
        Voucher stock = voucher(chickenInn, VoucherRedeemScope.BRAND);
        when(voucherService.holderPhone(stock)).thenReturn(null);
        assertNotFound(() -> service.placesFor(stock.getId()));
    }

    @Test
    void aStaffTokenCarryingTheHoldersPhone_provesNothing() {
        Voucher v = voucher(chickenInn, VoucherRedeemScope.BRAND);
        var auth = new UsernamePasswordAuthenticationToken("till@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(chickenInn.getId(), UUID.randomUUID(), HOLDER, null));
        SecurityContextHolder.getContext().setAuthentication(auth);

        assertNotFound(() -> service.placesFor(v.getId()));
        verify(voucherService, never()).holderPhone(v);
    }
}

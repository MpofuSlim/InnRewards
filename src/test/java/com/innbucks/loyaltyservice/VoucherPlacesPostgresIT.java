package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedeemScope;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.TenantService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.service.VoucherPlacesService;
import com.innbucks.loyaltyservice.service.VoucherService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The Super app's "where can I spend this voucher?" list (2026-12-14) against
 * real Postgres, and the property it exists for: <b>the list and the redeem
 * never disagree</b>. Every merchant listed redeems the voucher, and every
 * ACTIVE merchant of the program left out is refused {@code WRONG_MERCHANT},
 * because both ask {@code VoucherService.acceptsAt}. And (owner decision,
 * 2026-12-14) a switched-off merchant or shop is neither listed nor accepted:
 * the redeem answers {@code MERCHANT_INACTIVE} / {@code SHOP_INACTIVE}, spends
 * nothing and writes no fraud evidence, because both ask
 * {@code VoucherService.takesVouchers}.
 *
 * <p>The redeems run as the fixture's SUPER_ADMIN, as in
 * {@code BrandWideVoucherPostgresIT}: the merchant scope check does not depend
 * on who redeems. The list is read as the holder, on a customer session.
 */
class VoucherPlacesPostgresIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenantRepository;
    @Autowired TenantService tenantService;
    @Autowired MerchantService merchantService;
    @Autowired UserService userService;
    @Autowired VoucherService voucherService;
    @Autowired VoucherRepository voucherRepository;
    @Autowired VoucherPlacesService placesService;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean UserServiceClient userServiceClient;

    private final UUID business = UUID.randomUUID();
    private UUID tenantId;
    private UUID chickenInn;
    private UUID pizzaInn;
    private UUID otherBusiness;
    private UUID escrow;
    private UUID closed;
    private UUID westgate;
    private UUID closedBranch;
    private UUID userId;
    private String phone;

    @BeforeEach
    void seed() {
        when(userServiceClient.getCustomerTier(anyString()))
                .thenAnswer(inv -> Optional.of(new com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO(
                        inv.getArgument(0), 1, 2)));
        Tenant t = new Tenant();
        t.setCode("where-" + System.nanoTime());
        t.setName("Where Test Brands");
        tenantId = tenantRepository.save(t).getId();
        tenantService.setVoucherRedeemScope(tenantId, VoucherRedeemScope.BRAND);

        chickenInn = merchant("Chicken Inn Where", business);
        pizzaInn = merchant("Pizza Inn Where", business);
        otherBusiness = merchant("Other Business Where", UUID.randomUUID());
        escrow = merchant("Partner Escrow Where", business);
        jdbc.update("UPDATE merchants SET escrow_mode = true WHERE id = ?", escrow);
        closed = merchant("Closed Sibling Where", business);
        jdbc.update("UPDATE merchants SET status = 'INACTIVE' WHERE id = ?", closed);

        westgate = shop(chickenInn, "Chicken Inn Westgate", "ACTIVE");
        closedBranch = shop(chickenInn, "Chicken Inn Closed Branch", "INACTIVE");
        shop(pizzaInn, "Pizza Inn Avondale", "ACTIVE");

        phone = "+26377" + (1000000 + (System.nanoTime() % 8999999));
        LoyaltyUser u = userService.findOrEnrol(tenantId, phone, chickenInn);
        userId = u.getId();
    }

    private UUID merchant(String name, UUID organizationId) {
        UUID id = merchantService.create(tenantId,
                new Dtos.MerchantRequest(name, "F&B", "USD", Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        jdbc.update("UPDATE merchants SET organization_id = ? WHERE id = ?", organizationId, id);
        return id;
    }

    private UUID shop(UUID merchantId, String name, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO shops (id, tenant_id, merchant_id, name, address, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, now(), now())",
                id, tenantId, merchantId, name, name + " road", status);
        return id;
    }

    private Dtos.VoucherResponse issueAt(UUID merchant) {
        return voucherService.issue(tenantId, new Dtos.IssueVoucherRequest(merchant, null,
                new BigDecimal("50.00"), "USD", null, null, null, userId,
                Voucher.DeliveryChannel.NONE, null));
    }

    private Dtos.RedemptionResponse redeemAt(UUID merchant, String code) {
        return redeemAt(merchant, code, "ref-" + System.nanoTime());
    }

    private Dtos.RedemptionResponse redeemAt(UUID merchant, String code, String reference) {
        return voucherService.redeemIdempotent(tenantId, merchant,
                new Dtos.RedeemVoucherRequest(merchant, code, userId, "TILL", "dev", "127.0.0.1",
                        new BigDecimal("1.00"), reference));
    }

    /** A till of {@code shopId} at {@code merchant}: a SHOP_USER token pinned to both. */
    private Dtos.RedemptionResponse redeemAtTill(UUID merchant, UUID shopId, String code) {
        var previous = SecurityContextHolder.getContext().getAuthentication();
        var auth = new UsernamePasswordAuthenticationToken("till@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(merchant, shopId, null, null));
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            return redeemAt(merchant, code);
        } finally {
            SecurityContextHolder.getContext().setAuthentication(previous);
        }
    }

    private int fraudRows(String code) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM fraud_attempts WHERE voucher_code = ?",
                Integer.class, code);
        return n == null ? 0 : n;
    }

    private BigDecimal balanceOf(UUID voucherId) {
        return voucherRepository.findById(voucherId).orElseThrow().getRemainingBalance();
    }

    /** A switched-off place: refused with its code, nothing spent, no fraud evidence. */
    private void assertClosed(org.assertj.core.api.ThrowableAssert.ThrowingCallable redeem, Dtos.VoucherResponse v,
                              String code) {
        int fraudBefore = fraudRows(v.code());
        BigDecimal balanceBefore = balanceOf(v.id());
        assertThatThrownBy(redeem)
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus().value()).isEqualTo(400);
                    assertThat(e.getCode()).isEqualTo(code);
                });
        assertThat(balanceOf(v.id())).as("nothing spent").isEqualByComparingTo(balanceBefore);
        assertThat(fraudRows(v.code())).as("no fraud evidence").isEqualTo(fraudBefore);
    }

    private Dtos.VoucherPlacesResponse placesAsHolder(UUID voucherId) {
        var previous = SecurityContextHolder.getContext().getAuthentication();
        var auth = new UsernamePasswordAuthenticationToken("customer@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, phone, null));
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            return placesService.placesFor(voucherId);
        } finally {
            SecurityContextHolder.getContext().setAuthentication(previous);
        }
    }

    private List<UUID> activeMerchantsOfTheProgram() {
        return jdbc.queryForList("SELECT id FROM merchants WHERE tenant_id = ? AND status = 'ACTIVE'",
                UUID.class, tenantId);
    }

    private List<UUID> inactiveMerchantsOfTheProgram() {
        return jdbc.queryForList("SELECT id FROM merchants WHERE tenant_id = ? AND status <> 'ACTIVE'",
                UUID.class, tenantId);
    }

    private void assertTheListAndTheRedeemAgree(Dtos.VoucherResponse v) {
        Dtos.VoucherPlacesResponse places = placesAsHolder(v.id());
        List<UUID> listed = places.merchants().stream().map(Dtos.VoucherPlaceMerchant::merchantId).toList();

        List<UUID> unlisted = new ArrayList<>(activeMerchantsOfTheProgram());
        unlisted.removeAll(listed);
        List<UUID> inactive = inactiveMerchantsOfTheProgram();
        assertThat(inactive).as("the fixture has a switched-off merchant").isNotEmpty();
        assertThat(listed).as("a switched-off merchant is never listed").doesNotContainAnyElementsOf(inactive);
        for (UUID m : inactive) {
            assertClosed(() -> redeemAt(m, v.code()), v, "MERCHANT_INACTIVE");
        }
        for (UUID m : unlisted) {
            assertThatThrownBy(() -> redeemAt(m, v.code()))
                    .as("an active merchant left off the list refuses the voucher")
                    .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                        assertThat(e.getStatus().value()).isEqualTo(403);
                        assertThat(e.getCode()).isEqualTo("WRONG_MERCHANT");
                    });
        }
        for (UUID m : listed) {
            assertThat(redeemAt(m, v.code()).value())
                    .as("a listed merchant redeems the voucher")
                    .isEqualByComparingTo("1.00");
        }
    }

    @Test
    void aBrandVoucher_listsItsOwnBusiness_andTheRedeemAgreesWithEveryEntry() {
        Dtos.VoucherResponse v = issueAt(chickenInn);
        assertThat(v.redeemScope()).isEqualTo("BRAND");

        Dtos.VoucherPlacesResponse places = placesAsHolder(v.id());

        assertThat(places.redeemScope()).isEqualTo("BRAND");
        assertThat(places.redeemableIn()).isNull();
        assertThat(places.truncated()).isFalse();
        assertThat(places.merchants()).extracting(Dtos.VoucherPlaceMerchant::name)
                .containsExactly("Chicken Inn Where", "Pizza Inn Where");
        assertThat(places.merchants().get(0).shops()).extracting(Dtos.VoucherPlaceShop::name)
                .containsExactly("Chicken Inn Westgate");
        assertThat(places.merchants().get(0).shops().get(0).address()).isEqualTo("Chicken Inn Westgate road");
        assertThat(places.merchants().get(1).shops()).extracting(Dtos.VoucherPlaceShop::name)
                .containsExactly("Pizza Inn Avondale");

        assertTheListAndTheRedeemAgree(v);
    }

    @Test
    void aMerchantVoucher_listsItsIssuerOnly_andTheRedeemAgrees() {
        tenantService.setVoucherRedeemScope(tenantId, VoucherRedeemScope.MERCHANT);
        Dtos.VoucherResponse v = issueAt(chickenInn);

        assertThat(placesAsHolder(v.id()).merchants()).extracting(Dtos.VoucherPlaceMerchant::merchantId)
                .containsExactly(chickenInn);
        assertTheListAndTheRedeemAgree(v);
    }

    @Test
    void anExcludedSibling_isNeitherListedNorAccepted() {
        jdbc.update("INSERT INTO loyalty_rules (id, tenant_id, merchant_id, transaction_type, "
                        + "points_per_unit, multiplier, active, voucher_excluded_merchant_ids) "
                        + "VALUES (?, ?, ?, 'PURCHASE', 1, 1, true, ?)",
                UUID.randomUUID(), tenantId, chickenInn, pizzaInn.toString());
        Dtos.VoucherResponse v = issueAt(chickenInn);

        assertThat(placesAsHolder(v.id()).merchants()).extracting(Dtos.VoucherPlaceMerchant::merchantId)
                .containsExactly(chickenInn);
        assertTheListAndTheRedeemAgree(v);
    }

    @Test
    void aBrandVoucherWhoseIssuerIsSwitchedOff_isTakenByTheOpenSiblingsOnly() {
        Dtos.VoucherResponse v = issueAt(chickenInn);
        jdbc.update("UPDATE merchants SET status = 'INACTIVE' WHERE id = ?", chickenInn);

        assertThat(placesAsHolder(v.id()).merchants()).extracting(Dtos.VoucherPlaceMerchant::merchantId)
                .containsExactly(pizzaInn);
        assertTheListAndTheRedeemAgree(v);
    }

    @Test
    void aTillOfASwitchedOffShop_isRefusedShopInactive_andItsShopIsNotListed() {
        Dtos.VoucherResponse v = issueAt(chickenInn);

        assertThat(placesAsHolder(v.id()).merchants().get(0).shops())
                .extracting(Dtos.VoucherPlaceShop::shopId).containsExactly(westgate);
        assertClosed(() -> redeemAtTill(chickenInn, closedBranch, v.code()), v, "SHOP_INACTIVE");
        assertThat(redeemAtTill(chickenInn, westgate, v.code()).value())
                .as("an open shop of the same merchant takes it")
                .isEqualByComparingTo("1.00");
    }

    @Test
    void aRetryOfAUseMadeBeforeTheSwitchOff_stillReplaysIt() {
        Dtos.VoucherResponse v = issueAt(chickenInn);
        String reference = "ref-replay-" + System.nanoTime();
        Dtos.RedemptionResponse first = redeemAt(chickenInn, v.code(), reference);
        jdbc.update("UPDATE merchants SET status = 'INACTIVE' WHERE id = ?", chickenInn);

        Dtos.RedemptionResponse again = redeemAt(chickenInn, v.code(), reference);

        assertThat(again.replayed()).isTrue();
        assertThat(again.redemptionId()).isEqualTo(first.redemptionId());
        assertThat(balanceOf(v.id())).isEqualByComparingTo("49.00");
        assertClosed(() -> redeemAt(chickenInn, v.code()), v, "MERCHANT_INACTIVE");
    }

    @Test
    void anotherCustomer_getsTheSame404AsAnUnknownVoucher() {
        Dtos.VoucherResponse v = issueAt(chickenInn);
        String holder = phone;
        phone = "+263779990001";
        try {
            for (UUID id : List.of(v.id(), UUID.randomUUID())) {
                assertThatThrownBy(() -> placesAsHolder(id))
                        .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                            assertThat(e.getStatus().value()).isEqualTo(404);
                            assertThat(e.getCode()).isEqualTo("404 NOT_FOUND");
                            assertThat(e.getMessage()).isEqualTo("voucher not found");
                        });
            }
        } finally {
            phone = holder;
        }
    }

    @Test
    void theAnswerCarriesNoVoucherCode() {
        Dtos.VoucherResponse v = issueAt(chickenInn);
        assertThat(placesAsHolder(v.id()).toString()).doesNotContain(v.code());
        assertThat(voucherRepository.findById(v.id()).orElseThrow().getRemainingBalance())
                .as("reading the list spends nothing").isEqualByComparingTo("50.00");
    }
}

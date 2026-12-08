package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedeemScope;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.TenantService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.service.VoucherService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Brand-wide voucher redemption (V72) against real Postgres: a voucher issued
 * by one merchant of a brand spends at the others.
 *
 * <p>The two halves of the design are what these cases are for, and neither is
 * visible from a unit test of {@code usableAt} alone:
 *
 * <ul>
 *   <li>the SCOPE is frozen at issue, so a voucher issued while the brand was
 *       MERCHANT-scoped stays merchant-locked after the switch — which is what
 *       makes switching back safe for vouchers customers already hold;</li>
 *   <li>the MEMBERSHIP is resolved at redeem, so a merchant onboarded AFTER a
 *       voucher was issued accepts it with no backfill. A design that stamped
 *       the allow-list instead would pass every other case here and fail that
 *       one, silently, months later.</li>
 * </ul>
 *
 * <p>The escrow case is the guard a partner's integration contract rests on:
 * discharging a brand voucher at a partner's merchant would owe its value from
 * holding with no funding leg having paid it in, which only surfaces later as a
 * V70 {@code LEDGER_MISMATCH}.
 *
 * <p>The Postgres container is shared between IT classes, so every tenant here
 * is created fresh and assertions are about this test's own rows.
 */
class BrandWideVoucherPostgresIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenantRepository;
    @Autowired TenantService tenantService;
    @Autowired MerchantService merchantService;
    @Autowired MerchantRepository merchantRepository;
    @Autowired UserService userService;
    @Autowired VoucherService voucherService;
    @Autowired VoucherRepository voucherRepository;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean UserServiceClient userServiceClient;

    private UUID tenantId;
    private UUID chickenInn;
    private UUID pizzaInn;
    private UUID userId;

    @BeforeEach
    void seed() {
        when(userServiceClient.getCustomerTier(anyString()))
                .thenAnswer(inv -> Optional.of(new com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO(
                        inv.getArgument(0), 1, 2)));
        Tenant t = new Tenant();
        t.setCode("brand-" + System.nanoTime());
        t.setName("Simbisa Test Brands");
        tenantId = tenantRepository.save(t).getId();

        chickenInn = merchant("Chicken Inn Test");
        pizzaInn = merchant("Pizza Inn Test");

        LoyaltyUser u = userService.findOrEnrol(tenantId,
                "+26377" + (1000000 + (System.nanoTime() % 8999999)), chickenInn);
        userId = u.getId();
    }

    /**
     * The business every merchant of this test belongs to (FC-84): a BRAND
     * voucher spends only at merchants of the issuer's own organization.
     */
    private final UUID business = UUID.randomUUID();

    private UUID merchant(String name) {
        return merchant(name, business);
    }

    private UUID merchant(String name, UUID organizationId) {
        UUID id = merchantService.create(tenantId,
                new Dtos.MerchantRequest(name, "F&B", "USD", Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        jdbc.update("UPDATE merchants SET organization_id = ? WHERE id = ?", organizationId, id);
        return id;
    }

    private void brandScoped() {
        tenantService.setVoucherRedeemScope(tenantId, VoucherRedeemScope.BRAND);
    }

    /**
     * A test that needs the pre-V72 behaviour says so, rather than leaning on
     * the starting value: a tenant created through the API now defaults to
     * BRAND, which is the whole point of the setting.
     */
    private void merchantScoped() {
        tenantService.setVoucherRedeemScope(tenantId, VoucherRedeemScope.MERCHANT);
    }

    private Dtos.VoucherResponse issueAt(UUID merchant) {
        return voucherService.issue(tenantId, new Dtos.IssueVoucherRequest(merchant, null,
                new BigDecimal("50.00"), "USD", null, null, null, userId,
                Voucher.DeliveryChannel.NONE, null));
    }

    private Dtos.RedemptionResponse redeemAt(UUID merchant, String code, String amount) {
        return voucherService.redeemIdempotent(tenantId, merchant,
                new Dtos.RedeemVoucherRequest(merchant, code, userId, "TILL", "dev", "127.0.0.1",
                        new BigDecimal(amount), "ref-" + System.nanoTime()));
    }

    @Test
    void aBrandVoucherSpendsAtASiblingMerchant() {
        brandScoped();
        Dtos.VoucherResponse v = issueAt(chickenInn);

        assertThat(v.redeemScope()).as("the scope is on the wire, so a till can tell").isEqualTo("BRAND");

        Dtos.RedemptionResponse r = redeemAt(pizzaInn, v.code(), "20.00");

        assertThat(r.value()).isEqualByComparingTo("20.00");
        assertThat(r.remainingBalance()).isEqualByComparingTo("30.00");
    }

    @Test
    void fc84_anotherBusinessSharingTheTenant_isRefusedWrongMerchant() {
        // The bug: a BRAND voucher of one business spent at ANOTHER business of
        // the same tenant, with nothing to settle the value between them. The
        // refusal is the one a till already knows, word for word.
        brandScoped();
        Dtos.VoucherResponse v = issueAt(chickenInn);
        UUID otherBusiness = merchant("Other Business Test", UUID.randomUUID());

        assertThatThrownBy(() -> redeemAt(otherBusiness, v.code(), "20.00"))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus().value()).isEqualTo(403);
                    assertThat(e.getCode()).isEqualTo("WRONG_MERCHANT");
                    assertThat(e.getMessage()).isEqualTo("This voucher can't be redeemed at this shop.");
                });
        assertThat(voucherRepository.findById(v.id()).orElseThrow().getRemainingBalance())
                .isEqualByComparingTo("50.00");
        // ...while the issuer's own business still takes it.
        assertThat(redeemAt(pizzaInn, v.code(), "20.00").value()).isEqualByComparingTo("20.00");
    }

    @Test
    void fc84_aMerchantWithNoOrganization_matchesNothingButItself() {
        brandScoped();
        UUID loneIssuer = merchant("Lone Issuer Test", null);
        UUID loneAcceptor = merchant("Lone Acceptor Test", null);
        Dtos.VoucherResponse fromLone = issueAt(loneIssuer);
        Dtos.VoucherResponse fromBusiness = issueAt(chickenInn);

        assertThatThrownBy(() -> redeemAt(loneAcceptor, fromLone.code(), "5.00"))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WRONG_MERCHANT"));
        assertThatThrownBy(() -> redeemAt(loneAcceptor, fromBusiness.code(), "5.00"))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WRONG_MERCHANT"));
        assertThatThrownBy(() -> redeemAt(chickenInn, fromLone.code(), "5.00"))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WRONG_MERCHANT"));
        assertThat(redeemAt(loneIssuer, fromLone.code(), "5.00").value()).isEqualByComparingTo("5.00");
    }

    @Test
    void aVoucherIssuedBeforeTheSwitchStaysMerchantLocked() {
        // Issued while the brand was still MERCHANT-scoped. Set explicitly: a
        // new tenant is BRAND-scoped by default, so this case has to put the
        // brand back to where it would have been before the switch.
        merchantScoped();
        Dtos.VoucherResponse v = issueAt(chickenInn);
        assertThat(v.redeemScope()).isEqualTo("MERCHANT");

        // ...and switching the brand on afterwards must not widen it. This is
        // the half that makes switching BACK safe: a voucher keeps the terms it
        // was sold with, and the message its holder was sent stays true.
        brandScoped();

        assertThatThrownBy(() -> redeemAt(pizzaInn, v.code(), "20.00"))
                .isInstanceOf(LoyaltyException.class)
                .hasMessageContaining("can't be redeemed at this shop");

        // and it still spends where it was issued
        assertThat(redeemAt(chickenInn, v.code(), "20.00").value()).isEqualByComparingTo("20.00");
    }

    @Test
    void aMerchantOnboardedAfterIssueAcceptsIt() {
        // The membership is resolved at REDEEM, never stamped: Bakers Inn did
        // not exist when this voucher was issued and accepts it anyway. A
        // design that froze the allow-list would fail only here.
        brandScoped();
        Dtos.VoucherResponse v = issueAt(chickenInn);

        UUID bakersInn = merchant("Bakers Inn Test");

        assertThat(redeemAt(bakersInn, v.code(), "15.00").value()).isEqualByComparingTo("15.00");
    }

    @Test
    void anExcludedMerchantIsRefused() {
        brandScoped();
        // The issuer's own opt-out, stamped at issue from its rule.
        jdbc.update("INSERT INTO loyalty_rules (id, tenant_id, merchant_id, transaction_type, "
                        + "points_per_unit, multiplier, active, voucher_excluded_merchant_ids) "
                        + "VALUES (?, ?, ?, 'PURCHASE', 1, 1, true, ?)",
                UUID.randomUUID(), tenantId, chickenInn, pizzaInn.toString());

        Dtos.VoucherResponse v = issueAt(chickenInn);

        assertThat(voucherRepository.findById(v.id()).orElseThrow().getExcludedMerchantIds())
                .as("stamped, so editing the rule later never narrows this voucher")
                .containsExactly(pizzaInn);

        assertThatThrownBy(() -> redeemAt(pizzaInn, v.code(), "20.00"))
                .isInstanceOf(LoyaltyException.class)
                .hasMessageContaining("can't be redeemed at this shop");

        // ...while the rest of the brand still takes it
        UUID bakersInn = merchant("Bakers Inn Excl Test");
        assertThat(redeemAt(bakersInn, v.code(), "10.00").value()).isEqualByComparingTo("10.00");
    }

    @Test
    void anEscrowMerchantNeitherIssuesNorAcceptsABrandVoucher() {
        brandScoped();

        // A partner's storefront in the same brand.
        UUID partnerMerchant = merchant("Partner Escrow Test");
        jdbc.update("UPDATE merchants SET escrow_mode = true WHERE id = ?", partnerMerchant);

        // ACCEPTING: a brand voucher discharged here would owe value from
        // holding that no funding leg paid in (V70 LEDGER_MISMATCH).
        Dtos.VoucherResponse v = issueAt(chickenInn);
        assertThat(v.redeemScope()).isEqualTo("BRAND");

        assertThatThrownBy(() -> redeemAt(partnerMerchant, v.code(), "20.00"))
                .isInstanceOf(LoyaltyException.class)
                .hasMessageContaining("can't be redeemed at this shop");

        // ISSUING: an escrow merchant's vouchers are the partner's to fund and
        // settle, so the ordinary issue path refuses it outright — the scope
        // question never arises.
        assertThatThrownBy(() -> issueAt(partnerMerchant))
                .isInstanceOf(LoyaltyException.class);
    }

    @Test
    void theTenantSwitchIsIdempotentAndReadable() {
        brandScoped();
        brandScoped();
        assertThat(tenantRepository.findById(tenantId).orElseThrow().getVoucherRedeemScope())
                .isEqualTo(VoucherRedeemScope.BRAND);

        // ...and back again, which narrows nothing already issued (above).
        Dtos.TenantResponse back = tenantService.setVoucherRedeemScope(tenantId, VoucherRedeemScope.MERCHANT);
        assertThat(back.voucherRedeemScope()).isEqualTo("MERCHANT");
        assertThat(issueAt(chickenInn).redeemScope()).isEqualTo("MERCHANT");
    }

    @Test
    void v72LeftEveryExistingTenantMerchantScopedAndNewOnesBrandScoped() {
        // The migration's default split, which is what makes the rollout a
        // no-op: nothing in circulation changed reach when V72 shipped, and a
        // brand onboarded afterwards gets the behaviour it expects without
        // anyone remembering a switch.
        List<String> seeded = jdbc.queryForList(
                "SELECT voucher_redeem_scope FROM tenants WHERE id = ?", String.class, tenantId);
        assertThat(seeded).containsExactly("BRAND");   // created by this test, post-migration default

        // A row inserted the way the previous image would have, with no scope
        // named, still takes the column default rather than a null.
        UUID legacy = UUID.randomUUID();
        jdbc.update("INSERT INTO tenants (id, code, name, status) VALUES (?, ?, ?, 'ACTIVE')",
                legacy, "legacy-" + System.nanoTime(), "Legacy Brand");
        assertThat(jdbc.queryForObject(
                "SELECT voucher_redeem_scope FROM tenants WHERE id = ?", String.class, legacy))
                .isEqualTo("BRAND");

        // And a voucher written the way the PREVIOUS image wrote one — without
        // naming the column at all — takes MERCHANT, which is the truth for
        // every voucher predating V72: merchant-only is what its holder was
        // told. Asserting "no nulls" instead would be vacuous, since the column
        // is NOT NULL; this inserts the legacy shape and reads the default back.
        UUID legacyVoucher = UUID.randomUUID();
        jdbc.update("INSERT INTO vouchers (id, tenant_id, merchant_id, code, signature, status, "
                        + "uses_remaining, face_value, currency, issued_at) "
                        + "VALUES (?, ?, ?, ?, 'sig', 'ISSUED', 1, 10.0000, 'USD', now())",
                legacyVoucher, tenantId, chickenInn, "LEGACY" + System.nanoTime());
        assertThat(jdbc.queryForObject(
                "SELECT redeem_scope FROM vouchers WHERE id = ?", String.class, legacyVoucher))
                .isEqualTo("MERCHANT");
    }
}

package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.VoucherPartner;
import com.innbucks.loyaltyservice.entity.VoucherPartnerMerchant;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The decisions {@link AccessPolicy} holds, one rule at a time (2026-12-09).
 * Every one of them was moved here unchanged from where it lived, so these
 * pin the rules themselves; the existing feature tests pin that every endpoint
 * still answers as before.
 */
class AccessPolicyTest {

    private static final String PHONE = "+263771234567";
    private static final String OTHER = "+263779999999";
    private static final UUID ORG = UUID.randomUUID();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    // ---------------------------------------------------------------- merchants

    @Test
    void actsOnMerchant_superAdminAny_pinOnlyItsOwn_orgOnlyItsOwn_unownedSuperAdminOnly() {
        Merchant owned = merchant(ORG);
        Merchant other = merchant(UUID.randomUUID());
        Merchant unowned = merchant(null);

        as(details(null, null, null, null), "ROLE_SUPER_ADMIN");
        AccessPolicy.requireActsOnMerchant(unowned);

        as(details(owned.getId(), null, null, null), "ROLE_SHOP_ADMIN");
        AccessPolicy.requireActsOnMerchant(owned);
        assertRefused(() -> AccessPolicy.requireActsOnMerchant(other), "NOT_MERCHANT_OWNER");

        as(details(null, null, null, ORG), "ROLE_MERCHANT_ADMIN");
        AccessPolicy.requireActsOnMerchant(owned);
        assertRefused(() -> AccessPolicy.requireActsOnMerchant(other), "NOT_MERCHANT_OWNER");
        assertRefused(() -> AccessPolicy.requireActsOnMerchant(unowned), "NOT_MERCHANT_OWNER");

        // A TENANT_ADMIN acts on no merchant through this rule (shops and rules
        // use actsOnEveryMerchantOfTheTenant instead).
        as(details(null, null, null, null), "ROLE_TENANT_ADMIN");
        assertRefused(() -> AccessPolicy.requireActsOnMerchant(owned), "NOT_MERCHANT_OWNER");
    }

    @Test
    void aMerchantPin_winsOverTheOrganization() {
        Merchant owned = merchant(ORG);
        as(details(UUID.randomUUID(), null, null, ORG), "ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN");
        assertRefused(() -> AccessPolicy.requireActsOnMerchant(owned), "NOT_MERCHANT_OWNER");
    }

    @Test
    void aNewMerchantsOrganization_superAdminNamesAny_othersTheirOwn() {
        UUID named = UUID.randomUUID();
        as(details(null, null, null, null), "ROLE_SUPER_ADMIN");
        assertThat(AccessPolicy.organizationForNewMerchant(named)).isEqualTo(named);
        assertThat(AccessPolicy.organizationForNewMerchant(null)).isNull();

        as(details(null, null, null, ORG), "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.organizationForNewMerchant(null)).isEqualTo(ORG);
        assertThat(AccessPolicy.organizationForNewMerchant(ORG)).isEqualTo(ORG);
        assertRefused(() -> AccessPolicy.organizationForNewMerchant(named), "ORGANIZATION_NOT_PERMITTED");

        as(details(null, null, null, null), "ROLE_MERCHANT_ADMIN");
        assertRefused(() -> AccessPolicy.organizationForNewMerchant(null), "ORGANIZATION_SCOPE_MISSING");
    }

    @Test
    void shopPin_admitsItsShop_refusesAnother_andHandsAnUnpinnedCallerToTheMerchant() {
        Shop mine = shop();
        Shop theirs = shop();
        as(details(null, mine.getId(), null, null), "ROLE_SHOP_USER");
        assertThat(AccessPolicy.shopPinAdmits(mine)).isTrue();
        assertRefused(() -> AccessPolicy.shopPinAdmits(theirs), "NOT_SHOP_MEMBER");

        as(details(null, null, null, ORG), "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.shopPinAdmits(theirs)).isFalse();

        as(details(null, UUID.randomUUID(), null, null), "ROLE_SUPER_ADMIN");
        assertThat(AccessPolicy.shopPinAdmits(theirs)).isTrue();
    }

    @Test
    void reads_everyMerchantForTenantAndPlatformRoles_andTheReaderOnAGetOnly() {
        Merchant other = merchant(UUID.randomUUID());
        for (String role : List.of("ROLE_SUPER_ADMIN", "ROLE_TENANT_ADMIN", "ROLE_PLATFORM_ADMIN")) {
            as(details(null, null, null, null), role);
            assertThat(AccessPolicy.readsEveryMerchant()).as(role).isTrue();
            assertThat(AccessPolicy.mayReadMerchant(other)).as(role).isTrue();
        }
        as(details(null, null, null, ORG), "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.readsEveryMerchant()).isFalse();
        assertThat(AccessPolicy.mayReadMerchant(merchant(ORG))).isTrue();
        assertThat(AccessPolicy.mayReadMerchant(other)).isFalse();

        as(details(null, null, null, null), ReportsPermissions.READ);
        request("GET");
        assertThat(AccessPolicy.readsEveryMerchant()).isTrue();
        assertThat(AccessPolicy.readsAnyMerchantOnThisRequest()).isTrue();
        assertThat(AccessPolicy.namesAnyShop()).isTrue();
        request("POST");
        assertThat(AccessPolicy.readsEveryMerchant()).isFalse();
        assertThat(AccessPolicy.readsAnyMerchantOnThisRequest()).isFalse();
        assertThat(AccessPolicy.namesAnyShop()).isFalse();
    }

    @Test
    void tenantLevelRoles_andTheTenantStandard() {
        as(details(null, null, null, ORG), "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.actsOnEveryMerchantOfTheTenant()).isFalse();
        assertThat(AccessPolicy.writesTenantStandard()).isTrue();
        as(details(UUID.randomUUID(), null, null, null), "ROLE_SHOP_ADMIN");
        assertThat(AccessPolicy.writesTenantStandard()).isFalse();
        for (String role : List.of("ROLE_SUPER_ADMIN", "ROLE_TENANT_ADMIN", "ROLE_PLATFORM_ADMIN")) {
            as(details(null, null, null, null), role);
            assertThat(AccessPolicy.actsOnEveryMerchantOfTheTenant()).as(role).isTrue();
            assertThat(AccessPolicy.writesTenantStandard()).as(role).isTrue();
        }
    }

    @Test
    void pins_areTheTokensClaims_butSuperAdminIsNeverPinned() {
        UUID merchant = UUID.randomUUID();
        UUID shop = UUID.randomUUID();
        as(details(merchant, shop, null, null), "ROLE_SHOP_USER");
        assertThat(AccessPolicy.merchantPin()).isEqualTo(merchant);
        assertThat(AccessPolicy.shopPin()).isEqualTo(shop);
        as(details(merchant, shop, null, null), "ROLE_SUPER_ADMIN");
        assertThat(AccessPolicy.merchantPin()).isNull();
        assertThat(AccessPolicy.shopPin()).isNull();
    }

    // ------------------------------------------------------------ phones, wallets

    @Test
    void onlyAPlainCustomerOwnsAPhone() {
        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        assertThat(AccessPolicy.ownedPhone()).isEqualTo(PHONE);
        assertThat(AccessPolicy.ownsPhone(PHONE)).isTrue();
        assertThat(AccessPolicy.ownsPhone(OTHER)).isFalse();
        assertThat(AccessPolicy.burnIsMerchantPinned()).isFalse();

        as(details(null, null, PHONE, null), "ROLE_SHOP_ADMIN");
        assertThat(AccessPolicy.ownedPhone()).isNull();
        assertThat(AccessPolicy.ownsPhone(PHONE)).isFalse();
        assertThat(AccessPolicy.burnIsMerchantPinned()).isTrue();
    }

    @Test
    void walletOwnership_strictHasNoBypass_onBehalfAdmitsTheThreeAdmins() {
        LoyaltyUser mine = user(PHONE);
        LoyaltyUser theirs = user(OTHER);

        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        AccessPolicy.requireOwnsWallet(mine);
        AccessPolicy.requireOwnsWalletOrIsAdmin(mine);
        assertRefused(() -> AccessPolicy.requireOwnsWallet(theirs), "NOT_WALLET_OWNER");
        assertRefused(() -> AccessPolicy.requireOwnsWalletOrIsAdmin(theirs), "NOT_WALLET_OWNER");

        for (String role : List.of("ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN")) {
            as(details(null, null, OTHER, null), role);
            AccessPolicy.requireOwnsWalletOrIsAdmin(theirs);
            assertRefused(() -> AccessPolicy.requireOwnsWallet(theirs), "NOT_WALLET_OWNER");
        }
        as(details(null, null, OTHER, null), "ROLE_SHOP_USER");
        assertRefused(() -> AccessPolicy.requireOwnsWalletOrIsAdmin(theirs), "NOT_WALLET_OWNER");
    }

    @Test
    void redeemForPhone_theOwnerOrTheFourStaffRoles() {
        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        AccessPolicy.requireMayRedeemForPhone(PHONE);
        assertRefused(() -> AccessPolicy.requireMayRedeemForPhone(OTHER), "NOT_WALLET_OWNER");
        for (String role : List.of("ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER")) {
            as(details(null, null, null, null), role);
            AccessPolicy.requireMayRedeemForPhone(OTHER);
        }
        as(details(null, null, OTHER, null), "ROLE_GATE_SCANNER");
        assertRefused(() -> AccessPolicy.requireMayRedeemForPhone(OTHER), "NOT_WALLET_OWNER");
    }

    @Test
    void phoneVoucherAccess_ownerAndAdminsWithCodes_cashierWithout_restRefused() {
        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        assertThat(AccessPolicy.phoneVoucherAccess(PHONE)).isEqualTo(AccessPolicy.PhoneVoucherAccess.WITH_CODES);
        assertRefused(() -> AccessPolicy.phoneVoucherAccess(OTHER), "NOT_PHONE_OWNER");
        as(details(null, null, null, null), "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.phoneVoucherAccess(OTHER)).isEqualTo(AccessPolicy.PhoneVoucherAccess.WITH_CODES);
        // A cashier's typed account phone unlocks nothing (FC-77).
        as(details(null, null, OTHER, null), "ROLE_SHOP_USER");
        assertThat(AccessPolicy.phoneVoucherAccess(OTHER)).isEqualTo(AccessPolicy.PhoneVoucherAccess.WITHOUT_CODES);
    }

    // ------------------------------------------------------------------ vouchers

    @Test
    void viewMark_holderFirst_thenSuperAdmin_thenOwnMerchantStaff_partnerNever() {
        UUID merchant = UUID.randomUUID();
        AtomicInteger holderReads = new AtomicInteger();

        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        assertThat(AccessPolicy.mayMarkVoucherViewed(() -> { holderReads.incrementAndGet(); return PHONE; },
                null, merchant, m -> false)).isTrue();
        assertRefused(() -> AccessPolicy.mayMarkVoucherViewed(() -> OTHER, null, merchant, m -> true),
                "NOT_VOUCHER_OWNER");

        // Staff: the holder is never resolved (no proven phone).
        as(details(merchant, null, PHONE, null), "ROLE_SHOP_USER");
        int before = holderReads.get();
        assertThat(AccessPolicy.mayMarkVoucherViewed(() -> { holderReads.incrementAndGet(); return PHONE; },
                null, merchant, merchant::equals)).isTrue();
        assertThat(holderReads.get()).isEqualTo(before);
        assertThat(AccessPolicy.mayMarkVoucherViewed(() -> PHONE, null, UUID.randomUUID(), merchant::equals))
                .isFalse();
        assertThat(AccessPolicy.mayMarkVoucherViewed(() -> PHONE, UUID.randomUUID(), merchant, m -> true))
                .as("a partner voucher: not even its own merchant's staff").isFalse();
        assertThat(AccessPolicy.mayMarkVoucherViewed(() -> PHONE, null, null, m -> true)).isFalse();

        as(details(null, null, null, null), "ROLE_SUPER_ADMIN");
        assertThat(AccessPolicy.mayMarkVoucherViewed(() -> null, UUID.randomUUID(), null, m -> false)).isTrue();
    }

    @Test
    void voucherTransfer_holderIsNotStaff_adminsArePinned_shopUserNever() {
        UUID merchant = UUID.randomUUID();
        List<UUID> pinned = new ArrayList<>();

        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        assertThat(AccessPolicy.voucherTransferIsByStaff(() -> PHONE, merchant, pinned::add)).isFalse();
        assertRefused(() -> AccessPolicy.voucherTransferIsByStaff(() -> OTHER, merchant, pinned::add),
                "NOT_VOUCHER_OWNER");

        as(details(null, null, null, ORG), "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.voucherTransferIsByStaff(() -> OTHER, merchant, pinned::add)).isTrue();
        assertThat(pinned).containsExactly(merchant);
        assertRefused(() -> AccessPolicy.voucherTransferIsByStaff(() -> OTHER, null, pinned::add),
                "NOT_MERCHANT_OWNER");

        as(details(null, null, null, null), "ROLE_SUPER_ADMIN");
        assertThat(AccessPolicy.voucherTransferIsByStaff(() -> OTHER, null, pinned::add)).isTrue();

        as(details(merchant, null, null, null), "ROLE_SHOP_USER");
        assertRefused(() -> AccessPolicy.voucherTransferIsByStaff(() -> OTHER, merchant, pinned::add),
                "NOT_VOUCHER_OWNER");
    }

    @Test
    void customerRedeem_onlyTheHoldersOwn_aHolderlessVoucherIsNobodys() {
        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        boolean staff = AccessPolicy.redeemsVoucherAsStaff();
        assertThat(staff).isFalse();
        assertThat(AccessPolicy.customerRedeemsAnotherHoldersVoucher(staff, () -> PHONE)).isFalse();
        assertThat(AccessPolicy.customerRedeemsAnotherHoldersVoucher(staff, () -> OTHER)).isTrue();
        assertThat(AccessPolicy.customerRedeemsAnotherHoldersVoucher(staff, () -> null)).isTrue();

        // A customer that is also staff redeems as staff: the till path.
        as(details(null, null, PHONE, null), "ROLE_CUSTOMER", "ROLE_SHOP_USER");
        staff = AccessPolicy.redeemsVoucherAsStaff();
        assertThat(staff).isTrue();
        assertThat(AccessPolicy.customerRedeemsAnotherHoldersVoucher(staff, () -> OTHER)).isFalse();
    }

    // ------------------------------------------------------------ orders, fees

    @Test
    void purchaseOrders_shopStaffOnly_andTheOutletPin() {
        UUID shop = UUID.randomUUID();
        as(details(UUID.randomUUID(), shop, null, null), "ROLE_SHOP_USER");
        assertThat(AccessPolicy.isShopStaffOnly()).isTrue();
        assertThat(AccessPolicy.orderIsOutsideCallersShop(shop)).isFalse();
        assertThat(AccessPolicy.orderIsOutsideCallersShop(UUID.randomUUID())).isTrue();
        assertThat(AccessPolicy.orderIsOutsideCallersShop(null)).as("an order with no shop").isFalse();

        as(details(null, shop, null, ORG), "ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.isShopStaffOnly()).isFalse();
        as(details(null, shop, null, null), "ROLE_SUPER_ADMIN");
        assertThat(AccessPolicy.orderIsOutsideCallersShop(UUID.randomUUID())).isFalse();
    }

    @Test
    void fees_superAdminOrTheManagePermission_authorsAlsoToTheReader() {
        as(details(null, null, null, ORG), "ROLE_MERCHANT_ADMIN");
        assertThat(AccessPolicy.maySetFees()).isFalse();
        assertThat(AccessPolicy.seesFeeAuthors()).isFalse();
        as(details(null, null, null, null), FeesPermissions.MANAGE);
        assertThat(AccessPolicy.maySetFees()).isTrue();
        as(details(null, null, null, null), ReportsPermissions.READ);
        assertThat(AccessPolicy.maySetFees()).isFalse();
        assertThat(AccessPolicy.seesFeeAuthors()).isTrue();
    }

    // -------------------------------------------------------------- fraud holds

    @Test
    void fraudHold_superAdminUnbound_supportSupervisorsBound_nobodyElse() {
        // SUPER_ADMIN holds every support code through its wildcard and is still SUPER_ADMIN here.
        as(details(null, null, null, null), "ROLE_SUPER_ADMIN", SupportPermissions.SUPERVISE);
        assertThat(AccessPolicy.fraudHoldLifter()).isEqualTo(AccessPolicy.FraudHoldLifter.SUPER_ADMIN);
        as(details(null, null, null, null), "ROLE_CALL_CENTER_SUPERVISOR", SupportPermissions.READ,
                SupportPermissions.MANAGE, SupportPermissions.SUPERVISE);
        assertThat(AccessPolicy.fraudHoldLifter()).isEqualTo(AccessPolicy.FraudHoldLifter.SUPPORT);

        // Owner decision 2026-12-09: merchants no longer lift a fraud hold.
        for (String[] refused : List.of(
                new String[] {"ROLE_MERCHANT_ADMIN"},
                new String[] {"ROLE_SHOP_ADMIN"},
                new String[] {"ROLE_SHOP_USER"},
                new String[] {"ROLE_CUSTOMER"},
                new String[] {"ROLE_TENANT_ADMIN"},
                new String[] {"ROLE_CALL_CENTER_AGENT", SupportPermissions.READ, SupportPermissions.MANAGE},
                new String[] {ReportsPermissions.READ})) {
            as(details(UUID.randomUUID(), null, PHONE, ORG), refused);
            assertThatThrownBy(AccessPolicy::fraudHoldLifter)
                    .as(String.join(",", refused))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
    }

    // -------------------------------------------------------- support, partners

    @Test
    void aSupportLookup_isTheAgentsOwnLiveOne_orTheSame404() {
        assertThat(AccessPolicy.requireOwnLiveSupportLookup(() -> Optional.of("lookup"))).isEqualTo("lookup");
        assertThatThrownBy(() -> AccessPolicy.requireOwnLiveSupportLookup(Optional::empty))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("lookup_not_found");
                    assertThat(e.getMessage())
                            .isEqualTo("This lookup has expired or does not exist. Look the customer up again.");
                });
    }

    @Test
    void aPartner_actsThroughItsOwnActiveLinks_andSeesOnlyItsOwnRows() {
        VoucherPartnerMerchant link = new VoucherPartnerMerchant();
        link.setStatus(VoucherPartner.Status.ACTIVE);
        AccessPolicy.requireActivePartnerLink(link);
        link.setStatus(VoucherPartner.Status.SUSPENDED);
        assertRefused(() -> AccessPolicy.requireActivePartnerLink(link), "MERCHANT_NOT_PERMITTED");
        assertRefused(() -> AccessPolicy.requireActivePartnerLink(null), "MERCHANT_NOT_PERMITTED");

        UUID partner = UUID.randomUUID();
        assertThat(AccessPolicy.partnerOwns(partner, partner)).isTrue();
        assertThat(AccessPolicy.partnerOwns(partner, UUID.randomUUID())).isFalse();
        assertThat(AccessPolicy.partnerOwns(partner, null)).isFalse();
    }

    // ------------------------------------------------------------- redactions

    @Test
    void codes_theReaderNeverSeesOne_superAdminSeesEvery_partnerCodesTheHolders() {
        as(details(null, null, null, null), ReportsPermissions.READ);
        assertThat(AccessPolicy.codesWithheldFromReader()).isTrue();
        as(details(null, null, null, null), "ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        assertThat(AccessPolicy.codesWithheldFromReader()).isFalse();
        assertThat(AccessPolicy.seesEveryVoucherCode()).isTrue();
        assertThat(AccessPolicy.partnerCodeWithheld(UUID.randomUUID(), OTHER)).isFalse();

        as(details(null, null, PHONE, null), "ROLE_CUSTOMER");
        assertThat(AccessPolicy.seesEveryCodeOnPhone(PHONE)).isTrue();
        assertThat(AccessPolicy.partnerCodeWithheld(UUID.randomUUID(), PHONE)).isFalse();
        assertThat(AccessPolicy.partnerCodeWithheld(UUID.randomUUID(), OTHER)).isTrue();
        assertThat(AccessPolicy.partnerCodeWithheld(null, OTHER)).as("an ordinary voucher").isFalse();

        UUID merchant = UUID.randomUUID();
        assertThat(AccessPolicy.partnerLast4Shown(Set.of(merchant), merchant)).isTrue();
        assertThat(AccessPolicy.partnerLast4Shown(null, merchant)).as("every-merchant readers").isFalse();
        assertThat(AccessPolicy.partnerLast4Shown(Set.of(merchant), UUID.randomUUID())).isFalse();
    }

    // ------------------------------------------------------------------ helpers

    private static void assertRefused(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LoyaltyException.class,
                e -> assertThat(e.getCode()).isEqualTo(code));
    }

    private static CallerDetails details(UUID merchantId, UUID shopId, String phone, UUID organizationId) {
        return new CallerDetails(merchantId, shopId, phone, UUID.randomUUID(), organizationId);
    }

    private static void as(CallerDetails details, String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(details);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void request(String method) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(method, "/x")));
    }

    private static Merchant merchant(UUID organizationId) {
        Merchant m = new Merchant();
        m.setId(UUID.randomUUID());
        m.setOrganizationId(organizationId);
        return m;
    }

    private static Shop shop() {
        Shop s = new Shop();
        s.setId(UUID.randomUUID());
        return s;
    }

    private static LoyaltyUser user(String phone) {
        LoyaltyUser u = new LoyaltyUser();
        u.setPhoneNumber(phone);
        return u;
    }
}

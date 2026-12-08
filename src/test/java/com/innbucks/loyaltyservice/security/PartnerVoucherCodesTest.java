package com.innbucks.loyaltyservice.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who may read a PARTNER voucher's code (FC-79, owner decision 2026-12-08:
 * "hide them, show the last 4"): SUPER_ADMIN, and the holder on their own
 * customer session. Everyone else, the escrow merchant's own admins included,
 * has it withheld. Of those, only the escrow merchant's own staff get the last
 * 4 (FC-79 follow-up, 2026-12-08). An ordinary voucher is never affected.
 */
class PartnerVoucherCodesTest {

    private static final UUID PARTNER = UUID.randomUUID();
    private static final String HOLDER = "+263771234567";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anOrdinaryVoucher_isNeverWithheldHere_whoeverAsks() {
        for (String role : new String[] {"ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN",
                "ROLE_SHOP_USER", "ROLE_CUSTOMER", ReportsPermissions.READ}) {
            as("+263770000000", role);
            assertThat(PartnerVoucherCodes.withheld(null, HOLDER)).as(role).isFalse();
        }
        SecurityContextHolder.clearContext();
        assertThat(PartnerVoucherCodes.withheld(null, HOLDER)).isFalse();
    }

    @Test
    void superAdmin_seesAPartnerVouchersCode() {
        as(null, "ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).isFalse();
    }

    @Test
    void theHolder_onTheirOwnCustomerSession_seesIt() {
        as(HOLDER, "ROLE_CUSTOMER", "SERVICE_LOYALTY", "TIER_1");
        assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).isFalse();
        // A holder phone stored as typed (an assignee given with an account id).
        assertThat(PartnerVoucherCodes.withheld(PARTNER, "0771234567")).isFalse();
        assertThat(PartnerVoucherCodes.withheld(PARTNER, "263771234567")).isFalse();
    }

    @Test
    void everyoneElse_getsItWithheld_theEscrowMerchantsOwnAdminsIncluded() {
        for (String role : new String[] {"ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER",
                "ROLE_TENANT_ADMIN", "ROLE_PLATFORM_ADMIN", "ROLE_PRODUCT_OFFICER"}) {
            as(null, role);
            assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).as(role).isTrue();
        }
        as(null, "ROLE_PRODUCT_OFFICER", ReportsPermissions.READ);
        assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).as("read-only reports").isTrue();
        SecurityContextHolder.clearContext();
        assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).as("no caller (a job)").isTrue();
    }

    @Test
    void aCustomerWhoIsNotTheHolder_getsItWithheld() {
        as("+263779999999", "ROLE_CUSTOMER");
        assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).isTrue();
        as(HOLDER, "ROLE_CUSTOMER");
        assertThat(PartnerVoucherCodes.withheld(PARTNER, null)).as("no holder").isTrue();
        assertThat(PartnerVoucherCodes.withheld(PARTNER, " ")).as("blank holder").isTrue();
    }

    @Test
    void aStaffTokenCarryingTheHoldersPhone_unlocksNothing() {
        // A staff phone is typed in by whoever made the account (FC-77): no proof.
        for (String role : new String[] {"ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER"}) {
            as(HOLDER, role);
            assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).as(role).isTrue();
        }
        as(HOLDER, "ROLE_CUSTOMER", "ROLE_SHOP_USER");
        assertThat(PartnerVoucherCodes.withheld(PARTNER, HOLDER)).as("customer + staff").isTrue();
    }

    @Test
    void last4_isTheCodesLastFourCharacters_andNeverTheWholeOfAShortOne() {
        assertThat(PartnerVoucherCodes.last4("4829137605128368")).isEqualTo("8368");
        assertThat(PartnerVoucherCodes.last4("AB12CD34EF56")).isEqualTo("EF56");
        assertThat(PartnerVoucherCodes.last4("0000000000000053")).isEqualTo("0053");
        assertThat(PartnerVoucherCodes.last4("1234")).isNull();
        assertThat(PartnerVoucherCodes.last4("")).isNull();
        assertThat(PartnerVoucherCodes.last4(null)).isNull();
    }

    @Test
    void last4Shown_onlyToACallerWhoseReadableMerchantsHoldTheVouchersMerchant() {
        UUID escrow = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertThat(PartnerVoucherCodes.last4Shown(Set.of(escrow), escrow)).as("its own staff").isTrue();
        assertThat(PartnerVoucherCodes.last4Shown(Set.of(other, escrow), escrow)).as("an org of several").isTrue();
        assertThat(PartnerVoucherCodes.last4Shown(Set.of(other), escrow)).as("another merchant").isFalse();
        assertThat(PartnerVoucherCodes.last4Shown(Set.of(), escrow)).as("nothing readable").isFalse();
        // null = every merchant (TENANT_ADMIN, PLATFORM_ADMIN, read-only access): nobody's own staff.
        assertThat(PartnerVoucherCodes.last4Shown(null, escrow)).as("the whole tenant").isFalse();
        assertThat(PartnerVoucherCodes.last4Shown(Set.of(escrow), null)).as("no merchant on the row").isFalse();
    }

    private static void as(String phone, String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(null, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

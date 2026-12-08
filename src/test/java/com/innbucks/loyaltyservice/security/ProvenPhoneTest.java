package com.innbucks.loyaltyservice.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-77: which tokens PROVE the phone they carry. Only a plain customer's
 * ({@code {ROLE_CUSTOMER}}, whatever SERVICE_ / TIER_ / VERIFIED / permission
 * authorities ride along). A staff or business account's phone was typed in by
 * whoever created it, and a gate scanner's session may only scan, so their
 * phone is a claim, never an owner.
 */
class ProvenPhoneTest {

    private static final String PHONE = "+263771234567";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aPlainCustomer_provesTheirPhone() {
        as(PHONE, "ROLE_CUSTOMER");
        assertThat(CallerDetails.currentProvenPhone()).isEqualTo(PHONE);
    }

    @Test
    void aPlainCustomer_withTokenDescribingAuthorities_stillProvesIt() {
        // What JwtFilter adds beside the role: the services claim, the tier, the
        // verified flag and permission codes. They describe the token, not a role.
        as(PHONE, "ROLE_CUSTOMER", "SERVICE_LOYALTY", "SERVICE_LOYALTY-OTP", "TIER_1", "TIER_2",
                "VERIFIED", "loyalty-support:read");
        assertThat(CallerDetails.currentProvenPhone()).isEqualTo(PHONE);
    }

    @Test
    void staffBusinessAndGateTokens_proveNoPhone_whateverTheyCarry() {
        for (String role : new String[] {"ROLE_SHOP_USER", "ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN",
                "ROLE_SUPER_ADMIN", "ROLE_GATE_SCANNER", "ROLE_EVENT_ORGANIZER", "ROLE_SALES_AGENT",
                "ROLE_TENANT_ADMIN", "ROLE_SOMETHING_INVENTED_LATER"}) {
            as(PHONE, role);
            assertThat(CallerDetails.currentProvenPhone()).as(role).isNull();
            assertThat(CallerDetails.currentUnprovenPhoneClaim()).as(role).isEqualTo(PHONE);
        }
    }

    @Test
    void aCustomerWearingAnyOtherRole_provesNoPhone() {
        // A mixed token is staff (the TenantContext rule), so it cannot borrow a
        // customer's ownership either.
        for (String role : new String[] {"ROLE_SHOP_USER", "ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN",
                "ROLE_GATE_SCANNER", "ROLE_SALES_AGENT", "ROLE_EVENT_ORGANIZER"}) {
            as(PHONE, "ROLE_CUSTOMER", role);
            assertThat(CallerDetails.currentProvenPhone()).as("CUSTOMER + " + role).isNull();
        }
    }

    @Test
    void noRoleAtAll_provesNothing() {
        // A roles-empty token without the loyalty scope marker gets no ROLE_CUSTOMER
        // from JwtFilter, so it is no customer.
        as(PHONE, "SERVICE_LOYALTY");
        assertThat(CallerDetails.currentProvenPhone()).isNull();
    }

    @Test
    void aBlankPhone_isNoPhone() {
        as("   ", "ROLE_CUSTOMER");
        assertThat(CallerDetails.currentProvenPhone()).isNull();
        as(null, "ROLE_CUSTOMER");
        assertThat(CallerDetails.currentProvenPhone()).isNull();
    }

    @Test
    void noAuthentication_isNoPhone() {
        SecurityContextHolder.clearContext();
        assertThat(CallerDetails.currentProvenPhone()).isNull();
        assertThat(CallerDetails.currentUnprovenPhoneClaim()).isNull();
    }

    @Test
    void anAuthenticationWithoutCallerDetails_isNoPhone() {
        var auth = new UsernamePasswordAuthenticationToken("x@test.local", null,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        assertThat(CallerDetails.currentProvenPhone()).isNull();
        assertThat(CallerDetails.currentUnprovenPhoneClaim()).isNull();
    }

    private static void as(String phone, String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken("caller@test.local", null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

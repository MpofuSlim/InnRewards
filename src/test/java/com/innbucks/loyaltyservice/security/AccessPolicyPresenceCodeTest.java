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
 * {@link AccessPolicy#mayPresentPresenceCode()} (2026-12-09): till staff present
 * a customer's presence code, a customer never does (not even a mixed token is a
 * customer here: it is staff, and staff serve customers), and a role that serves
 * nobody at a till cannot.
 */
class AccessPolicyPresenceCodeTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void tillStaffMayPresentACode() {
        for (String role : new String[] {"ROLE_SHOP_USER", "ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN",
                "ROLE_SUPER_ADMIN"}) {
            as(role);
            assertThat(AccessPolicy.mayPresentPresenceCode()).as(role).isTrue();
        }
    }

    @Test
    void aCustomer_andRolesThatServeNobodyAtATill_mayNot() {
        as("ROLE_CUSTOMER");
        assertThat(AccessPolicy.mayPresentPresenceCode()).isFalse();
        as("ROLE_TENANT_ADMIN");
        assertThat(AccessPolicy.mayPresentPresenceCode()).isFalse();
        as("ROLE_GATE_SCANNER");
        assertThat(AccessPolicy.mayPresentPresenceCode()).isFalse();
        SecurityContextHolder.clearContext();
        assertThat(AccessPolicy.mayPresentPresenceCode()).isFalse();
    }

    @Test
    void aCustomerWhoIsAlsoShopStaff_isStaffHere() {
        as("ROLE_CUSTOMER", "ROLE_SHOP_USER");
        assertThat(AccessPolicy.mayPresentPresenceCode()).isTrue();
    }

    private static void as(String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("caller", null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(null, null, "+263771234567", UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.security.SupportPermissions;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who may lift a fraud hold through {@code POST /loyalty/users/{userId}/unblock}
 * (owner decision, 2026-12-09): SUPER_ADMIN, unbound, in the tenant it names;
 * InnBucks support holding {@code loyalty-support:supervise}, bound to its own
 * live lookup of the customer, with a reason; nobody else. A merchant admin of
 * the tenant used to lift any account's hold.
 *
 * <p>Through the real security chain, filter, tenant context and Postgres. Each
 * refusal checks the account is still BLOCKED, and each lift that the
 * {@code support_activity} row names who lifted it and by what authority.
 */
class FraudHoldUnblockAuthorityTest extends SupportTestBase {

    private static final String FORBIDDEN_MESSAGE = "You don't have permission to do that.";

    private static String path(UUID userId) {
        return "/loyalty/users/" + userId + "/unblock";
    }

    private ResultActions unblock(UUID userId, String token, UUID tenantId, UUID lookupId, String body)
            throws Exception {
        MockHttpServletRequestBuilder req = post(path(userId)).header("Authorization", bearer(token));
        if (tenantId != null) {
            req = req.header("X-Tenant-Id", tenantId.toString());
        }
        if (lookupId != null) {
            req = req.param("lookupId", lookupId.toString());
        }
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(req);
    }

    private LoyaltyUser.Status statusOf(LoyaltyUser u) {
        return loyaltyUserRepository.findById(u.getId()).orElseThrow().getStatus();
    }

    private Map<String, Object> lastUnblockRow(UUID actor) {
        return jdbc.queryForMap("SELECT agent_uuid, subject_id, detail FROM support_activity "
                + "WHERE agent_uuid = ? AND action = 'MEMBERSHIP_UNBLOCKED' ORDER BY created_at DESC LIMIT 1",
                actor.toString());
    }

    private String superAdmin(UUID uuid) {
        // As user-service mints it: the role, and every code through the wildcard.
        return TestJwtFactory.builder("owner-" + uuid.toString().substring(0, 8) + "@innbucks.co.zw")
                .role("SUPER_ADMIN").userId(uuid).permissions(SUPERVISOR_PERMS).sign(jwtSecret);
    }

    // ---------------------------------------------------------------- SUPER_ADMIN

    @Test
    @DisplayName("SUPER_ADMIN lifts a hold in the tenant it names, unbound, and the lift is recorded")
    void superAdmin_liftsUnbound_andIsRecorded() throws Exception {
        String phone = randomPhone();
        UUID tenantId = newTenant("hold-sa");
        LoyaltyUser blocked = newMembership(tenantId, phone, LoyaltyUser.Status.BLOCKED);
        UUID owner = UUID.randomUUID();

        unblock(blocked.getId(), superAdmin(owner), tenantId, null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Fraud hold lifted"))
                .andExpect(jsonPath("$.data.id").value(blocked.getId().toString()))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        assertThat(statusOf(blocked)).isEqualTo(LoyaltyUser.Status.ACTIVE);
        Map<String, Object> row = lastUnblockRow(owner);
        assertThat(row.get("subject_id")).isEqualTo(phone);
        assertThat((String) row.get("detail"))
                .contains("\"userId\":\"" + blocked.getId() + "\"")
                .contains("\"tenantId\":\"" + tenantId + "\"")
                .contains("\"authority\":\"SUPER_ADMIN\"")
                .contains("\"via\":\"admin_endpoint\"")
                .doesNotContain("noteId");
    }

    @Test
    @DisplayName("SUPER_ADMIN's optional reason is kept as a note on the customer")
    void superAdmin_reason_becomesANote() throws Exception {
        String phone = randomPhone();
        UUID tenantId = newTenant("hold-sa-note");
        LoyaltyUser blocked = newMembership(tenantId, phone, LoyaltyUser.Status.BLOCKED);
        UUID owner = UUID.randomUUID();

        unblock(blocked.getId(), superAdmin(owner), tenantId, null,
                "{\"reason\":\"Verified in branch; shared-device false positive\"}")
                .andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT body FROM support_note WHERE subject_id = ?", String.class, phone))
                .contains("shared-device false positive");
        assertThat((String) lastUnblockRow(owner).get("detail")).contains("noteId");
    }

    @Test
    @DisplayName("SUPER_ADMIN still needs the tenant header, and still cannot reach another tenant's account")
    void superAdmin_tenantRulesUnchanged() throws Exception {
        UUID tenantId = newTenant("hold-sa-t1");
        UUID otherTenant = newTenant("hold-sa-t2");
        LoyaltyUser blocked = newMembership(otherTenant, randomPhone(), LoyaltyUser.Status.BLOCKED);
        String token = superAdmin(UUID.randomUUID());

        unblock(blocked.getId(), token, null, null, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_TENANT"));
        unblock(blocked.getId(), token, tenantId, null, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CROSS_TENANT"));
        unblock(UUID.randomUUID(), token, tenantId, null, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("user not found"));
        assertThat(statusOf(blocked)).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    // ------------------------------------------------------------------- merchants

    @Test
    @DisplayName("a MERCHANT_ADMIN member of the tenant is refused 403 and the hold stays (owner decision 2026-12-09)")
    void merchantAdmin_isRefused() throws Exception {
        UUID tenantId = newTenant("hold-ma");
        joinTenant(tenantId, "merchant-admin@test.local");
        LoyaltyUser blocked = newMembership(tenantId, randomPhone(), LoyaltyUser.Status.BLOCKED);

        unblock(blocked.getId(), TestJwtFactory.merchantAdmin("merchant-admin@test.local", jwtSecret),
                tenantId, null, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("403 FORBIDDEN"))
                .andExpect(jsonPath("$.message").value(FORBIDDEN_MESSAGE));
        assertThat(statusOf(blocked)).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("shop staff (SHOP_ADMIN, SHOP_USER) and a customer are refused 403")
    void shopStaffAndCustomers_areRefused() throws Exception {
        UUID tenantId = newTenant("hold-shop");
        LoyaltyUser blocked = newMembership(tenantId, randomPhone(), LoyaltyUser.Status.BLOCKED);
        UUID merchant = newMerchant(tenantId, "Hold Pizza").getId();

        for (String token : List.of(
                TestJwtFactory.shopAdmin("sup@test.local", merchant, UUID.randomUUID(), jwtSecret),
                TestJwtFactory.shopUser("till@test.local", merchant, UUID.randomUUID(), jwtSecret),
                TestJwtFactory.builder("cust@test.local").role("CUSTOMER")
                        .phoneNumber(blocked.getPhoneNumber()).sign(jwtSecret))) {
            unblock(blocked.getId(), token, tenantId, null, null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("403 FORBIDDEN"));
        }
        assertThat(statusOf(blocked)).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    // --------------------------------------------------------------------- support

    @Test
    @DisplayName("a support supervisor lifts a hold of the customer it looked up, with a reason, and it is recorded")
    void supportSupervisor_boundToItsLookup_lifts() throws Exception {
        String phone = randomPhone();
        seedCustomer(phone);
        LoyaltyUser blocked = newMembership(newTenant("hold-sup"), phone, LoyaltyUser.Status.BLOCKED);
        UUID supervisor = UUID.randomUUID();
        String token = supervisorToken(supervisor);
        UUID lookupId = lookup(token, phone);

        // No X-Tenant-Id: support is platform-wide; the membership names its tenant.
        unblock(blocked.getId(), token, null, lookupId, "{\"reason\":\"Customer verified by phone\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(blocked.getId().toString()))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        assertThat(statusOf(blocked)).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(actionsOf(supervisor)).containsExactly("CUSTOMER_LOOKUP", "MEMBERSHIP_UNBLOCKED");
        assertThat((String) lastUnblockRow(supervisor).get("detail"))
                .contains("\"lookupId\":\"" + lookupId + "\"")
                .contains("\"authority\":\"" + SupportPermissions.SUPERVISE + "\"")
                .contains("\"via\":\"admin_endpoint\"")
                .contains("noteId");
        assertThat(jdbc.queryForObject("SELECT body FROM support_note WHERE subject_id = ?", String.class, phone))
                .contains("Customer verified by phone");
    }

    @Test
    @DisplayName("support without a lookup or without a reason is 400, and nothing changes")
    void supportSupervisor_needsALookupAndAReason() throws Exception {
        String phone = randomPhone();
        seedCustomer(phone);
        LoyaltyUser blocked = newMembership(newTenant("hold-sup-400"), phone, LoyaltyUser.Status.BLOCKED);
        UUID supervisor = UUID.randomUUID();
        String token = supervisorToken(supervisor);
        UUID lookupId = lookup(token, phone);

        unblock(blocked.getId(), token, null, null, "{\"reason\":\"x\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("lookup_required"));
        unblock(blocked.getId(), token, null, lookupId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("reason_required"));
        unblock(blocked.getId(), token, null, lookupId, "{\"reason\":\" \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.reason").exists());

        assertThat(statusOf(blocked)).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(actionsOf(supervisor)).containsExactly("CUSTOMER_LOOKUP");
    }

    @Test
    @DisplayName("support cannot aim the lift at another customer's account, or through another agent's lookup")
    void supportSupervisor_isBoundToTheLookedUpCustomer() throws Exception {
        String phone = randomPhone();
        seedCustomer(phone);
        String strangerPhone = randomPhone();
        LoyaltyUser strangers = newMembership(newTenant("hold-stranger"), strangerPhone, LoyaltyUser.Status.BLOCKED);
        String token = supervisorToken(UUID.randomUUID());
        UUID lookupId = lookup(token, phone);

        unblock(strangers.getId(), token, null, lookupId, "{\"reason\":\"x\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("membership_not_found"));

        String colleague = supervisorToken(UUID.randomUUID());
        UUID colleaguesLookup = lookup(colleague, strangerPhone);
        unblock(strangers.getId(), token, null, colleaguesLookup, "{\"reason\":\"x\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("lookup_not_found"));

        assertThat(statusOf(strangers)).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("a support agent without loyalty-support:supervise is refused, as on the support console")
    void supportAgent_withoutSupervise_isRefused() throws Exception {
        String phone = randomPhone();
        seedCustomer(phone);
        LoyaltyUser blocked = newMembership(newTenant("hold-agent"), phone, LoyaltyUser.Status.BLOCKED);
        String token = agentToken(UUID.randomUUID());
        UUID lookupId = lookup(token, phone);

        unblock(blocked.getId(), token, null, lookupId, "{\"reason\":\"x\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("403 FORBIDDEN"))
                .andExpect(jsonPath("$.message").value(FORBIDDEN_MESSAGE));
        assertThat(statusOf(blocked)).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }
}

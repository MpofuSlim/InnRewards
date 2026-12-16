package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.entity.LoyaltyRefreshToken;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.PhoneRegistration;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.repository.LoyaltyRefreshTokenRepository;
import com.innbucks.loyaltyservice.security.SupportPermissions;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A fraud hold is a property of the PHONE (V82, 2026-12-16), end to end: the
 * real security chain, filter, tenant context and Postgres.
 *
 * <p>Placing one (support with {@code loyalty-support:manage}, or SUPER_ADMIN)
 * blocks the phone's ACTIVE memberships in every programme, signs it out of
 * every loyalty session, and stops every spend of the phone anywhere; a
 * membership created while it is held is born BLOCKED; it still receives.
 * Lifting it through any one membership releases them all.
 */
class PhoneHoldFlowTest extends SupportTestBase {

    private static final String SUSPENDED = "Your account is currently suspended. Please contact support.";

    @Autowired private LoyaltyRefreshTokenRepository refreshTokens;
    @Autowired private UserService userService;

    private static String url(UUID lookupId, String tail) {
        return "/loyalty/support/lookups/" + lookupId + tail;
    }

    private static String reasonBody(String reason) {
        return "{\"reason\":\"" + reason + "\"}";
    }

    private ResultActions supportBlock(String token, UUID lookupId, String body) throws Exception {
        return mockMvc.perform(post(url(lookupId, "/block")).header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions adminBlock(String token, UUID userId, UUID tenantId, String body) throws Exception {
        MockHttpServletRequestBuilder req = post("/loyalty/users/" + userId + "/block")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (tenantId != null) {
            req = req.header("X-Tenant-Id", tenantId.toString());
        }
        return mockMvc.perform(req);
    }

    private ResultActions transferPoints(String token, LoyaltyUser from, String toPhone, int points) throws Exception {
        return mockMvc.perform(post("/loyalty/transfer").header("Authorization", bearer(token))
                .header("X-Tenant-Id", from.getTenantId().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromUserId\":\"" + from.getId() + "\",\"toPhone\":\"" + toPhone
                        + "\",\"points\":" + points + "}"));
    }

    /** As user-service mints a Super app session: the CUSTOMER role and a phone it proved. */
    private String customer(String phone) {
        return TestJwtFactory.builder("cust-" + phone.substring(phone.length() - 7) + "@test.local")
                .role("CUSTOMER").phoneNumber(phone).sign(jwtSecret);
    }

    private String superAdmin(UUID uuid) {
        return TestJwtFactory.builder("owner-" + uuid.toString().substring(0, 8) + "@innbucks.co.zw")
                .role("SUPER_ADMIN").userId(uuid).permissions(SUPERVISOR_PERMS).sign(jwtSecret);
    }

    private LoyaltyUser.Status statusOf(LoyaltyUser u) {
        return loyaltyUserRepository.findById(u.getId()).orElseThrow().getStatus();
    }

    private boolean held(String phone) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM phone_holds WHERE phone_number = ?",
                Integer.class, phone) == 1;
    }

    private BigDecimal mainBalance(String phone) {
        return walletRepository.findFirstByPhoneNumberAndType(phone, Wallet.Type.MAIN).orElseThrow().getBalance();
    }

    private void seedChain(String phone) {
        LoyaltyRefreshToken row = new LoyaltyRefreshToken();
        row.setTokenHash(Long.toHexString(ThreadLocalRandom.current().nextLong())
                + UUID.randomUUID().toString().replace("-", ""));
        row.setPhoneNumber(phone);
        row.setChainId(UUID.randomUUID());
        row.setOriginScope("loyalty-otp");
        row.setIssuedAt(Instant.now());
        row.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        refreshTokens.save(row);
    }

    // ----------------------------------------------------------------- placing a hold

    @Test
    @DisplayName("an agent holds the phone: every ACTIVE membership in every programme BLOCKED, PENDING kept, signed out, recorded")
    void anAgentHoldsThePhone_inEveryProgramme() throws Exception {
        String phone = randomPhone();
        Seeded s = seedCustomer(phone);
        LoyaltyUser second = newMembership(newTenant("hold-b"), phone, LoyaltyUser.Status.ACTIVE);
        LoyaltyUser pending = newMembership(newTenant("hold-c"), phone, LoyaltyUser.Status.PENDING);
        seedChain(phone);
        seedChain(phone);
        String otherPhone = randomPhone();
        seedChain(otherPhone);
        UUID agent = UUID.randomUUID();
        String token = agentToken(agent);
        UUID lookupId = lookup(token, phone);

        supportBlock(token, lookupId, reasonBody("Bot guessing voucher codes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Customer's phone put under a fraud hold"))
                .andExpect(jsonPath("$.data.newlyHeld").value(true))
                .andExpect(jsonPath("$.data.membershipsBlocked").value(2))
                .andExpect(jsonPath("$.data.tokensRevoked").value(2))
                .andExpect(jsonPath("$.data.noteId").isNotEmpty());

        assertThat(statusOf(s.membership())).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(statusOf(second)).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(statusOf(pending)).as("a hold never blocks a PENDING membership").isEqualTo(LoyaltyUser.Status.PENDING);

        Map<String, Object> hold = jdbc.queryForMap(
                "SELECT kind, held_by, tenant_id, note FROM phone_holds WHERE phone_number = ?", phone);
        assertThat(hold.get("kind")).isEqualTo("MANUAL");
        assertThat((String) hold.get("held_by")).startsWith("agent-");
        assertThat(hold.get("tenant_id")).isNull();
        assertThat(hold.get("note")).isEqualTo("Bot guessing voucher codes");

        assertThat(refreshTokens.countActiveChains(phone, Instant.now())).isZero();
        assertThat(refreshTokens.countActiveChains(otherPhone, Instant.now())).isEqualTo(1);

        assertThat(actionsOf(agent)).containsExactly("CUSTOMER_LOOKUP", "PHONE_HELD");
        String detail = jdbc.queryForObject("SELECT detail FROM support_activity WHERE agent_uuid = ? "
                + "AND action = 'PHONE_HELD'", String.class, agent.toString());
        assertThat(detail).contains("\"newlyHeld\":true").contains("\"membershipsBlocked\":2")
                .contains("noteId").as("never the typed reason").doesNotContain("guessing");
        assertThat(jdbc.queryForObject("SELECT body FROM support_note WHERE subject_id = ?", String.class, phone))
                .contains("Bot guessing voucher codes");
    }

    @Test
    @DisplayName("holding a phone already held keeps the hold as it was, and is recorded again")
    void holdingAgain_keepsTheHold() throws Exception {
        String phone = randomPhone();
        seedCustomer(phone);
        UUID agent = UUID.randomUUID();
        String token = agentToken(agent);
        UUID lookupId = lookup(token, phone);

        supportBlock(token, lookupId, reasonBody("First report")).andExpect(status().isOk());
        supportBlock(token, lookupId, reasonBody("Second report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.newlyHeld").value(false))
                .andExpect(jsonPath("$.data.membershipsBlocked").value(0));

        assertThat(jdbc.queryForObject("SELECT note FROM phone_holds WHERE phone_number = ?", String.class, phone))
                .as("the first hold's reason stays on the hold").isEqualTo("First report");
        assertThat(actionsOf(agent)).containsExactly("CUSTOMER_LOOKUP", "PHONE_HELD", "PHONE_HELD");
    }

    @Test
    @DisplayName("SUPER_ADMIN holds through the admin endpoint, in the tenant it names, and it is recorded")
    void superAdmin_holdsThroughTheAdminEndpoint() throws Exception {
        String phone = randomPhone();
        Seeded s = seedCustomer(phone);
        LoyaltyUser second = newMembership(newTenant("hold-sa-b"), phone, LoyaltyUser.Status.ACTIVE);
        UUID owner = UUID.randomUUID();

        adminBlock(superAdmin(owner), s.membership().getId(), s.tenantId(), reasonBody("Chargeback ring"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Phone put under a fraud hold"))
                .andExpect(jsonPath("$.data.id").value(s.membership().getId().toString()))
                .andExpect(jsonPath("$.data.status").value("BLOCKED"));

        assertThat(statusOf(second)).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(held(phone)).isTrue();
        String detail = jdbc.queryForObject("SELECT detail FROM support_activity WHERE agent_uuid = ? "
                + "AND action = 'PHONE_HELD'", String.class, owner.toString());
        assertThat(detail)
                .contains("\"userId\":\"" + s.membership().getId() + "\"")
                .contains("\"tenantId\":\"" + s.tenantId() + "\"")
                .contains("\"authority\":\"SUPER_ADMIN\"")
                .contains("\"via\":\"admin_endpoint\"");
        assertThat(jdbc.queryForObject("SELECT body FROM support_note WHERE subject_id = ?", String.class, phone))
                .contains("Chargeback ring");
    }

    @Test
    @DisplayName("the admin endpoint needs SUPER_ADMIN, the tenant header and a reason; refusals change nothing")
    void adminEndpoint_refusals() throws Exception {
        String phone = randomPhone();
        Seeded s = seedCustomer(phone);
        UUID merchant = s.merchantId();
        joinTenant(s.tenantId(), "merchant-admin@test.local");
        String owner = superAdmin(UUID.randomUUID());

        for (String token : List.of(
                TestJwtFactory.merchantAdmin("merchant-admin@test.local", jwtSecret),
                TestJwtFactory.shopAdmin("sup@test.local", merchant, UUID.randomUUID(), jwtSecret),
                customer(phone),
                supervisorToken(UUID.randomUUID()))) {
            adminBlock(token, s.membership().getId(), s.tenantId(), reasonBody("x"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("403 FORBIDDEN"));
        }
        adminBlock(owner, s.membership().getId(), null, reasonBody("x"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_TENANT"));
        adminBlock(owner, s.membership().getId(), s.tenantId(), "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.reason").exists());
        adminBlock(owner, s.membership().getId(), newTenant("hold-elsewhere"), reasonBody("x"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CROSS_TENANT"));

        assertThat(held(phone)).isFalse();
        assertThat(statusOf(s.membership())).isEqualTo(LoyaltyUser.Status.ACTIVE);
    }

    @Test
    @DisplayName("support needs loyalty-support:manage, its own live lookup and a reason")
    void supportEndpoint_refusals() throws Exception {
        String phone = randomPhone();
        seedCustomer(phone);
        String reader = token(UUID.randomUUID(), "SUPPORT_AGENT", List.of(SupportPermissions.READ));
        UUID readersLookup = lookup(reader, phone);

        supportBlock(reader, readersLookup, reasonBody("x"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("403 FORBIDDEN"));
        supportBlock(TestJwtFactory.merchantAdmin("merchant-admin@test.local", jwtSecret), readersLookup,
                reasonBody("x"))
                .andExpect(status().isForbidden());
        supportBlock(customer(phone), readersLookup, reasonBody("x"))
                .andExpect(status().isForbidden());

        String agent = agentToken(UUID.randomUUID());
        supportBlock(agent, readersLookup, reasonBody("x"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("lookup_not_found"));
        supportBlock(agent, lookup(agent, phone), "{\"reason\":\" \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.reason").exists());

        assertThat(held(phone)).isFalse();
    }

    // ------------------------------------------------------------ what a hold stops

    @Test
    @DisplayName("a held phone spends nothing in any programme: points transfer and voucher transfer are USER_BLOCKED")
    void aHeldPhone_spendsNothingAnywhere() throws Exception {
        String phone = randomPhone();
        Seeded s = seedCustomer(phone);
        LoyaltyUser second = newMembership(newTenant("hold-spend"), phone, LoyaltyUser.Status.ACTIVE);
        String agent = agentToken(UUID.randomUUID());
        supportBlock(agent, lookup(agent, phone), reasonBody("Suspected bot")).andExpect(status().isOk());

        String customer = customer(phone);
        transferPoints(customer, second, randomPhone(), 10)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BLOCKED"))
                .andExpect(jsonPath("$.message").value(SUSPENDED));
        mockMvc.perform(post("/loyalty/vouchers/" + s.heldVoucher().getId() + "/transfer")
                        .header("Authorization", bearer(customer))
                        .header("X-Tenant-Id", s.tenantId().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toPhone\":\"" + randomPhone() + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BLOCKED"))
                .andExpect(jsonPath("$.message")
                        .value("This voucher's account is currently suspended. Please contact support."));

        assertThat(mainBalance(phone)).isEqualByComparingTo("1250");
        assertThat(voucherRepository.findById(s.heldVoucher().getId()).orElseThrow().getAssigneePhone())
                .isEqualTo(phone);
    }

    @Test
    @DisplayName("a held phone still receives points; a membership created while it is held is born BLOCKED")
    void aHeldPhone_stillReceives_andANewMembershipIsBornBlocked() throws Exception {
        String phone = randomPhone();
        seedCustomer(phone);
        userService.registerPhone(phone, PhoneRegistration.Source.TICKETING_OTP, null, null, null);
        String agent = agentToken(UUID.randomUUID());
        supportBlock(agent, lookup(agent, phone), reasonBody("Suspected bot")).andExpect(status().isOk());

        UUID otherProgramme = newTenant("hold-recv");
        newMerchant(otherProgramme, "Receiving Cafe");
        String senderPhone = randomPhone();
        LoyaltyUser sender = newMembership(otherProgramme, senderPhone, LoyaltyUser.Status.ACTIVE);
        Wallet senderWallet = new Wallet();
        senderWallet.setPhoneNumber(senderPhone);
        senderWallet.setBalance(new BigDecimal("500.0000"));
        walletRepository.save(senderWallet);

        transferPoints(customer(senderPhone), sender, phone, 10)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Transfer completed successfully"));

        LoyaltyUser born = loyaltyUserRepository.findByTenantIdAndPhoneNumber(otherProgramme, phone).orElseThrow();
        assertThat(born.getStatus()).as("registered, so it would have been ACTIVE").isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(mainBalance(phone)).isEqualByComparingTo("1260");
    }

    // ------------------------------------------------------------------ lifting it

    @Test
    @DisplayName("lifting the hold through one membership releases every programme, and the customer spends again")
    void liftingTheHold_releasesEveryProgramme() throws Exception {
        String phone = randomPhone();
        Seeded s = seedCustomer(phone);
        LoyaltyUser second = newMembership(newTenant("hold-lift-b"), phone, LoyaltyUser.Status.ACTIVE);
        newMerchant(second.getTenantId(), "Lift Cafe");
        LoyaltyUser pending = newMembership(newTenant("hold-lift-c"), phone, LoyaltyUser.Status.PENDING);
        String agent = agentToken(UUID.randomUUID());
        supportBlock(agent, lookup(agent, phone), reasonBody("Suspected bot")).andExpect(status().isOk());

        UUID supervisor = UUID.randomUUID();
        String token = supervisorToken(supervisor);
        UUID lookupId = lookup(token, phone);
        mockMvc.perform(post(url(lookupId, "/memberships/" + second.getId() + "/unblock"))
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody("Verified with the customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membership.status").value("ACTIVE"));

        assertThat(held(phone)).isFalse();
        assertThat(statusOf(s.membership())).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(statusOf(second)).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(statusOf(pending)).isEqualTo(LoyaltyUser.Status.PENDING);
        assertThat(actionsOf(supervisor)).containsExactly("CUSTOMER_LOOKUP", "MEMBERSHIP_UNBLOCKED");

        transferPoints(customer(phone), second, randomPhone(), 10)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Transfer completed successfully"));
        assertThat(mainBalance(phone)).isEqualByComparingTo("1240");
    }

    @Test
    @DisplayName("an agent can hold a phone but never lift one")
    void anAgent_cannotLift() throws Exception {
        String phone = randomPhone();
        Seeded s = seedCustomer(phone);
        String agent = agentToken(UUID.randomUUID());
        UUID lookupId = lookup(agent, phone);
        supportBlock(agent, lookupId, reasonBody("Suspected bot")).andExpect(status().isOk());

        mockMvc.perform(post(url(lookupId, "/memberships/" + s.membership().getId() + "/unblock"))
                        .header("Authorization", bearer(agent))
                        .contentType(MediaType.APPLICATION_JSON).content(reasonBody("x")))
                .andExpect(status().isForbidden());

        assertThat(held(phone)).isTrue();
        assertThat(statusOf(s.membership())).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }
}

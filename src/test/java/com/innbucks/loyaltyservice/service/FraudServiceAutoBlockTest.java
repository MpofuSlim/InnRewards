package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.repository.FraudAttemptRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.testsupport.PhoneHolds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The velocity auto-block is the only place in this service where a request can
 * make an account unspendable, and nothing in the codebase ever transitions a
 * row back out of {@code BLOCKED}. So the question this class exists to answer
 * is narrow and important: <b>whose</b> account can a request block?
 *
 * <p>Answer: only the authenticated caller's own. Everything else here is a way
 * of trying to break that.
 *
 * <p>Since V82 (2026-12-16) the hold is the caller's PHONE's, in every tenant,
 * through a real {@code PhoneHoldService} over these mocks.
 */
class FraudServiceAutoBlockTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final String ATTACKER_PHONE = "+263771111111";
    private static final String VICTIM_PHONE = "+263772222222";
    private static final String DEVICE = "device-fingerprint-1";

    private FraudAttemptRepository fraud;
    private LoyaltyUserRepository users;
    private PhoneHolds holds;
    private FraudService service;

    private LoyaltyUser attacker;
    private LoyaltyUser victim;

    @BeforeEach
    void setUp() {
        fraud = mock(FraudAttemptRepository.class);
        users = mock(LoyaltyUserRepository.class);
        LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);

        // Threshold 5 in a 60s window — the committed defaults.
        LoyaltyProperties props = mock(LoyaltyProperties.class);
        when(props.voucher()).thenReturn(
                new LoyaltyProperties.Voucher("s", 365, 5, 60));

        holds = new PhoneHolds(users);
        service = new FraudService(fraud, holds.service, props, metrics);

        attacker = user(ATTACKER_PHONE);
        victim = user(VICTIM_PHONE);
        // The hold is the caller's PROVEN phone's (FC-84, V82): every account of it.
        when(users.findByTenantIdAndPhoneNumber(TENANT, ATTACKER_PHONE)).thenReturn(Optional.of(attacker));
        when(users.findByTenantIdAndPhoneNumber(TENANT, VICTIM_PHONE)).thenReturn(Optional.of(victim));
        when(users.findByPhoneNumber(ATTACKER_PHONE)).thenReturn(List.of(attacker));
        when(users.findByPhoneNumber(VICTIM_PHONE)).thenReturn(List.of(victim));

        // Every call in this class is at or over the velocity threshold, so the
        // block branch is always reached; what differs is who it may act on.
        when(fraud.countByCallerPhoneAndReasonInAndCreatedAtAfter(any(), any(), any())).thenReturn(5L);
        when(fraud.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static LoyaltyUser user(String phone) {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(UUID.randomUUID());
        u.setTenantId(TENANT);
        u.setPhoneNumber(phone);
        u.setStatus(LoyaltyUser.Status.ACTIVE);
        return u;
    }

    /**
     * Authenticates as a customer, the way a real bearer token does: the
     * {@code userUuid} claim is user-service's account id, which is NEVER a
     * {@code loyalty_users.id} (FC-84). Tests used to put the loyalty row id
     * there, a token no service mints, and that is what hid the bug.
     */
    private void authenticateAsCustomer(LoyaltyUser self) {
        authenticateAsCustomer(self.getPhoneNumber(), UUID.randomUUID());
    }

    private void authenticateAsCustomer(String phone, UUID userUuidClaim) {
        var auth = new UsernamePasswordAuthenticationToken(
                "customer", null, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, phone, userUuidClaim));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private void authenticateAsShopUser() {
        var auth = new UsernamePasswordAuthenticationToken(
                "cashier", null, List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), null, null));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private void recordAttempt(UUID claimedUserId) {
        service.record(TENANT, claimedUserId, UUID.randomUUID(), "VCH-CODE",
                FraudAttempt.Reason.INVALID_CODE, "voucher not found", DEVICE, "10.0.0.1");
    }

    @Test
    @DisplayName("a caller cannot block someone else by naming their id in the body")
    void namingAnotherUsersId_doesNotBlockThem() {
        // THE VULNERABILITY. VoucherService.doRedeem passes req.userId() — a raw,
        // unvalidated body field — straight into record(), on the very first
        // branch, before the voucher is even known to exist. So five malformed
        // redeem calls naming a victim's UUID used to flip that victim to
        // BLOCKED: unspendable, across every tenant, with no code path back.
        authenticateAsCustomer(attacker);

        recordAttempt(victim.getId());

        assertThat(victim.getStatus())
                .as("a victim named only in the request body must never be blocked by it")
                .isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(holds.held).doesNotContain(VICTIM_PHONE);
    }

    @Test
    @DisplayName("a caller brute-forcing codes still blocks their OWN account")
    void ownAccount_isStillBlocked() {
        // The protection this mechanism exists for has to survive the fix,
        // otherwise the fix is just a deletion.
        authenticateAsCustomer(attacker);

        recordAttempt(attacker.getId());

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("blocks the caller even when they name someone else — the id is ignored, not trusted")
    void blockFollowsTheCaller_notTheClaimedId() {
        // Naming a victim must not buy the attacker immunity either: the subject
        // is resolved from the token, so the attempt still counts against them.
        authenticateAsCustomer(attacker);

        recordAttempt(victim.getId());

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(victim.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
    }

    @Test
    @DisplayName("FC-77: a token that does not prove its phone blocks nobody, not even the row it names")
    void aTokenThatDoesNotProveItsPhone_blocksNobody() {
        // A customer token that also wears another role (a sales agent's portal
        // sign-in, a gate session) carries a phone nobody proved for loyalty, so
        // it does not say who the caller is. Only a plain customer is blocked.
        for (String other : new String[] {"ROLE_SALES_AGENT", "ROLE_GATE_SCANNER", "ROLE_EVENT_ORGANIZER"}) {
            var auth = new UsernamePasswordAuthenticationToken("caller", null,
                    List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"), new SimpleGrantedAuthority(other)));
            auth.setDetails(new CallerDetails(null, null, victim.getPhoneNumber(), victim.getId()));
            SecurityContextHolder.getContext().setAuthentication(auth);

            recordAttempt(victim.getId());

            assertThat(victim.getStatus()).as(other).isEqualTo(LoyaltyUser.Status.ACTIVE);
        }
        assertThat(holds.held).isEmpty();
    }

    @Test
    @DisplayName("a staff-operated till never blocks anyone")
    void staffCaller_blocksNobody() {
        // At a till the token is the shop's (no proven phone), and the person
        // presenting bad codes is a customer — so the
        // cashier is not the fraudster, and blocking their loyalty account would
        // let any customer disable a member of staff. The evidence row is still
        // written; only the punitive action is withheld.
        authenticateAsShopUser();

        recordAttempt(victim.getId());

        assertThat(victim.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(holds.held).isEmpty();
    }

    @Test
    @DisplayName("an unauthenticated caller blocks nobody")
    void noAuthentication_blocksNobody() {
        // S2S paths (shop checkout, ticketing) run with no customer principal.
        SecurityContextHolder.clearContext();

        recordAttempt(victim.getId());

        assertThat(victim.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(holds.held).isEmpty();
    }

    @Test
    @DisplayName("a userId claim naming someone else's row does not aim the block: the proven phone does")
    void aUserIdClaimNamingAnotherRow_isIgnored() {
        // The userId claim is never read for the block (FC-84): a token whose
        // claim happens to equal the victim's loyalty row id still blocks only
        // the account on its own proven phone.
        authenticateAsCustomer(ATTACKER_PHONE, victim.getId());

        recordAttempt(victim.getId());

        assertThat(victim.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("FC-84: a real customer token (user-service's userUuid, not a loyalty row id) IS blocked")
    void aRealCustomerToken_isBlocked() {
        // THE BUG. The block looked the caller up with users.findById(the token's
        // userId claim). That claim is user-service's account uuid, never a
        // loyalty_users.id, so the lookup found nothing and nobody was ever
        // blocked. Fails on the code before FC-84.
        UUID userServiceAccountId = UUID.randomUUID();
        when(users.findById(userServiceAccountId)).thenReturn(Optional.empty());
        authenticateAsCustomer(ATTACKER_PHONE, userServiceAccountId);

        recordAttempt(attacker.getId());

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("FC-84: loyalty's own session token (no userId claim at all) is blocked too")
    void aLoyaltySessionToken_withNoUserIdClaim_isBlocked() {
        authenticateAsCustomer(ATTACKER_PHONE, null);

        recordAttempt(null);

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("V82: the hold is the PHONE's: the same phone's account in another tenant is blocked too")
    void theHoldReachesTheSamePhoneInEveryTenant() {
        // Flipped from FC-84's "the block stays in the attempt's tenant". That
        // froze nothing: the MAIN wallet is global per phone, so the same phone
        // kept spending it through its account in every other tenant.
        LoyaltyUser elsewhere = user(ATTACKER_PHONE);
        elsewhere.setTenantId(UUID.randomUUID());
        when(users.findByPhoneNumber(ATTACKER_PHONE)).thenReturn(List.of(attacker, elsewhere));
        authenticateAsCustomer(attacker);

        recordAttempt(attacker.getId());

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(elsewhere.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(holds.held).containsExactly(ATTACKER_PHONE);
    }

    @Test
    @DisplayName("V82: a caller with no account in the tenant still has its own phone held, and nobody else's")
    void noAccountInTheTenant_holdsTheCallersPhoneOnly() {
        // Flipped from "blocks nobody": with no account in the attempt's tenant
        // the caller escaped entirely. The phone is held, so any account it has
        // or opens later is BLOCKED.
        String stranger = "+263773333333";
        when(users.findByPhoneNumber(stranger)).thenReturn(List.of());
        authenticateAsCustomer(stranger, UUID.randomUUID());

        recordAttempt(victim.getId());

        assertThat(holds.held).containsExactly(stranger);
        assertThat(victim.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
    }

    @Test
    @DisplayName("V82: the hold signs the caller's phone out of every loyalty session")
    void theHoldSignsThePhoneOut() {
        authenticateAsCustomer(attacker);

        recordAttempt(attacker.getId());

        org.mockito.Mockito.verify(holds.sessions).revokeAllForPhone(ATTACKER_PHONE, "fraud_hold");
        org.mockito.Mockito.verify(holds.sessions, org.mockito.Mockito.never())
                .revokeAllForPhone(org.mockito.ArgumentMatchers.eq(VICTIM_PHONE), any());
    }

    @Test
    @DisplayName("below the threshold nobody is blocked")
    void belowThreshold_blocksNobody() {
        when(fraud.countByCallerPhoneAndReasonInAndCreatedAtAfter(any(), any(), any())).thenReturn(4L);
        authenticateAsCustomer(attacker);

        recordAttempt(attacker.getId());

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
    }

    @Test
    @DisplayName("the evidence row is still written for every attempt, whoever called")
    void evidenceIsAlwaysRecorded() {
        // Narrowing WHO can be blocked must not narrow what gets recorded — the
        // fraud_attempts table is how an operator sees an attack at all.
        authenticateAsShopUser();

        FraudAttempt saved = service.record(TENANT, victim.getId(), null, "VCH-CODE",
                FraudAttempt.Reason.INVALID_CODE, "voucher not found", DEVICE, "10.0.0.1");

        assertThat(saved).isNotNull();
        assertThat(saved.getUserId())
                .as("the row keeps what the request CLAIMED — it is evidence, not attribution")
                .isEqualTo(victim.getId());
        org.mockito.Mockito.verify(fraud).save(any(FraudAttempt.class));
    }

    @Test
    @DisplayName("an already-blocked caller is not re-blocked")
    void alreadyBlocked_isLeftAlone() {
        attacker.setStatus(LoyaltyUser.Status.BLOCKED);
        authenticateAsCustomer(attacker);

        recordAttempt(attacker.getId());

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("2026-12-09: leaving the device fingerprint off no longer escapes the count")
    void nullDevice_stillCountsByTheProvenPhone() {
        // It used to: "no fingerprint" meant "not counted", so a caller who
        // simply omitted the optional field was never blocked.
        authenticateAsCustomer(attacker);

        service.record(TENANT, attacker.getId(), null, "VCH-CODE",
                FraudAttempt.Reason.INVALID_CODE, "voucher not found", null, "10.0.0.1");

        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    @DisplayName("2026-12-09: a QR refusal is recorded with the caller's phone but never counted or blocked")
    void aQrRefusal_isNotCounted() {
        authenticateAsCustomer(attacker);

        FraudAttempt saved = service.record(TENANT, attacker.getId(), null, null,
                FraudAttempt.Reason.QR_REUSED, "qr reused", null, null);

        assertThat(saved.getCallerPhone()).isEqualTo(ATTACKER_PHONE);
        assertThat(attacker.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        org.mockito.Mockito.verify(fraud, org.mockito.Mockito.never())
                .countByCallerPhoneAndReasonInAndCreatedAtAfter(any(), any(), any());
        org.mockito.Mockito.verify(fraud, org.mockito.Mockito.never()).lockCallerPhone(any());
    }

    @Test
    @DisplayName("2026-12-09: the caller's count is locked before the row is written")
    void theCallersCountIsLockedBeforeTheWrite() {
        authenticateAsCustomer(attacker);

        recordAttempt(attacker.getId());

        var order = org.mockito.Mockito.inOrder(fraud);
        order.verify(fraud).lockCallerPhone(ATTACKER_PHONE);
        order.verify(fraud).save(any(FraudAttempt.class));
        order.verify(fraud).countByCallerPhoneAndReasonInAndCreatedAtAfter(
                org.mockito.ArgumentMatchers.eq(ATTACKER_PHONE), any(), any());
    }

    @Test
    @DisplayName("Instant is not consulted for the subject — the window still bounds the count")
    void velocityWindowIsStillApplied() {
        authenticateAsCustomer(attacker);
        org.mockito.ArgumentCaptor<Instant> since = org.mockito.ArgumentCaptor.forClass(Instant.class);

        recordAttempt(attacker.getId());

        org.mockito.Mockito.verify(fraud).countByCallerPhoneAndReasonInAndCreatedAtAfter(
                org.mockito.ArgumentMatchers.eq(ATTACKER_PHONE),
                org.mockito.ArgumentMatchers.eq(FraudService.VELOCITY_REASONS), since.capture());
        assertThat(since.getValue()).isBefore(Instant.now());
    }
}

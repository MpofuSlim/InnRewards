package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.repository.FraudAttemptRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Security hardening batch (2026-12-09): the fraud auto-block COUNTS by the
 * caller's PROVEN phone, never by the device fingerprint the caller sends
 * (FC-84 left that as a stated residual).
 *
 * <p>The repository here is an in-memory table of what was actually written, so
 * each scenario is the real sequence of requests, not a stubbed count. On the
 * code before this change the count read the fingerprint column: another
 * customer's failures under the same fingerprint tipped this customer over, and
 * a caller who changed (or left off) the fingerprint on every request was never
 * blocked.
 */
class FraudVelocityByCallerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final String ALICE = "+263771111111";
    private static final String BOB = "+263772222222";
    private static final int THRESHOLD = 5;

    private final List<FraudAttempt> table = new ArrayList<>();
    private FraudService service;
    private LoyaltyUser alice;
    private LoyaltyUser bob;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        FraudAttemptRepository fraud = mock(FraudAttemptRepository.class);
        when(fraud.save(any())).thenAnswer(inv -> {
            FraudAttempt a = inv.getArgument(0);
            table.add(a);
            return a;
        });
        when(fraud.countByCallerPhoneAndReasonInAndCreatedAtAfter(any(), any(), any())).thenAnswer(inv -> {
            String phone = inv.getArgument(0);
            Collection<FraudAttempt.Reason> reasons = inv.getArgument(1);
            Instant after = inv.getArgument(2);
            return table.stream()
                    .filter(a -> phone.equals(a.getCallerPhone()))
                    .filter(a -> reasons.contains(a.getReason()))
                    .filter(a -> a.getCreatedAt().isAfter(after))
                    .count();
        });

        LoyaltyUserRepository users = mock(LoyaltyUserRepository.class);
        alice = user(ALICE);
        bob = user(BOB);
        when(users.findByTenantIdAndPhoneNumber(TENANT, ALICE)).thenReturn(Optional.of(alice));
        when(users.findByTenantIdAndPhoneNumber(TENANT, BOB)).thenReturn(Optional.of(bob));

        LoyaltyProperties props = mock(LoyaltyProperties.class);
        when(props.voucher()).thenReturn(new LoyaltyProperties.Voucher("s", 365, THRESHOLD, 60));
        when(users.findByPhoneNumber(ALICE)).thenReturn(List.of(alice));
        when(users.findByPhoneNumber(BOB)).thenReturn(List.of(bob));
        service = new FraudService(fraud, new com.innbucks.loyaltyservice.testsupport.PhoneHolds(users).service,
                props, mock(LoyaltyMetrics.class));
    }

    @AfterEach
    void clear() {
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

    private void as(String phone) {
        var auth = new UsernamePasswordAuthenticationToken("customer", null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private void asCashier() {
        var auth = new UsernamePasswordAuthenticationToken("cashier", null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), ALICE, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private void refusedRedeem(String fingerprint) {
        service.record(TENANT, null, UUID.randomUUID(), "4829137605128360",
                FraudAttempt.Reason.INVALID_CODE, "voucher not found", fingerprint, "10.0.0.1");
    }

    @Test
    void otherCustomersAttemptsUnderTheSameFingerprint_doNotCountTowardThisCustomer() {
        as(BOB);
        for (int i = 0; i < THRESHOLD - 1; i++) {
            refusedRedeem("shared-fingerprint");
        }
        as(ALICE);
        refusedRedeem("shared-fingerprint");

        assertThat(alice.getStatus())
                .as("one refused redeem of Alice's own must not block her, whoever else used that fingerprint")
                .isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(bob.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
    }

    @Test
    void aCallerRotatingTheFingerprint_isStillBlockedAtTheThreshold() {
        as(ALICE);
        for (int i = 0; i < THRESHOLD - 1; i++) {
            refusedRedeem("rotated-" + i);
        }
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);

        refusedRedeem("rotated-last");

        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    void aCallerSendingNoFingerprint_isStillBlockedAtTheThreshold() {
        as(ALICE);
        for (int i = 0; i < THRESHOLD; i++) {
            refusedRedeem(null);
        }
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    void attemptsAtATill_carryNoCallerPhone_andNeverCountTowardTheCustomerWhosePhoneTheStaffTokenNames() {
        asCashier();
        for (int i = 0; i < THRESHOLD * 2; i++) {
            refusedRedeem("till-1");
        }
        as(ALICE);
        refusedRedeem("alice-phone");

        assertThat(table).filteredOn(a -> a.getDeviceFingerprint().equals("till-1"))
                .allSatisfy(a -> assertThat(a.getCallerPhone()).isNull());
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
    }

    @Test
    void theEvidenceRowKeepsEveryColumnAsBefore_plusTheProvenCaller() {
        as(ALICE);
        UUID claimed = UUID.randomUUID();
        UUID merchant = UUID.randomUUID();
        FraudAttempt a = service.record(TENANT, claimed, merchant, "4829137605128360",
                FraudAttempt.Reason.NOT_ASSIGNEE, "not voucher assignee", "fp-1", "10.0.0.9");

        assertThat(a.getTenantId()).isEqualTo(TENANT);
        assertThat(a.getUserId()).isEqualTo(claimed);
        assertThat(a.getMerchantId()).isEqualTo(merchant);
        assertThat(a.getVoucherCode()).isEqualTo("4829137605128360");
        assertThat(a.getReason()).isEqualTo(FraudAttempt.Reason.NOT_ASSIGNEE);
        assertThat(a.getDeviceFingerprint()).isEqualTo("fp-1");
        assertThat(a.getIpAddress()).isEqualTo("10.0.0.9");
        assertThat(a.getCallerPhone()).isEqualTo(ALICE);
    }
}

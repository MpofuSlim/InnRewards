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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 2026-12-14: the fraud auto-block counts only what looks like GUESSING codes
 * or USING SOMEONE ELSE'S voucher. Before it, a customer who retried their own
 * spent (or expired, revoked, wrong-shop) voucher five times in a minute was
 * blocked, which only support lifts; and a QR consume of an unknown token was
 * recorded as the voucher redeem's INVALID_CODE and counted the same way,
 * although QR refusals were never meant to block.
 *
 * <p>The repository is an in-memory table of what was written, so each case is
 * the real sequence of refusals. Every refusal is still RECORDED (the evidence
 * is unchanged); only the count that blocks is narrowed.
 */
class FraudVelocityCountsOnlyGuessingTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final String ALICE = "+263771111111";
    private static final int THRESHOLD = 5;

    private final List<FraudAttempt> table = new ArrayList<>();
    private final LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);
    private FraudService service;
    private LoyaltyUser alice;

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
        alice = new LoyaltyUser();
        alice.setId(UUID.randomUUID());
        alice.setTenantId(TENANT);
        alice.setPhoneNumber(ALICE);
        alice.setStatus(LoyaltyUser.Status.ACTIVE);
        when(users.findByTenantIdAndPhoneNumber(TENANT, ALICE)).thenReturn(Optional.of(alice));

        LoyaltyProperties props = mock(LoyaltyProperties.class);
        when(props.voucher()).thenReturn(new LoyaltyProperties.Voucher("s", 365, THRESHOLD, 60));
        when(users.findByPhoneNumber(ALICE)).thenReturn(List.of(alice));
        service = new FraudService(fraud, new com.innbucks.loyaltyservice.testsupport.PhoneHolds(users).service,
                props, metrics);

        var auth = new UsernamePasswordAuthenticationToken("customer", null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, ALICE, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void refused(FraudAttempt.Reason reason, int times) {
        for (int i = 0; i < times; i++) {
            service.record(TENANT, null, UUID.randomUUID(), "4829137605128368", reason, "test", "fp", "10.0.0.1");
        }
    }

    @Test
    void theCountedSet_isExactlyGuessingAndSomeoneElsesVoucher() {
        assertThat(FraudService.VELOCITY_REASONS).containsExactlyInAnyOrder(
                FraudAttempt.Reason.INVALID_CODE, FraudAttempt.Reason.NOT_ASSIGNEE);
    }

    @Test
    void retryingTheCustomersOwnVoucher_neverBlocks_butEveryRefusalIsStillRecorded() {
        List<FraudAttempt.Reason> own = List.of(
                FraudAttempt.Reason.EXPIRED,            // own voucher past its expiry
                FraudAttempt.Reason.ALREADY_REDEEMED,   // own voucher spent, or revoked
                FraudAttempt.Reason.WRONG_MERCHANT,     // own voucher at the wrong shop
                FraudAttempt.Reason.BLOCKED_USER,       // own voucher, held account blocked
                FraudAttempt.Reason.BAD_SIGNATURE);     // a fault in the stored row
        for (FraudAttempt.Reason reason : own) {
            refused(reason, THRESHOLD * 2);
        }

        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(table).hasSize(own.size() * THRESHOLD * 2)
                .allSatisfy(a -> assertThat(a.getCallerPhone()).isEqualTo(ALICE));
        for (FraudAttempt.Reason reason : own) {
            verify(metrics, times(THRESHOLD * 2)).incFraudRejected(reason.name());
        }
    }

    @Test
    void everyQrConsumeRefusal_neverBlocks_andIsStillRecorded() {
        List<FraudAttempt.Reason> qr = List.of(FraudAttempt.Reason.QR_NOT_FOUND, FraudAttempt.Reason.QR_REUSED,
                FraudAttempt.Reason.QR_EXPIRED, FraudAttempt.Reason.QR_BAD_SIGNATURE);
        for (FraudAttempt.Reason reason : qr) {
            refused(reason, THRESHOLD * 2);
        }
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(table).hasSize(qr.size() * THRESHOLD * 2);
    }

    @Test
    void ownVoucherRefusals_doNotBringTheBlockCloser() {
        refused(FraudAttempt.Reason.EXPIRED, THRESHOLD - 1);
        refused(FraudAttempt.Reason.INVALID_CODE, THRESHOLD - 1);
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);

        refused(FraudAttempt.Reason.INVALID_CODE, 1);
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    void guessedCodes_stillBlockAtTheThreshold() {
        refused(FraudAttempt.Reason.INVALID_CODE, THRESHOLD - 1);
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        refused(FraudAttempt.Reason.INVALID_CODE, 1);
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    void someoneElsesVouchers_stillBlockAtTheThreshold() {
        refused(FraudAttempt.Reason.NOT_ASSIGNEE, THRESHOLD);
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
    }

    @Test
    void aQrConsumeOfAnUnknownToken_isRecordedUnderItsOwnReason() {
        // The reason must not be one the block counts, whatever the set grows to.
        assertThat(FraudService.VELOCITY_REASONS).doesNotContain(FraudAttempt.Reason.QR_NOT_FOUND);
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.testsupport.PhoneHolds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A fraud hold is a property of the PHONE (V82): placed on every account of the
 * phone, in every tenant, and lifted from all of them at once.
 */
class PhoneHoldServiceTest {

    private static final String PHONE = "+263771234567";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final UUID OTHER_TENANT = UUID.fromString("00000000-0000-0000-0000-0000000000bb");

    private LoyaltyUserRepository users;
    private LoyaltyMetrics metrics;
    private PhoneHolds holds;
    private PhoneHoldService service;

    private LoyaltyUser here;
    private LoyaltyUser elsewhere;

    @BeforeEach
    void setUp() {
        users = mock(LoyaltyUserRepository.class);
        metrics = mock(LoyaltyMetrics.class);
        holds = new PhoneHolds(users, metrics);
        service = holds.service;
        here = account(TENANT, LoyaltyUser.Status.ACTIVE);
        elsewhere = account(OTHER_TENANT, LoyaltyUser.Status.ACTIVE);
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(here, elsewhere));
        when(users.findById(here.getId())).thenReturn(Optional.of(here));
        when(users.findById(elsewhere.getId())).thenReturn(Optional.of(elsewhere));
    }

    private static LoyaltyUser account(UUID tenant, LoyaltyUser.Status status) {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(UUID.randomUUID());
        u.setTenantId(tenant);
        u.setPhoneNumber(PHONE);
        u.setStatus(status);
        return u;
    }

    @Test
    @DisplayName("a hold blocks every ACTIVE account of the phone, in every tenant, and signs it out")
    void holdBlocksEveryAccountOfThePhone() {
        PhoneHoldService.HoldOutcome outcome = service.holdManually(PHONE, "agent@innbucks.co.zw", "codes guessed");

        assertThat(outcome.newlyHeld()).isTrue();
        assertThat(outcome.membershipsBlocked()).isEqualTo(2);
        assertThat(here.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(elsewhere.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(service.isHeld(PHONE)).isTrue();
        verify(holds.sessions).revokeAllForPhone(PHONE, "manual_hold");
        verify(metrics).incPhoneHold(LoyaltyMetrics.PHONE_HOLD_PLACED, LoyaltyMetrics.PHONE_HOLD_MANUAL);
    }

    @Test
    @DisplayName("PENDING and INACTIVE accounts keep their status and reason: they spend nothing anyway")
    void pendingAndInactiveAccountsAreLeftAsTheyAre() {
        elsewhere.setStatus(LoyaltyUser.Status.INACTIVE);
        elsewhere.setStatusReason(LoyaltyUser.StatusReason.OPERATOR);
        LoyaltyUser pending = account(UUID.randomUUID(), LoyaltyUser.Status.PENDING);
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(here, elsewhere, pending));

        PhoneHoldService.HoldOutcome outcome = service.holdAutomatically(TENANT, PHONE, 5);

        assertThat(outcome.membershipsBlocked()).isEqualTo(1);
        assertThat(here.getStatus()).isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(elsewhere.getStatus()).isEqualTo(LoyaltyUser.Status.INACTIVE);
        assertThat(elsewhere.getStatusReason()).isEqualTo(LoyaltyUser.StatusReason.OPERATOR);
        assertThat(pending.getStatus()).isEqualTo(LoyaltyUser.Status.PENDING);
        verify(holds.sessions).revokeAllForPhone(PHONE, "fraud_hold");
        verify(metrics).incPhoneHold(LoyaltyMetrics.PHONE_HOLD_PLACED, LoyaltyMetrics.PHONE_HOLD_AUTOMATIC);
    }

    @Test
    @DisplayName("holding a phone already held changes no hold and counts nothing, but still signs it out")
    void holdingAHeldPhoneAgain() {
        service.holdManually(PHONE, "agent", "first");

        PhoneHoldService.HoldOutcome again = service.holdManually(PHONE, "agent", "second");

        assertThat(again.newlyHeld()).isFalse();
        verify(metrics, org.mockito.Mockito.times(1))
                .incPhoneHold(LoyaltyMetrics.PHONE_HOLD_PLACED, LoyaltyMetrics.PHONE_HOLD_MANUAL);
        verify(holds.sessions, org.mockito.Mockito.times(2)).revokeAllForPhone(PHONE, "manual_hold");
    }

    @Test
    @DisplayName("lifting through one account returns every BLOCKED account of the phone to ACTIVE")
    void liftRestoresEveryAccount() {
        service.holdManually(PHONE, "agent", "codes guessed");

        LoyaltyUser lifted = service.unblock(TENANT, here.getId());

        assertThat(lifted).isSameAs(here);
        assertThat(service.isHeld(PHONE)).isFalse();
        assertThat(here.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(elsewhere.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        verify(metrics).incPhoneHold(LoyaltyMetrics.PHONE_HOLD_LIFTED, LoyaltyMetrics.PHONE_HOLD_MANUAL);
    }

    @Test
    @DisplayName("a lift never skips a registration: a PENDING account stays PENDING through the hold and the lift")
    void aPendingAccountStaysPending() {
        elsewhere.setStatus(LoyaltyUser.Status.PENDING);
        service.holdManually(PHONE, "agent", "codes guessed");

        service.unblock(TENANT, here.getId());

        assertThat(here.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(elsewhere.getStatus()).isEqualTo(LoyaltyUser.Status.PENDING);
    }

    @Test
    @DisplayName("a held phone whose accounts are all PENDING is lifted through one of them; they stay PENDING")
    void aHeldPhoneWithOnlyPendingAccounts_canBeLifted() {
        here.setStatus(LoyaltyUser.Status.PENDING);
        elsewhere.setStatus(LoyaltyUser.Status.PENDING);
        service.holdManually(PHONE, "agent", "codes guessed");

        service.unblock(TENANT, here.getId());

        assertThat(service.isHeld(PHONE)).isFalse();
        assertThat(here.getStatus()).isEqualTo(LoyaltyUser.Status.PENDING);
    }

    @Test
    @DisplayName("a lift clears the status reason, so an ACTIVE row makes no stale claim")
    void liftClearsTheStatusReason() {
        // Moved from UserServiceTest: a pre-V82 block could be stamped over an
        // INACTIVE/OPERATOR deactivation; lifting it must not leave an ACTIVE
        // row still claiming an operator deactivated it.
        here.setStatus(LoyaltyUser.Status.BLOCKED);
        here.setStatusReason(LoyaltyUser.StatusReason.OPERATOR);

        service.unblock(TENANT, here.getId());

        assertThat(here.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(here.getStatusReason()).isNull();
    }

    @Test
    @DisplayName("unblock refuses an account that is neither BLOCKED nor on a held phone")
    void unblockRefusesAnAccountThatIsNotBlocked() {
        // Moved from UserServiceTest: never a general make-it-active lever.
        elsewhere.setStatus(LoyaltyUser.Status.PENDING);
        assertThatThrownBy(() -> service.unblock(OTHER_TENANT, elsewhere.getId()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("USER_NOT_BLOCKED"));
        assertThat(elsewhere.getStatus()).isEqualTo(LoyaltyUser.Status.PENDING);
        verify(holds.repository, never()).deleteByPhone(any());
    }

    @Test
    @DisplayName("a held phone whose only accounts are INACTIVE can still be lifted; they stay INACTIVE")
    void aHeldPhoneWithOnlyInactiveAccounts_canBeLifted() {
        here.setStatus(LoyaltyUser.Status.INACTIVE);
        elsewhere.setStatus(LoyaltyUser.Status.INACTIVE);
        service.holdManually(PHONE, "agent", "codes guessed");

        service.unblock(TENANT, here.getId());

        assertThat(service.isHeld(PHONE)).isFalse();
        assertThat(here.getStatus()).isEqualTo(LoyaltyUser.Status.INACTIVE);
        assertThat(elsewhere.getStatus()).isEqualTo(LoyaltyUser.Status.INACTIVE);
    }

    @Test
    @DisplayName("unblock names an account of the tenant it is asked in: another tenant's is CROSS_TENANT")
    void unblockIsTenantChecked() {
        service.holdManually(PHONE, "agent", "codes guessed");

        assertThatThrownBy(() -> service.unblock(TENANT, elsewhere.getId()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("CROSS_TENANT"));
        assertThat(service.isHeld(PHONE)).isTrue();
    }

    @Test
    @DisplayName("a blank or null phone is never held")
    void blankPhoneIsNeverHeld() {
        assertThat(service.isHeld(null)).isFalse();
        assertThat(service.isHeld(" ")).isFalse();
    }
}

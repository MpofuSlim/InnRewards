package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Every customer message asks {@link CustomerMessageGuard} once, before the
 * first channel (2026-12-16): a message it stops reaches neither SMS nor
 * WhatsApp, and the merchant whose activity caused it is the one counted. And
 * nothing else in the service sends a message without it: the source scan below
 * fails on a new SMS/WhatsApp caller.
 */
class CustomerMessageGuardWiringTest {

    private static final String PHONE = "+263771234567";
    private static final UUID MERCHANT = UUID.fromString("66666666-7777-8888-9999-000000000000");
    private static final UUID OTHER_MERCHANT = UUID.fromString("11111111-7777-8888-9999-000000000000");

    private SmsNotificationClient sms;
    private WhatsAppNotificationClient whatsApp;
    private CustomerMessageGuard guard;

    @BeforeEach
    void setUp() {
        sms = mock(SmsNotificationClient.class);
        whatsApp = mock(WhatsAppNotificationClient.class);
        guard = mock(CustomerMessageGuard.class);
    }

    private void guardRefuses() {
        when(guard.permits(any(), any(), any())).thenReturn(false);
        when(guard.check(any(), any(), any())).thenReturn(CustomerMessageGuard.Verdict.NOT_LOCAL_MOBILE);
    }

    private void guardAllows() {
        when(guard.permits(any(), any(), any())).thenReturn(true);
        when(guard.check(any(), any(), any())).thenReturn(CustomerMessageGuard.Verdict.SEND);
    }

    private NotificationGateway gateway() {
        MerchantRepository merchants = mock(MerchantRepository.class);
        Merchant m = new Merchant();
        m.setName("Pizza Inn");
        when(merchants.findById(any())).thenReturn(Optional.of(m));
        NotificationGateway g = new NotificationGateway(sms, whatsApp, merchants);
        g.setGuard(guard);
        return g;
    }

    private static Voucher voucher() {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setMerchantId(MERCHANT);
        v.setCode("4829137605128368");
        v.setValue(new BigDecimal("5"));
        v.setCurrency("USD");
        v.setSenderPhone("+263772222222");
        v.setExpiresAt(Instant.parse("2027-01-01T00:00:00Z"));
        return v;
    }

    @Test
    void theGateway_sendsNothingTheGuardStops() {
        guardRefuses();
        NotificationGateway g = gateway();
        Voucher v = voucher();
        g.deliver(v, PHONE);
        g.deliverSenderCopy(v, PHONE);
        g.warnExpiring(v, PHONE, LocalDate.parse("2027-01-01"));
        g.notifyVoucherUsed(new NotificationGateway.VoucherUse(v.getId(), MERCHANT, PHONE, BigDecimal.ONE,
                BigDecimal.TEN, "USD", null));
        g.notifyPayAtRedeemCode(new NotificationGateway.PayAtRedeemCode(UUID.randomUUID(), MERCHANT, PHONE,
                "1716615356902976", BigDecimal.TEN, "USD", null));
        g.notifyPaidAtRedeem(new NotificationGateway.PaidAtRedeem(UUID.randomUUID(), MERCHANT, PHONE,
                "1716615356902976", BigDecimal.TEN, "USD"));
        verifyNoInteractions(sms, whatsApp);
    }

    @Test
    void theGateway_asksWithTheKindAndTheMerchantThatCausedIt() {
        guardAllows();
        NotificationGateway g = gateway();
        Voucher v = voucher();
        g.deliver(v, PHONE);
        verify(guard).permits(PHONE, CustomerMessageGuard.Kind.VOUCHER, MERCHANT);
        // A use is counted against the merchant where it was USED.
        g.notifyVoucherUsed(new NotificationGateway.VoucherUse(v.getId(), MERCHANT, PHONE, BigDecimal.ONE,
                BigDecimal.TEN, "USD", null, OTHER_MERCHANT));
        verify(guard).permits(PHONE, CustomerMessageGuard.Kind.VOUCHER_NOTICE, OTHER_MERCHANT);
    }

    @Test
    void sendNow_aStoppedMessageIsAFailedAttempt_sayingWhy_onNoChannel() {
        guardRefuses();
        assertThatThrownBy(() -> gateway().sendNow(PHONE, "hello", "VOUCHER-LIST-1"))
                .isInstanceOf(NotificationDeliveryException.class)
                .hasMessage("Not sent: messages go only to local mobile numbers.");
        verifyNoInteractions(sms, whatsApp);
    }

    @Test
    void memberActivity_sendsNothingTheGuardStops_andCountsTheMerchant() {
        guardRefuses();
        MemberActivityNotifier n = new MemberActivityNotifier(sms, whatsApp);
        n.setGuard(guard);
        n.notifyPointsEarnedAt(MERCHANT, PHONE, BigDecimal.TEN, BigDecimal.TEN);
        n.notifyPointsRedeemedAt(MERCHANT, PHONE, BigDecimal.TEN, BigDecimal.TEN);
        n.notifyPointsAdjustedAt(MERCHANT, PHONE, BigDecimal.TEN, BigDecimal.TEN);
        n.notifyTransferSent(PHONE, BigDecimal.TEN, BigDecimal.TEN);
        n.notifyTransferReceived(PHONE, BigDecimal.TEN, BigDecimal.TEN);
        n.notifyPointsUnlocked(PHONE);
        n.notifyPointsExpiring(PHONE, BigDecimal.TEN, LocalDate.parse("2027-01-01"));
        n.notifyVoucherReceived(PHONE, BigDecimal.TEN, "USD", null);
        n.notifyVoucherSent(PHONE, BigDecimal.TEN, "USD");
        verifyNoInteractions(sms, whatsApp);
        verify(guard, org.mockito.Mockito.times(3)).permits(PHONE, CustomerMessageGuard.Kind.POINTS, MERCHANT);
        verify(guard, org.mockito.Mockito.times(2)).permits(PHONE, CustomerMessageGuard.Kind.VOUCHER_NOTICE, null);
    }

    @Test
    void guestCheckout_sendsNothingTheGuardStops() {
        guardRefuses();
        GuestCheckoutNotifier n = new GuestCheckoutNotifier(sms, whatsApp);
        n.setGuard(guard);
        n.notifyPointsEarned(MERCHANT, "Avondale", PHONE, BigDecimal.TEN, BigDecimal.TEN);
        verifyNoInteractions(sms, whatsApp);
        verify(guard).permits(PHONE, CustomerMessageGuard.Kind.GUEST_CHECKOUT, MERCHANT);
    }

    @Test
    void tenantMember_skipsOnlyThePhoneLegs() {
        guardRefuses();
        UserServiceClient users = mock(UserServiceClient.class);
        EmailNotificationClient email = mock(EmailNotificationClient.class);
        UUID userId = UUID.randomUUID();
        when(users.getUserContact(userId)).thenReturn(Optional.of(
                new UserServiceClient.UserContact(userId, PHONE, null, "Tendai")));
        TenantMemberNotifier n = new TenantMemberNotifier(users, email, whatsApp, sms);
        n.setGuard(guard);
        n.notifyAddedToTenant(userId, "Pizza Inn");
        verifyNoInteractions(sms, whatsApp);
    }

    @Test
    void aGuardAllowingTheMessage_changesNothing() {
        guardAllows();
        MemberActivityNotifier n = new MemberActivityNotifier(sms, whatsApp);
        n.setGuard(guard);
        n.notifyPointsEarned(PHONE, BigDecimal.TEN, BigDecimal.TEN);
        verify(sms).sendSms(eq(PHONE), anyString(), any());
    }

    // ------------------------------------------------------------------ the voucher code's own pool

    @Test
    void theVoucherCode_runsOnItsOwnPool_andTheOtherNoticesStayOnTheSharedOne() throws Exception {
        assertThat(NotificationGateway.class.getMethod("deliver", Voucher.class, String.class)
                .getAnnotation(Async.class).value()).isEqualTo("voucherDeliveryExecutor");
        assertThat(NotificationGateway.class.getMethod("notifyPayAtRedeemCode",
                NotificationGateway.PayAtRedeemCode.class).getAnnotation(Async.class).value())
                .isEqualTo("voucherDeliveryExecutor");
        assertThat(NotificationGateway.class.getMethod("notifyVoucherUsed", NotificationGateway.VoucherUse.class)
                .getAnnotation(Async.class).value()).isEqualTo("notificationExecutor");
    }

    // ------------------------------------------------------------------ nobody sends around it

    /** The classes that send SMS/WhatsApp, each through the guard; and the one stated exception. */
    private static final Set<String> GUARDED = Set.of("NotificationGateway.java", "MemberActivityNotifier.java",
            "GuestCheckoutNotifier.java", "TenantMemberNotifier.java");
    /**
     * The bank support portal's messages: a partner surface, already bounded by
     * the agent's own limits and audited; a message stopped there would reach the
     * portal as a 502 "message_not_delivered" (nothing may change for partners).
     */
    private static final Set<String> EXEMPT = Set.of("SupportMessageService.java");

    @Test
    void everyMainClassThatSendsSmsOrWhatsApp_goesThroughTheGuard() throws IOException {
        Path main = Path.of("src/main/java/com/innbucks/loyaltyservice");
        List<Path> senders;
        try (Stream<Path> files = Files.walk(main)) {
            senders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("SmsNotificationClient.java")
                            && !p.getFileName().toString().equals("WhatsAppNotificationClient.java"))
                    .filter(p -> {
                        try {
                            String src = Files.readString(p);
                            return src.contains(".sendSms(") || src.contains(".sendCustomNotification(");
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    }).toList();
        }
        assertThat(senders).isNotEmpty();
        for (Path p : senders) {
            String name = p.getFileName().toString();
            assertThat(GUARDED.contains(name) || EXEMPT.contains(name))
                    .as("%s sends SMS/WhatsApp: route it through CustomerMessageGuard and add it to GUARDED", name)
                    .isTrue();
            if (GUARDED.contains(name)) {
                assertThat(Files.readString(p)).as(name).contains("guard.permits(").contains("CustomerMessageGuard");
            }
        }
    }
}

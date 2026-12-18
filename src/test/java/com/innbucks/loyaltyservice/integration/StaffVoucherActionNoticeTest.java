package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.util.SmsTextSanitizer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The two holder notices of 2026-12-18: a PAID voucher revoked by staff, and a
 * voucher staff moved to another number. Exact words, never the code, SMS-safe
 * (they round-trip the sanitizer unchanged), and asked of the customer-message
 * guard with the voucher's merchant.
 */
class StaffVoucherActionNoticeTest {

    private static final String PHONE = "+263771234567";
    private static final UUID MERCHANT = UUID.randomUUID();

    private final SmsNotificationClient sms = mock(SmsNotificationClient.class);
    private final WhatsAppNotificationClient whatsApp = mock(WhatsAppNotificationClient.class);
    private final CustomerMessageGuard guard = mock(CustomerMessageGuard.class);
    private final MemberActivityNotifier notifier = new MemberActivityNotifier(sms, whatsApp);

    private String sentBody() {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(sms).sendSms(eq(PHONE), body.capture(), any());
        return body.getValue();
    }

    @Test
    void aPaidRevoke_tellsTheHolderToContactTheIssuer() {
        notifier.notifyVoucherRevoked(MERCHANT, PHONE, new BigDecimal("10.0000"), "USD");
        String body = sentBody();
        assertThat(body).isEqualTo("Your USD 10 off InnBucks voucher has been cancelled by the business that "
                + "issued it. If you did not expect this, please contact them or InnBucks support.");
        assertThat(SmsTextSanitizer.toGsmSafe(body)).isEqualTo(body);
    }

    @Test
    void aStaffTransfer_tellsThePreviousHolderWhoMovedIt() {
        notifier.notifyVoucherMovedByStaff(MERCHANT, PHONE, new BigDecimal("25.5000"), "ZWG");
        String body = sentBody();
        assertThat(body).isEqualTo("Your ZWG 25.5 off InnBucks voucher was moved to another number by the "
                + "business that issued it. If you did not ask for this, please contact them or InnBucks support.");
        assertThat(SmsTextSanitizer.toGsmSafe(body)).isEqualTo(body);
    }

    @Test
    void aVoucherWithNoValue_readsWithoutOne() {
        notifier.notifyVoucherRevoked(MERCHANT, PHONE, null, null);
        assertThat(sentBody()).startsWith("Your InnBucks voucher has been cancelled");
    }

    @Test
    void bothAskTheGuardWithTheVouchersMerchant_andSendNothingItStops() {
        when(guard.permits(anyString(), any(), any())).thenReturn(false);
        notifier.setGuard(guard);
        notifier.notifyVoucherRevoked(MERCHANT, PHONE, BigDecimal.TEN, "USD");
        notifier.notifyVoucherMovedByStaff(MERCHANT, PHONE, BigDecimal.TEN, "USD");
        verifyNoInteractions(sms, whatsApp);
        verify(guard, org.mockito.Mockito.times(2))
                .permits(PHONE, CustomerMessageGuard.Kind.VOUCHER_NOTICE, MERCHANT);
    }

    @Test
    void noPhone_noMessage() {
        notifier.notifyVoucherRevoked(MERCHANT, " ", BigDecimal.TEN, "USD");
        notifier.notifyVoucherMovedByStaff(MERCHANT, null, BigDecimal.TEN, "USD");
        verifyNoInteractions(sms, whatsApp);
    }
}

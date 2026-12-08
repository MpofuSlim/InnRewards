package com.innbucks.loyaltyservice.integration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * {@link NotificationGateway#sendNow}: the voucher-list queue's send (V73).
 * Same channel order as every other send, but the OUTCOME comes back to the
 * caller, which records it on the line, instead of being logged and dropped.
 */
class NotificationGatewaySendNowTest {

    private static final String PHONE = "+263771234567";

    private SmsNotificationClient sms;
    private WhatsAppNotificationClient whatsApp;
    private NotificationGateway gateway;

    @BeforeEach
    void setUp() {
        sms = mock(SmsNotificationClient.class);
        whatsApp = mock(WhatsAppNotificationClient.class);
        gateway = new NotificationGateway(sms, whatsApp,
                mock(com.innbucks.loyaltyservice.repository.MerchantRepository.class));
    }

    @Test
    void whatsAppTakesIt_andSmsIsNotTouched() {
        assertThat(gateway.sendNow(PHONE, "hello", "VOUCHER-LIST-1")).isEqualTo(NotificationGateway.SentVia.WHATSAPP);
        verify(whatsApp).sendCustomNotification(PHONE, "hello");
        verify(sms, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void whatsAppFails_smsTakesIt() {
        doThrow(new NotificationDeliveryException("WhatsApp gateway rejected the message: HTTP 429"))
                .when(whatsApp).sendCustomNotification(anyString(), anyString());
        assertThat(gateway.sendNow(PHONE, "hello", "VOUCHER-LIST-1")).isEqualTo(NotificationGateway.SentVia.SMS);
        verify(sms).sendSms(PHONE, "hello", "VOUCHER-LIST-1");
    }

    @Test
    void bothFail_theCallerIsToldWhy_withBothReasons() {
        doThrow(new NotificationDeliveryException("WhatsApp gateway rejected the message: HTTP 429"))
                .when(whatsApp).sendCustomNotification(anyString(), anyString());
        doThrow(new NotificationDeliveryException("Notification API rejected SMS: HTTP 503"))
                .when(sms).sendSms(anyString(), anyString(), anyString());
        assertThatThrownBy(() -> gateway.sendNow(PHONE, "hello", "VOUCHER-LIST-1"))
                .isInstanceOf(NotificationDeliveryException.class)
                .hasMessage("WhatsApp: WhatsApp gateway rejected the message: HTTP 429; "
                        + "SMS: Notification API rejected SMS: HTTP 503");
    }

    @Test
    void nothingToSend_isRefusedWithoutCallingEitherChannel() {
        assertThatThrownBy(() -> gateway.sendNow(" ", "hello", "r")).isInstanceOf(NotificationDeliveryException.class);
        assertThatThrownBy(() -> gateway.sendNow(PHONE, null, "r")).isInstanceOf(NotificationDeliveryException.class);
        verifyNoInteractions(whatsApp, sms);
    }
}

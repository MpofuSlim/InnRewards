package com.innbucks.loyaltyservice.util;

import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.integration.SmsNotificationClient;
import com.innbucks.loyaltyservice.integration.WhatsAppNotificationClient;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Business names in customer messages (2026-12-16): a new merchant or shop name
 * that reads as a link is refused; an existing one is left out of the message,
 * and a long one shortened, while the stored name is never changed.
 */
class MessageNamesTest {

    @Test
    void aPlainName_isPrintedAsItIs() {
        assertThat(MessageNames.forMessage("  Pizza Inn  ")).isEqualTo("Pizza Inn");
    }

    @Test
    void aNameThatReadsAsALink_isLeftOut() {
        assertThat(MessageNames.forMessage("Win big at evil.example.com")).isNull();
        assertThat(MessageNames.forMessage("www.cheap-points")).isNull();
        assertThat(MessageNames.forMessage("https://x")).isNull();
        assertThat(MessageNames.forMessage(" ")).isNull();
        assertThat(MessageNames.forMessage(null)).isNull();
    }

    @Test
    void aLongName_isCutAtAWordBefore40Characters() {
        String name = "Chicken Inn Westgate Shopping Centre Food Court Branch";
        String printed = MessageNames.forMessage(name);
        assertThat(printed).isEqualTo("Chicken Inn Westgate Shopping Centre");
        assertThat(printed.length()).isLessThanOrEqualTo(40);
        assertThat(MessageNames.forMessage("X".repeat(200))).isEqualTo("X".repeat(40));
    }

    @Test
    void aNewBusinessName_withALink_isRefused_inTheValidationShape() {
        assertThatThrownBy(() -> PersonNames.refuseLink("name", "Visit evil.co.zw now"))
                .isInstanceOfSatisfying(LoyaltyDataException.class, e -> {
                    assertThat(e.getMessage()).isEqualTo("Validation failed");
                    assertThat(e.getData()).isEqualTo(Map.of("name", "can't contain a link or a web address"));
                });
        assertThatCode(() -> PersonNames.refuseLink("name", "Chicken Inn Westgate Shopping Centre Food Court"))
                .as("only the link rule: a business name keeps its own length").doesNotThrowAnyException();
        assertThatCode(() -> PersonNames.refuseLink("name", null)).doesNotThrowAnyException();
    }

    @Test
    void aVoucherMessage_leavesOutAStoredLinkName() {
        SmsNotificationClient sms = mock(SmsNotificationClient.class);
        WhatsAppNotificationClient whatsApp = mock(WhatsAppNotificationClient.class);
        MerchantRepository merchants = mock(MerchantRepository.class);
        Merchant m = new Merchant();
        m.setName("Claim your prize at win.example.com");
        when(merchants.findById(any())).thenReturn(Optional.of(m));
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setMerchantId(UUID.randomUUID());
        v.setCode("4829137605128368");
        v.setValue(new BigDecimal("5"));
        v.setCurrency("USD");

        new NotificationGateway(sms, whatsApp, merchants).deliver(v, "+263771234567");

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(whatsApp).sendCustomNotification(eq("+263771234567"), text.capture());
        assertThat(text.getValue()).doesNotContain("example").contains("Show this code at checkout to redeem.");
        assertThat(m.getName()).as("the stored name is unchanged").isEqualTo("Claim your prize at win.example.com");
    }

    @Test
    void theGuestCheckoutMessage_saysOurShop_forAStoredLinkName() {
        SmsNotificationClient sms = mock(SmsNotificationClient.class);
        WhatsAppNotificationClient whatsApp = mock(WhatsAppNotificationClient.class);
        new GuestCheckoutNotifier(sms, whatsApp).notifyPointsEarned("go to promo.xyz", "+263771234567",
                BigDecimal.TEN, BigDecimal.TEN);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(sms).sendSms(eq("+263771234567"), text.capture(), any());
        assertThat(text.getValue()).startsWith("Thanks for shopping at our shop.");
    }
}

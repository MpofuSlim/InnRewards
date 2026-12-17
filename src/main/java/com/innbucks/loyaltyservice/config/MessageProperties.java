package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;

/**
 * {@code loyalty.messages.*}: what bounds the customer messages (SMS / WhatsApp)
 * loyalty sends, so a bot cannot make InnBucks message any number it likes, as
 * often as it likes (2026-12-16, "Messages a bot can make us send are bounded"
 * in CLAUDE.md).
 *
 * <p>Fields are BOXED with defaults applied here, so a missing key never binds
 * as 0 (which would switch a budget off).
 *
 * @param localMobileOnly {@code LOYALTY_MESSAGES_LOCAL_MOBILE_ONLY} (default true): a
 *                        message goes only to a mobile number of this cell's country;
 *                        any other recipient is skipped and counted. False sends to
 *                        any valid number again (the rollback lever).
 * @param recipientBudget {@code LOYALTY_MESSAGES_RECIPIENT_BUDGET} (default 20): the most
 *                        messages one phone number is sent within {@code window};
 *                        0 = no budget.
 * @param merchantBudget  {@code LOYALTY_MESSAGES_MERCHANT_BUDGET} (default 10000): the most
 *                        messages one merchant's activity makes us send within
 *                        {@code window}; 0 = no budget.
 * @param window          {@code LOYALTY_MESSAGES_BUDGET_WINDOW} (default 24h): how long a
 *                        budget lasts from its first message (a fixed window, kept in
 *                        Redis with that TTL).
 */
@ConfigurationProperties("loyalty.messages")
public record MessageProperties(Boolean localMobileOnly, Integer recipientBudget, Integer merchantBudget,
                                Duration window) {

    @ConstructorBinding
    public MessageProperties {
        localMobileOnly = localMobileOnly == null ? Boolean.TRUE : localMobileOnly;
        recipientBudget = recipientBudget == null ? 20 : recipientBudget;
        merchantBudget = merchantBudget == null ? 10000 : merchantBudget;
        window = window == null ? Duration.ofHours(24) : window;
        if (recipientBudget < 0 || merchantBudget < 0) {
            throw new IllegalArgumentException(
                    "loyalty.messages.recipient-budget and merchant-budget must be 0 (off) or more");
        }
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("loyalty.messages.window must be positive");
        }
    }

    /** Every default: local mobiles only, 20 a phone and 10000 a merchant a day. */
    public static MessageProperties defaults() {
        return new MessageProperties(null, null, null, null);
    }
}

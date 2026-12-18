package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({LoyaltyProperties.class, VoucherGuardProperties.class, SupportProperties.class,
        VoucherPartnerProperties.class, TransferProperties.class, TillPresenceProperties.class,
        IssuanceProperties.class, MessageProperties.class, LookupLimitProperties.class,
        QrLimitProperties.class, CapacityProperties.class, VoucherActionLimitProperties.class})
public class LoyaltyConfig {
}

package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds {@code loyalty.kill-switches.*} ("Kill switches that act" in CLAUDE.md). */
@Configuration
@EnableConfigurationProperties(KillSwitchProperties.class)
public class KillSwitchConfig {
}

package com.innbucks.loyaltyservice.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FC-81: a short or low-variety secret is logged by NAME and counted, and the
 * service still starts; only what was already refused before FC-81 refuses to
 * boot. No log line carries a secret's value or its length.
 */
class ProductionSecretsGuardWeakSecretsTest {

    private static final String STRONG = "Zq3vK9mT1xW7pB4nR8sY2cF6hJ0dL5gA";

    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void attach() {
        logger = (Logger) LoggerFactory.getLogger(ProductionSecretsGuard.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    private static MockEnvironment strongProd() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("jwt.secret", STRONG);
        env.setProperty("innbucks.internal-api-token", STRONG);
        env.setProperty("loyalty.voucher.secret", STRONG);
        env.setProperty("loyalty.qr.secret", STRONG);
        env.setProperty("whatsapp.api-key", "abcdefghijklmnop");
        env.setProperty("loyalty.registration.partner.key", "");
        env.setProperty("spring.data.redis.password", "R3d1s-p4ssw0rd-xyz");
        return env;
    }

    @Test
    void strongSecrets_boot_andEveryGaugeReadsZero() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new ProductionSecretsGuard(strongProd(), meters).verifyNoPlaceholderSecrets();
        assertThat(meters.find(ProductionSecretsGuard.WEAK_SECRET_METER).gauges()).hasSize(7)
                .allSatisfy(g -> assertThat(g.value()).isZero());
    }

    @Test
    void aShortOrRepetitiveSecret_isLoggedAndCounted_butStillBoots() {
        MockEnvironment env = strongProd();
        String shortValue = "only-twenty-chars-xx";
        env.setProperty("loyalty.voucher.secret", shortValue);
        env.setProperty("loyalty.qr.secret", "a".repeat(40));
        env.setProperty("innbucks.internal-api-token", "abcabcabcabcabcabcabcabcabcabcabcabc");
        env.setProperty("whatsapp.api-key", "short");
        env.setProperty("spring.data.redis.password", "redis");
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        ProductionSecretsGuard guard = new ProductionSecretsGuard(env, meters);
        guard.verifyNoPlaceholderSecrets();

        assertThat(guard.reportWeakSecrets()).containsExactly("innbucks.internal-api-token",
                "loyalty.voucher.secret", "loyalty.qr.secret", "whatsapp.api-key", "spring.data.redis.password");
        assertThat(meters.get(ProductionSecretsGuard.WEAK_SECRET_METER).tag("key", "loyalty.voucher.secret")
                .gauge().value()).isEqualTo(1);
        assertThat(meters.get(ProductionSecretsGuard.WEAK_SECRET_METER).tag("key", "jwt.secret")
                .gauge().value()).isZero();
        assertThat(appender.list).filteredOn(e -> e.getLevel().toString().equals("ERROR"))
                .extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(m -> assertThat(m).startsWith("SECRET WEAK: loyalty.voucher.secret is shorter than 32"))
                .allSatisfy(m -> assertThat(m).doesNotContain(shortValue).doesNotContain("aaaaaaaaaa")
                        .doesNotContain("redis ").doesNotContain(String.valueOf(shortValue.length())));
    }

    @Test
    void aBlankKeyThatMeansOff_isNotWeak() {
        assertThat(ProductionSecretsGuard.weakness("whatsapp.api-key", "", 16)).isNull();
        assertThat(ProductionSecretsGuard.weakness("loyalty.registration.partner.key", null, 32)).isNull();
        assertThat(ProductionSecretsGuard.weakness("loyalty.voucher.secret", "", 32)).isEqualTo("is blank");
    }

    @Test
    void whatWasRefusedBefore_isStillRefused() {
        MockEnvironment placeholder = strongProd();
        placeholder.setProperty("loyalty.qr.secret", "change-me-qr-secret-change-me-qr-secret-change-me");
        assertThatThrownBy(() -> new ProductionSecretsGuard(placeholder).verifyNoPlaceholderSecrets())
                .isInstanceOf(IllegalStateException.class);

        MockEnvironment shortJwt = strongProd();
        shortJwt.setProperty("jwt.secret", "too-short-jwt");
        assertThatThrownBy(() -> new ProductionSecretsGuard(shortJwt).verifyNoPlaceholderSecrets())
                .isInstanceOf(IllegalStateException.class);

        MockEnvironment blankRedis = strongProd();
        blankRedis.setProperty("spring.data.redis.password", "");
        assertThatThrownBy(() -> new ProductionSecretsGuard(blankRedis).verifyNoPlaceholderSecrets())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aNonDeploymentProfile_checksNothing() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("test");
        env.setProperty("loyalty.voucher.secret", "x");
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new ProductionSecretsGuard(env, meters).verifyNoPlaceholderSecrets();
        assertThat(meters.find(ProductionSecretsGuard.WEAK_SECRET_METER).gauges()).isEmpty();
    }
}

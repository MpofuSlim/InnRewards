package com.innbucks.loyaltyservice.exception;

import com.innbucks.loyaltyservice.config.HttpAccessLogFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 403s and domain refusals are counted on {@code loyalty.http.refused{status,
 * code}} with bounded labels, and named on the access line (2026-12-18).
 */
class RefusalMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/loyalty/x");
    private GlobalExceptionHandler handler;

    @BeforeEach
    void setUp() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        handler = new GlobalExceptionHandler();
        handler.setRefusalMetrics(new RefusalMetrics(registry));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void thePermissionRefusal_isRegisteredAtZero() {
        assertThat(count("403", "403 FORBIDDEN")).isZero();
    }

    @Test
    void aPreAuthorize403_isCounted_andNamedOnTheAccessLine() {
        handler.handle(new AccessDeniedException("denied"));
        assertThat(count("403", "403 FORBIDDEN")).isEqualTo(1);
        assertThat(request.getAttribute(HttpAccessLogFilter.REFUSAL_CODE_ATTRIBUTE)).isEqualTo("403_FORBIDDEN");
    }

    @Test
    void aDomainRefusal_isCountedByItsCode() {
        handler.handle(LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "You can only act on merchants you administer."));
        handler.handle(LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "You can only act on merchants you administer."));
        handler.handle(new TooManyRequestsException(TooManyRequestsException.REVOKE_LIMIT_EXCEEDED, "m", 10));
        assertThat(count("403", "NOT_MERCHANT_OWNER")).isEqualTo(2);
        assertThat(count("429", "REVOKE_LIMIT_EXCEEDED")).isEqualTo(1);
        assertThat(request.getAttribute(HttpAccessLogFilter.REFUSAL_CODE_ATTRIBUTE)).isEqualTo("REVOKE_LIMIT_EXCEEDED");
    }

    @Test
    void aCodeThatIsNotAPlainToken_isOther_neverFreeText() {
        handler.handle(LoyaltyException.badRequest("weird code: with <stuff>", "m"));
        assertThat(count("400", "other")).isEqualTo(1);
        assertThat(RefusalMetrics.label(null)).isEqualTo("other");
        assertThat(RefusalMetrics.label("x".repeat(49))).isEqualTo("other");
    }

    @Test
    void theSeriesAreCapped_soNoCallerCanGrowThem() {
        RefusalMetrics metrics = new RefusalMetrics(registry);
        for (int i = 0; i < RefusalMetrics.MAX_CODES + 50; i++) {
            metrics.refused(HttpStatus.BAD_REQUEST, "CODE_" + i);
        }
        assertThat(registry.find(RefusalMetrics.METRIC).counters()).hasSizeLessThanOrEqualTo(RefusalMetrics.MAX_CODES + 2);
        assertThat(count("400", "other")).isPositive();
    }

    @Test
    void aHandlerBuiltByHand_countsNothing_andNeverThrows() {
        GlobalExceptionHandler bare = new GlobalExceptionHandler();
        assertThatCode(() -> bare.handle(LoyaltyException.forbidden("X", "y"))).doesNotThrowAnyException();
        RequestContextHolder.resetRequestAttributes();
        assertThatCode(() -> new RefusalMetrics(registry).refused(null, "X")).doesNotThrowAnyException();
    }

    private double count(String status, String code) {
        var c = registry.find(RefusalMetrics.METRIC).tag("status", status).tag("code", code).counter();
        return c == null ? -1 : c.count();
    }
}

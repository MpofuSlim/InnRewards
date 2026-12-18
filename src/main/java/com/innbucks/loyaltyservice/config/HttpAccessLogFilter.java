package com.innbucks.loyaltyservice.config;

import com.innbucks.loyaltyservice.security.CallerSummary;
import com.innbucks.loyaltyservice.security.IpLiterals;
import com.innbucks.loyaltyservice.util.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Logs every inbound HTTP request and its response (status + duration).
 * Sits just after CorrelationIdFilter so log lines carry the traceId MDC.
 * Skips noisy actuator/swagger paths.
 *
 * <p><b>One INFO line per request, written when it completes</b> (2026-12-18,
 * "See who did it" in CLAUDE.md): method, masked path, status, duration, the
 * caller ({@link CallerSummary}: kind, a stable non-secret id, the token's shop
 * and merchant), the client address from nginx's {@code X-Real-IP} (never
 * {@code X-Forwarded-For}; parsed as a literal, never resolved:
 * {@link IpLiterals#realIp}), a cleaned user agent, and, on a refusal the
 * exception handler answered, its {@code code} ({@link #REFUSAL_CODE_ATTRIBUTE}).
 * The request-start line is DEBUG: two INFO lines per request doubled the log
 * volume and said nothing the completion line does not.
 *
 * <p><b>Response body logging is OFF by default.</b> The loyalty domain
 * carries financial PII (phone numbers, voucher codes, balances) which
 * must not land in stdout. Flip {@code logging.access.bodies=true} only
 * in local dev when debugging a specific call — never in prod. When the
 * flag is off the filter skips response wrapping entirely (zero per-
 * request overhead).
 */
@Configuration
@Slf4j
public class HttpAccessLogFilter {

    private static final Set<String> SKIP_PREFIXES = Set.of(
            "/actuator", "/swagger-ui", "/v3/api-docs", "/h2-console", "/favicon.ico"
    );

    /**
     * The {@code code} of a refusal the exception handler answered, set by
     * {@code GlobalExceptionHandler} and printed on the access line.
     */
    public static final String REFUSAL_CODE_ATTRIBUTE = HttpAccessLogFilter.class.getName() + ".refusalCode";

    /** The longest user agent printed; the rest is cut. */
    static final int MAX_USER_AGENT = 120;

    /** Toggle response-body logging at runtime. Default OFF (prod-safe). */
    @Value("${logging.access.bodies:false}")
    private boolean logBodies;

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> httpAccessLogFilterRegistration() {
        final boolean bodies = this.logBodies;
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>();
        reg.setFilter(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                String path = request.getRequestURI();
                // Skipped by the decoded path Spring matches (FC-81); the line
                // itself prints the raw path, masked on its decoded segments.
                if (skip(RequestPaths.applicationPath(request))) {
                    chain.doFilter(request, response);
                    return;
                }
                long start = System.currentTimeMillis();
                String method = request.getMethod();
                // Personal data and every voucher code are masked: a code is a
                // bearer credential, and /vouchers/codes/{code}/viewed, the
                // voucher detail by code and the report's ?q= all carry one.
                String fullPath = RequestPaths.forLog(path, request.getQueryString());
                log.debug(">> {} {}", method, fullPath);

                if (!bodies) {
                    // Fast path: no response wrapping, no body materialisation.
                    try {
                        chain.doFilter(request, response);
                    } finally {
                        long ms = System.currentTimeMillis() - start;
                        log.info("<< {} {} status={} duration={}ms {}",
                                method, fullPath, response.getStatus(), ms, who(request));
                    }
                    return;
                }

                // Debug-only branch: wrap the response so we can serialise the body
                // back into the log line. Costs an extra buffer per request — fine
                // for local debugging, not for production.
                ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
                try {
                    chain.doFilter(request, wrapped);
                } finally {
                    long ms = System.currentTimeMillis() - start;
                    byte[] body = wrapped.getContentAsByteArray();
                    String snippet = body.length == 0 ? "" :
                            new String(body, StandardCharsets.UTF_8);
                    if (snippet.length() > 500) snippet = snippet.substring(0, 500) + "...";
                    log.info("<< {} {} status={} duration={}ms {}{}",
                            method, fullPath, wrapped.getStatus(), ms, who(request),
                            snippet.isEmpty() ? "" : " body=" + snippet);
                    wrapped.copyBodyToResponse();
                }
            }
        });
        // Just after CorrelationIdFilter (HIGHEST_PRECEDENCE) so traceId is in MDC.
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        reg.addUrlPatterns("/*");
        return reg;
    }

    /**
     * The caller part of the line: {@code caller=<kind> caller_id=<id|-> shop=<id|->
     * merchant=<id|-> ip=<address|-> [code=<code>] ua="<agent>"}. Never throws:
     * a log line must not fail a request.
     */
    static String who(HttpServletRequest request) {
        try {
            CallerSummary c = CallerSummary.of(request);
            StringBuilder b = new StringBuilder(160)
                    .append("caller=").append(c.kind().tag())
                    .append(" caller_id=").append(orDash(c.id()))
                    .append(" shop=").append(orDash(c.shopId()))
                    .append(" merchant=").append(orDash(c.merchantId()))
                    .append(" ip=").append(IpLiterals.realIp(request).map(InetAddress::getHostAddress).orElse("-"));
            Object code = request.getAttribute(REFUSAL_CODE_ATTRIBUTE);
            if (code != null) {
                b.append(" code=").append(code);
            }
            return b.append(" ua=\"").append(userAgent(request.getHeader("User-Agent"))).append('"').toString();
        } catch (RuntimeException e) {
            return "caller=unknown";
        }
    }

    /**
     * The user agent as printable ASCII only (a quote, a backslash or any
     * control character becomes {@code ?}), cut at {@link #MAX_USER_AGENT}: it
     * is the caller's own text, so it must not forge or break a line.
     */
    static String userAgent(String raw) {
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        String s = raw.strip();
        StringBuilder b = new StringBuilder(Math.min(s.length(), MAX_USER_AGENT));
        for (int i = 0; i < s.length() && b.length() < MAX_USER_AGENT; i++) {
            char ch = s.charAt(i);
            b.append(ch >= 0x20 && ch < 0x7f && ch != '"' && ch != '\\' ? ch : '?');
        }
        return b.toString();
    }

    private static String orDash(Object value) {
        return value == null ? "-" : value.toString();
    }

    private static boolean skip(String path) {
        for (String p : SKIP_PREFIXES) if (path.startsWith(p)) return true;
        return false;
    }
}

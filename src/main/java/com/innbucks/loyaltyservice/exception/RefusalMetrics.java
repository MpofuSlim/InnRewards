package com.innbucks.loyaltyservice.exception;

import com.innbucks.loyaltyservice.config.HttpAccessLogFilter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Every refusal the exception handler answers with a code — a 403 from
 * {@code @PreAuthorize}, a domain refusal ({@link LoyaltyException} and its
 * subclasses), a 429 — is counted on {@code loyalty.http.refused{status, code}}
 * and named on the request's access line ({@code code=...}) (2026-12-18, "See
 * who did it" in CLAUDE.md). Before, a 403 or a domain refusal was neither
 * logged nor counted: a bot walking ids drew a status column and nothing else.
 *
 * <p><b>Bounded labels.</b> {@code code} is the error code the service threw
 * (constants in the code base), never a message. A code that is not a plain
 * token ({@link #CODE_SHAPE}) is counted as {@code other}, and so is every new
 * code past {@link #MAX_CODES} distinct ones, so the series can never grow
 * with what a caller sends. {@code status} is the HTTP status number.
 *
 * <p>Never throws: counting a refusal must not change the refusal.
 */
@Component
public class RefusalMetrics {

    static final String METRIC = "loyalty.http.refused";
    static final String OTHER = "other";
    static final int MAX_CODES = 300;
    static final Pattern CODE_SHAPE = Pattern.compile("[A-Za-z0-9_ ]{1,48}");

    /** Counts nothing and names nothing: a handler built by hand in a unit test. */
    static final RefusalMetrics NONE = new RefusalMetrics((MeterRegistry) null);

    private final MeterRegistry meters;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    @Autowired
    public RefusalMetrics(ObjectProvider<MeterRegistry> meters) {
        this(meters.getIfAvailable());
    }

    RefusalMetrics(MeterRegistry meters) {
        this.meters = meters;
        if (meters != null) {
            // Registered at 0: increase() cannot see a series' first sample. The
            // permission refusal is the one every bot walking endpoints meets.
            counter("403", "403 FORBIDDEN");
        }
    }

    /** A refusal was answered: count it, and put its code on the access line. */
    public void refused(HttpStatusCode status, String code) {
        try {
            String label = label(code);
            RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
            if (attributes != null) {
                attributes.setAttribute(HttpAccessLogFilter.REFUSAL_CODE_ATTRIBUTE, label.replace(' ', '_'),
                        RequestAttributes.SCOPE_REQUEST);
            }
            if (meters != null) {
                Counter c = counter(status == null ? "0" : Integer.toString(status.value()), label);
                if (c != null) {
                    c.increment();
                }
            }
        } catch (RuntimeException ignored) {
            // A metric or a log attribute never changes the answer.
        }
    }

    /** The code as a label: a plain token, else {@link #OTHER}. */
    static String label(String code) {
        return code != null && CODE_SHAPE.matcher(code).matches() ? code : OTHER;
    }

    private Counter counter(String status, String code) {
        String key = status + "|" + code;
        Counter existing = counters.get(key);
        if (existing != null) {
            return existing;
        }
        if (counters.size() >= MAX_CODES) {
            key = status + "|" + OTHER;
            code = OTHER;
        }
        String finalCode = code;
        return counters.computeIfAbsent(key, k -> Counter.builder(METRIC)
                .description("Requests the exception handler refused, by HTTP status and the error code thrown")
                .tag("status", status)
                .tag("code", finalCode)
                .register(meters));
    }
}

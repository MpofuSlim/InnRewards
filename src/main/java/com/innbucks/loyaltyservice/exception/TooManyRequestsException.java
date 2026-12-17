package com.innbucks.loyaltyservice.exception;

import org.springframework.http.HttpStatus;

/**
 * A per-caller limit refused this request for now (2026-12-17): too many
 * customer lookups ({@link #LOOKUP_LIMIT_EXCEEDED}, and its lowercase twin on
 * the support surface), or too many QR codes waiting to be scanned
 * ({@link #QR_LIMIT_REACHED}). Rendered as {@code 429} with a
 * {@code Retry-After} header, {@code Cache-Control: no-store} and
 * {@code data.retryAfterSeconds} by {@code GlobalExceptionHandler}, the shape
 * of the voucher-guess lockout.
 */
public class TooManyRequestsException extends LoyaltyException {

    public static final String LOOKUP_LIMIT_EXCEEDED = "LOOKUP_LIMIT_EXCEEDED";
    /** The support surface's codes are lowercase (its shared contract's style). */
    public static final String SUPPORT_LOOKUP_LIMIT_EXCEEDED = "lookup_limit_exceeded";
    public static final String LOOKUP_LIMIT_MESSAGE =
            "Too many customer lookups from this account. Please try again later.";

    public static final String QR_LIMIT_REACHED = "QR_LIMIT_REACHED";
    public static final String QR_LIMIT_MESSAGE =
            "You have too many QR codes waiting to be scanned. Use one or let it expire, then try again.";

    private final long retryAfterSeconds;

    public TooManyRequestsException(String code, String message, long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, code, message);
        // Never 0: "Retry-After: 0" invites an immediate retry that will be refused.
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}

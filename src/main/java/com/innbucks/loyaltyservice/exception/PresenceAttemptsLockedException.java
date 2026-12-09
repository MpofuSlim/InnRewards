package com.innbucks.loyaltyservice.exception;

import org.springframework.http.HttpStatus;

/**
 * Too many wrong customer presence codes were tried at a till (or at its shop)
 * and presence codes are locked there for a while. Rendered as {@code 429} with
 * a {@code Retry-After} header and {@code data.retryAfterSeconds} by
 * {@code GlobalExceptionHandler}, like the voucher-guess lockout.
 *
 * <p>The message is the same whether the till or the shop tripped the lock, so
 * the answer never says which identity is being watched.
 */
public class PresenceAttemptsLockedException extends LoyaltyException {

    public static final String CODE = "PRESENCE_ATTEMPTS_LOCKED";
    public static final String MESSAGE =
            "Too many incorrect presence codes were tried. Please wait and try again later.";

    private final long retryAfterSeconds;

    public PresenceAttemptsLockedException(long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, CODE, MESSAGE);
        // Never 0: "Retry-After: 0" invites an immediate retry that will be refused.
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}

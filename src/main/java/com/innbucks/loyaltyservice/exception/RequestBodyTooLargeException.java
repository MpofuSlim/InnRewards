package com.innbucks.loyaltyservice.exception;

import java.io.IOException;

/**
 * A request body that went past {@code loyalty.http.max-request-body-bytes}
 * while it was being read (FC-81). Thrown by the counting stream
 * {@code RequestBodyLimitFilter} puts on a body with no declared length; a body
 * that DECLARES a length over the limit is refused before a byte is read and
 * never gets here. Whoever reads the body sees an I/O error, which
 * {@code GlobalExceptionHandler} (or the filter itself, when nothing else
 * handled it) answers with the 413.
 */
public class RequestBodyTooLargeException extends IOException {

    private final long limit;

    public RequestBodyTooLargeException(long limit) {
        super("Request body exceeds " + limit + " bytes");
        this.limit = limit;
    }

    public long getLimit() {
        return limit;
    }

    /** The first {@code RequestBodyTooLargeException} in {@code t}'s cause chain, or null. */
    public static RequestBodyTooLargeException in(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof RequestBodyTooLargeException tooLarge) {
                return tooLarge;
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return null;
    }
}

package com.innbucks.loyaltyservice.exception;

import java.sql.SQLException;

/**
 * Tells a value that does not fit its column apart from a constraint clash
 * (FC-81).
 *
 * <p>Spring translates Postgres's SQLSTATE class 22 ("data exception": 22003
 * numeric value out of range, 22001 string too long) into the same
 * {@code DataIntegrityViolationException} as a unique-index violation. The
 * earn and burn paths read every such exception as a reused reference, so an
 * amount whose points overflowed {@code NUMERIC(19,4)} was answered
 * {@code 409 DUPLICATE_REFERENCE} "transaction with this merchant reference
 * already exists": a till retrying with a fresh reference got the same, and
 * nobody was told the number was the problem.
 */
public final class DataIntegrity {

    /** The answer to a value too large for its column: {@code 400 BAD_REQUEST}. */
    public static final String VALUE_OUT_OF_RANGE_MESSAGE =
            "A number in this request is too large to record. Check the amount and try again.";

    private DataIntegrity() {
    }

    /** True when {@code e}'s SQL cause is a data exception (SQLSTATE class 22). */
    public static boolean isValueOutOfRange(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("22")) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    /** Rethrows {@code e} when it is a value out of range, so no caller reads it as a reference clash. */
    public static void rethrowIfValueOutOfRange(RuntimeException e) {
        if (isValueOutOfRange(e)) {
            throw e;
        }
    }
}

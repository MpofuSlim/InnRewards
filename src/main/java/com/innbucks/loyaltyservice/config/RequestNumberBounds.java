package com.innbucks.loyaltyservice.config;

import java.math.BigDecimal;

/**
 * The largest decimal number any request may carry (FC-81).
 *
 * <p>A JSON number is parsed cheaply whatever its exponent: {@code 1e100000000}
 * is one digit and a scale of minus a hundred million. The cost comes at the
 * first rounding ({@code setScale}, a compare across scales, a multiplication by
 * a rate): Java builds a power of ten with that many digits, and a request thread
 * was busy for minutes while the heap filled (measured: {@code 1e10000000} took
 * 4 s, {@code 1e100000000} more than 95 s). So every {@link BigDecimal} read from
 * a request body is checked here, at deserialisation, before any arithmetic:
 *
 * <ul>
 *   <li><b>at most {@value #MAX_INTEGER_DIGITS} digits before the decimal
 *       point</b> (below 1,000,000,000,000). Every money and points column is
 *       {@code NUMERIC(19,4)} or {@code NUMERIC(19,6)}, 15 or 13 integer digits;
 *       twelve leaves room for a rate or a multiplier to work on the value
 *       without overflowing the column, and is still far above any real amount
 *       (a ZWG till total, a USD voucher, a points balance);</li>
 *   <li><b>at most {@value #MAX_DECIMAL_PLACES} decimal places as written.</b>
 *       Money carries 2 to 4, points 4, rates 6; eighteen accepts any of them
 *       with trailing zeros to spare and still bounds the scale a rounding works
 *       from.</li>
 * </ul>
 *
 * <p>Together they also bound the precision (at most 30 significant digits), so
 * nothing downstream can meet a number that is expensive to round, compare or
 * store. A number outside them is the bean-validation answer, {@code 400
 * "Validation failed"} with the field in {@code data} and {@link #MESSAGE}.
 */
public final class RequestNumberBounds {

    /** Digits before the decimal point: the value is below {@code 10^12}. */
    public static final int MAX_INTEGER_DIGITS = 12;

    /** Decimal places as written, trailing zeros included. */
    public static final int MAX_DECIMAL_PLACES = 18;

    /** The field message of a refused number. */
    public static final String MESSAGE =
            "must be smaller than 1000000000000, with at most 18 decimal places";

    private RequestNumberBounds() {
    }

    /**
     * True when {@code value} is inside both bounds. Costs two int reads and a
     * subtraction: it never rounds, strips or compares the value.
     */
    public static boolean withinBounds(BigDecimal value) {
        if (value == null) {
            return true;
        }
        int scale = value.scale();
        if (scale > MAX_DECIMAL_PLACES) {
            return false;
        }
        // precision - scale is the number of digits before the point for a
        // value of 1 or more, and at most 0 below 1. scale may be very negative
        // (1E+100000000), so widen before subtracting.
        long integerDigits = (long) value.precision() - (long) scale;
        return integerDigits <= MAX_INTEGER_DIGITS;
    }
}

package com.innbucks.loyaltyservice.exception;

import com.innbucks.loyaltyservice.config.RequestNumberBounds;
import com.innbucks.loyaltyservice.config.RequestNumberJacksonConfig;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Turns a number refused by {@link RequestNumberBounds} back into the
 * bean-validation answer's {@code data}: {@code {"<field>": RequestNumberBounds.MESSAGE}},
 * the field written the way bean validation writes it ({@code amount},
 * {@code customer.amount}, {@code lines[2].amount}) (FC-81).
 */
public final class OutOfRangeNumbers {

    private OutOfRangeNumbers() {
    }

    /** {@code data} for the refused number in {@code t}'s causes, or null when there is none. */
    public static Map<String, String> fieldErrors(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof RequestNumberJacksonConfig.NumberOutOfRangeException e) {
                return Map.of(path(e.getPath(), r -> r.getPropertyName(), r -> r.getIndex()),
                        RequestNumberBounds.MESSAGE);
            }
            if (c instanceof RequestNumberJacksonConfig.Jackson2NumberOutOfRangeException e) {
                return Map.of(path(e.getPath(), r -> r.getFieldName(), r -> r.getIndex()),
                        RequestNumberBounds.MESSAGE);
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return null;
    }

    private static <R> String path(List<R> refs, Function<R, String> name, Function<R, Integer> index) {
        StringBuilder out = new StringBuilder();
        for (R ref : refs) {
            String field = name.apply(ref);
            if (field != null) {
                if (!out.isEmpty()) {
                    out.append('.');
                }
                out.append(field);
            } else if (index.apply(ref) >= 0) {
                out.append('[').append(index.apply(ref)).append(']');
            }
        }
        return out.isEmpty() ? "body" : out.toString();
    }
}

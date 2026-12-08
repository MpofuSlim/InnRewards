package com.innbucks.loyaltyservice.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

/**
 * Registers the {@link RequestNumberBounds} check on every {@link BigDecimal}
 * the service reads from JSON, in BOTH Jackson generations (FC-81):
 *
 * <ul>
 *   <li>Jackson 3 ({@code tools.jackson}) is what Spring MVC reads every request
 *       body with. Boot adds every {@code JacksonModule} bean to its mapper.</li>
 *   <li>Jackson 2 ({@code com.fasterxml}) is the {@code ObjectMapper} bean the
 *       partner voucher API turns its signed payload into a request with
 *       ({@code PartnerVoucherController.read}). Boot adds every Jackson 2
 *       {@code Module} bean to that mapper.</li>
 * </ul>
 *
 * <p>Each deserializer is the library's own {@code BigDecimal} reader, then the
 * bound: what it accepts is unchanged, so every valid request reads exactly as
 * before. A refused number is an {@code InvalidFormatException} subtype Jackson
 * puts the field path on, which {@code GlobalExceptionHandler} (and the partner
 * controller) turn into {@code 400 "Validation failed"} with that field in
 * {@code data}.
 *
 * <p>Jackson's own {@code StreamReadConstraints.maxNumberLength} (1000 characters
 * by default) is left as it is: it bounds how long a literal is, never its
 * exponent, and anything over 30 significant digits is refused here anyway, with
 * the field named rather than as an unreadable body.
 */
@Configuration
public class RequestNumberJacksonConfig {

    @Bean
    public tools.jackson.databind.JacksonModule boundedBigDecimalModule() {
        return new tools.jackson.databind.module.SimpleModule("loyalty-request-number-bounds")
                .addDeserializer(BigDecimal.class, new BoundedBigDecimalDeserializer());
    }

    @Bean
    public com.fasterxml.jackson.databind.Module boundedBigDecimalJackson2Module() {
        return new com.fasterxml.jackson.databind.module.SimpleModule("loyalty-request-number-bounds")
                .addDeserializer(BigDecimal.class, new BoundedBigDecimalJackson2Deserializer());
    }

    /** A {@code BigDecimal} outside {@link RequestNumberBounds}, read by Jackson 3. */
    public static final class NumberOutOfRangeException extends tools.jackson.databind.exc.InvalidFormatException {
        NumberOutOfRangeException(tools.jackson.core.JsonParser p) {
            super(p, "Number out of range: " + RequestNumberBounds.MESSAGE, null, BigDecimal.class);
        }
    }

    /** A {@code BigDecimal} outside {@link RequestNumberBounds}, read by Jackson 2. */
    public static final class Jackson2NumberOutOfRangeException
            extends com.fasterxml.jackson.databind.exc.InvalidFormatException {
        Jackson2NumberOutOfRangeException(com.fasterxml.jackson.core.JsonParser p) {
            super(p, "Number out of range: " + RequestNumberBounds.MESSAGE, null, BigDecimal.class);
        }
    }

    /** Jackson 3's {@code BigDecimal} reader, then the bound. */
    public static final class BoundedBigDecimalDeserializer
            extends tools.jackson.databind.deser.jdk.NumberDeserializers.BigDecimalDeserializer {
        @Override
        public BigDecimal deserialize(tools.jackson.core.JsonParser p,
                                      tools.jackson.databind.DeserializationContext ctxt) {
            BigDecimal value = super.deserialize(p, ctxt);
            if (!RequestNumberBounds.withinBounds(value)) {
                throw new NumberOutOfRangeException(p);
            }
            return value;
        }
    }

    /** Jackson 2's {@code BigDecimal} reader, then the bound. */
    public static final class BoundedBigDecimalJackson2Deserializer
            extends com.fasterxml.jackson.databind.deser.std.NumberDeserializers.BigDecimalDeserializer {
        @Override
        public BigDecimal deserialize(com.fasterxml.jackson.core.JsonParser p,
                                      com.fasterxml.jackson.databind.DeserializationContext ctxt)
                throws java.io.IOException {
            BigDecimal value = super.deserialize(p, ctxt);
            if (!RequestNumberBounds.withinBounds(value)) {
                throw new Jackson2NumberOutOfRangeException(p);
            }
            return value;
        }
    }
}

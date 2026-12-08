package com.innbucks.loyaltyservice.config;

import com.innbucks.loyaltyservice.exception.OutOfRangeNumbers;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * FC-81: the number bound, in both Jackson generations the service reads JSON
 * with, refuses a huge exponent at once and leaves every real amount alone.
 */
class RequestNumberBoundsTest {

    record Line(BigDecimal amount) {}

    record Body(BigDecimal amount, List<Line> lines) {}

    private static final tools.jackson.databind.json.JsonMapper JACKSON3 = tools.jackson.databind.json.JsonMapper
            .builder().addModule(new RequestNumberJacksonConfig().boundedBigDecimalModule()).build();

    private static final com.fasterxml.jackson.databind.ObjectMapper JACKSON2 =
            new com.fasterxml.jackson.databind.ObjectMapper()
                    .registerModule(new RequestNumberJacksonConfig().boundedBigDecimalJackson2Module());

    @Test
    void realAmounts_areInside() {
        for (String s : List.of("0", "0.00", "25.00", "7.0000", "26.700000", "999999999999.9999", "1E+3",
                "-5.00", "0.000000000000000001", "100.000000000000000000")) {
            assertThat(RequestNumberBounds.withinBounds(new BigDecimal(s))).as(s).isTrue();
        }
        assertThat(RequestNumberBounds.withinBounds(null)).isTrue();
    }

    @Test
    void hugeExponents_andTooManyDigits_areOutside() {
        for (String s : List.of("1e100000000", "1e-100000000", "0e100000000", "0E-20", "1000000000000",
                "1E+12", "-1000000000000.00", "0.0000000000000000001", "1e2147483647")) {
            assertThat(RequestNumberBounds.withinBounds(new BigDecimal(s))).as(s).isFalse();
        }
    }

    @Test
    void jackson3_refusesWithThePathOfTheField_atOnce() {
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertThatThrownBy(() -> JACKSON3.readValue("{\"amount\":1e100000000}", Body.class))
                    .satisfies(e -> assertThat(OutOfRangeNumbers.fieldErrors(e))
                            .isEqualTo(Map.of("amount", RequestNumberBounds.MESSAGE)));
            assertThatThrownBy(() -> JACKSON3.readValue(
                    "{\"lines\":[{\"amount\":1},{\"amount\":\"1e100000000\"}]}", Body.class))
                    .satisfies(e -> assertThat(OutOfRangeNumbers.fieldErrors(e))
                            .isEqualTo(Map.of("lines[1].amount", RequestNumberBounds.MESSAGE)));
        });
        assertThat(JACKSON3.readValue("{\"amount\":25.00}", Body.class).amount()).isEqualByComparingTo("25.00");
        assertThat(JACKSON3.readValue("{\"amount\":25.00}", Body.class).amount().scale()).isEqualTo(2);
    }

    @Test
    void jackson2_refusesWithThePathOfTheField_atOnce() throws Exception {
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertThatThrownBy(() -> JACKSON2.readValue("{\"amount\":1e100000000}", Body.class))
                    .satisfies(e -> assertThat(OutOfRangeNumbers.fieldErrors(e))
                            .isEqualTo(Map.of("amount", RequestNumberBounds.MESSAGE)));
            // The partner API's strict reader keeps the decimal exact, then the
            // controller turns the tree into the request with this mapper.
            var tree = new com.fasterxml.jackson.databind.ObjectMapper()
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree("{\"amount\":1E+100000000}");
            assertThatThrownBy(() -> JACKSON2.treeToValue(tree, Body.class))
                    .satisfies(e -> assertThat(OutOfRangeNumbers.fieldErrors(e)).containsKey("amount"));
        });
        assertThat(JACKSON2.readValue("{\"amount\":20.00}", Body.class).amount()).isEqualByComparingTo("20.00");
    }

    @Test
    void anotherError_isNotMistakenForAnOutOfRangeNumber() {
        assertThat(OutOfRangeNumbers.fieldErrors(new RuntimeException("x"))).isNull();
        assertThat(OutOfRangeNumbers.fieldErrors(null)).isNull();
    }
}

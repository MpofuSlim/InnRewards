package com.innbucks.loyaltyservice.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-66: the till's text fields are refused at the length POS guide v2.4
 * promises, before they can reach a column that is too short for them.
 *
 * <ul>
 *   <li>A points reversal {@code reason}: at most 192. The ledger stores
 *       {@code "reverse:" + reason} in a 200-character column, so anything longer
 *       used to fail at the insert and reach the till as a 500.</li>
 *   <li>An earn or burn {@code reference}: at most 96. The column holds 100, and a
 *       longer value used to read back as a misleading "already being processed".</li>
 * </ul>
 *
 * Each record is built with every other component null, so the only constraint
 * that can fire is on the field under test.
 */
class TillFieldLengthsTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @Test
    void aReversalReason_ofUpTo192_isAccepted_andOneMore_isRefused() {
        assertThat(violationsOn(Dtos.PointsReverseRequestDTO.class, "reason", "r".repeat(192))).isZero();
        assertThat(violationsOn(Dtos.PointsReverseRequestDTO.class, "reason", "r".repeat(193))).isEqualTo(1);
    }

    @Test
    void anEarnReference_ofUpTo96_isAccepted_andOneMore_isRefused() {
        assertThat(violationsOn(Dtos.TransactionRequest.class, "reference", "R".repeat(96))).isZero();
        assertThat(violationsOn(Dtos.TransactionRequest.class, "reference", "R".repeat(97))).isEqualTo(1);
    }

    @Test
    void aBurnReference_ofUpTo96_isAccepted_andOneMore_isRefused() {
        assertThat(violationsOn(Dtos.RedemptionRequest.class, "reference", "R".repeat(96))).isZero();
        assertThat(violationsOn(Dtos.RedemptionRequest.class, "reference", "R".repeat(97))).isEqualTo(1);
    }

    /** Constraint violations on {@code field} alone, with every other component null. */
    private static <T extends Record> long violationsOn(Class<T> type, String field, String value) {
        T record = build(type, field, value);
        return validator.validate(record).stream()
                .filter(v -> v.getPropertyPath().toString().equals(field))
                .count();
    }

    private static <T extends Record> T build(Class<T> type, String field, String value) {
        RecordComponent[] components = type.getRecordComponents();
        Class<?>[] types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        Object[] args = new Object[components.length];
        boolean found = false;
        for (int i = 0; i < components.length; i++) {
            if (components[i].getName().equals(field)) {
                args[i] = value;
                found = true;
            } else if (types[i].isPrimitive()) {
                args[i] = types[i] == boolean.class ? false : 0;
            }
        }
        assertThat(found).as("%s has a component named %s", type.getSimpleName(), field).isTrue();
        try {
            Constructor<T> c = type.getDeclaredConstructor(types);
            return c.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}

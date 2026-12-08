package com.innbucks.loyaltyservice.exception;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.data.core.TypeInformation;
import org.springframework.http.HttpStatus;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** FC-81's three new answers in {@link GlobalExceptionHandler}. */
class GlobalExceptionHandlerFc81Test {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    record Thing(String name) {}

    @Test
    void anUnknownSortReachingSpringData_isTheSortValidationAnswer_notA500() {
        var ex = new PropertyReferenceException("nope", TypeInformation.of(Thing.class), List.of());
        var resp = handler.handle(ex);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().getCode()).isEqualTo("400 BAD_REQUEST");
        assertThat(resp.getBody().getMessage()).isEqualTo("Validation failed");
        assertThat(resp.getBody().getData()).isEqualTo(Map.of("sort", "This list can't be sorted by that field."));
    }

    @Test
    void aValueThatDoesNotFitItsColumn_is400_neverAConflict() {
        var overflow = new DataIntegrityViolationException("could not execute statement",
                new SQLException("ERROR: numeric field overflow", "22003"));
        var resp = handler.handle(overflow);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().getMessage()).isEqualTo(DataIntegrity.VALUE_OUT_OF_RANGE_MESSAGE);

        var duplicate = new DataIntegrityViolationException("dup",
                new SQLException("ERROR: duplicate key value violates unique constraint", "23505"));
        assertThat(handler.handle(duplicate).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void aBodyCutOffWhileRead_is413() {
        var ex = new org.springframework.http.converter.HttpMessageNotReadableException("I/O error",
                new RuntimeException(new RequestBodyTooLargeException(1048576)),
                (org.springframework.http.HttpInputMessage) null);
        var resp = handler.handle(ex);
        assertThat(resp.getStatusCode().value()).isEqualTo(413);
        assertThat(resp.getBody().getCode()).isEqualTo("413 CONTENT_TOO_LARGE");
        assertThat(resp.getBody().getMessage()).isEqualTo("The request body is too large. Send at most 1048576 bytes.");
    }
}

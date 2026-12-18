package com.innbucks.loyaltyservice.exception;

import com.innbucks.loyaltyservice.dto.ApiResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.LockTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.TransactionSystemException;

import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A refused lock wait is a 503 TRY_AGAIN with Retry-After, never a 500
 * (2026-12-17, "Outage risks are bounded"): lock_timeout (55P03), a deadlock
 * (40P01) or a serialization failure (40001), however Spring or Hibernate
 * wrapped it.
 */
class LockWaitTryAgainTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final GlobalExceptionHandler handler = handler();

    private GlobalExceptionHandler handler() {
        GlobalExceptionHandler h = new GlobalExceptionHandler();
        h.setMeterRegistry(registry);
        return h;
    }

    private double count(String cause) {
        var c = registry.find("loyalty.db.lock_refused").tag("cause", cause).counter();
        return c == null ? -1 : c.count();
    }

    private static void assertTryAgain(ResponseEntity<?> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(resp.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
        assertThat(resp.getHeaders().getCacheControl()).isEqualTo("no-store");
        ApiResult<?> body = (ApiResult<?>) resp.getBody();
        assertThat(body).isNotNull();
        assertThat(body.getCode()).isEqualTo("TRY_AGAIN");
        assertThat(body.getMessage()).isEqualTo("We're busy right now. Please try again in a moment.");
        assertThat(body.getData()).isEqualTo(new GlobalExceptionHandler.RetryAfterDetail(2));
    }

    @Test
    void everyCause_isRegisteredAtZero() {
        for (String cause : List.of("lock_timeout", "deadlock", "serialization", "other")) {
            assertThat(count(cause)).as(cause).isZero();
        }
    }

    @Test
    void aLockTimeout_isA503TryAgain() {
        assertTryAgain(handler.handle((PessimisticLockingFailureException)
                new CannotAcquireLockException("could not obtain lock",
                        new SQLException("canceling statement due to lock timeout", "55P03"))));
        assertThat(count("lock_timeout")).isEqualTo(1);
    }

    @Test
    void aDeadlock_isA503TryAgain() {
        assertTryAgain(handler.handle(new PessimisticLockingFailureException("deadlock",
                new SQLException("deadlock detected", "40P01"))));
        assertThat(count("deadlock")).isEqualTo(1);
    }

    @Test
    void theJpaSpelling_isA503TryAgain() {
        assertTryAgain(handler.handleJpaLock(new LockTimeoutException("lock timeout")));
        assertThat(count("lock_timeout")).isEqualTo(1);
    }

    @Test
    void aLockTimeoutDeepInAWrapper_isA503TryAgain_notA500() {
        Exception wrapped = new TransactionSystemException("commit failed",
                new JpaSystemException(new RuntimeException("flush",
                        new SQLException("canceling statement due to lock timeout", "55P03"))));
        assertTryAgain(handler.handle(wrapped));
        assertThat(count("lock_timeout")).isEqualTo(1);
    }

    @Test
    void anyOtherSqlError_isStillA500() {
        ResponseEntity<ApiResult<Void>> resp = handler.handle(
                new RuntimeException(new SQLException("relation does not exist", "42P01")));
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @Test
    void aHandlerBuiltByHand_countsNothing_andStillAnswers() {
        assertTryAgain(new GlobalExceptionHandler().handle((PessimisticLockingFailureException)
                new CannotAcquireLockException("x")));
    }
}

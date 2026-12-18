package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.CapacityProperties;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The CSV export gate (2026-12-17): at most N at once per replica and M per account, never waiting. */
class ExportGateTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ExportGate gate = new ExportGate(CapacityProperties.defaults(), registry);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void as(UUID userId) {
        var auth = new UsernamePasswordAuthenticationToken("admin-" + userId, null,
                List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
        auth.setDetails(new CallerDetails(null, null, null, userId, null, false));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private double count(String export, String outcome) {
        var c = registry.find(ExportGate.METRIC).tag("export", export).tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    @Test
    void everySeries_isRegisteredAtZero() {
        for (String export : List.of("transactions", "vouchers")) {
            for (String outcome : List.of("completed", "truncated", "failed", "busy")) {
                assertThat(count(export, outcome)).as(export + " " + outcome).isZero();
            }
        }
    }

    @Test
    void oneAccount_runsOneExportAtATime() {
        UUID me = UUID.randomUUID();
        as(me);
        ExportGate.Permit first = gate.acquire(ExportGate.EXPORT_TRANSACTIONS);

        assertThatThrownBy(() -> gate.acquire(ExportGate.EXPORT_VOUCHERS))
                .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("EXPORT_BUSY");
                    assertThat(e.getMessage()).isEqualTo(ExportGate.EXPORT_BUSY_MESSAGE);
                    assertThat(e.getRetryAfterSeconds()).isEqualTo(30);
                });
        assertThat(gate.running()).as("the refused one gave its cell place back").isEqualTo(1);
        assertThat(count("vouchers", "busy")).isEqualTo(1);

        first.completed(false);
        first.close();
        gate.acquire(ExportGate.EXPORT_VOUCHERS).close();
        assertThat(count("transactions", "completed")).isEqualTo(1);
    }

    @Test
    void theCell_runsTwoAtOnce_whoeverAsks() {
        as(UUID.randomUUID());
        ExportGate.Permit a = gate.acquire(ExportGate.EXPORT_TRANSACTIONS);
        as(UUID.randomUUID());
        ExportGate.Permit b = gate.acquire(ExportGate.EXPORT_TRANSACTIONS);
        as(UUID.randomUUID());
        assertThatThrownBy(() -> gate.acquire(ExportGate.EXPORT_TRANSACTIONS))
                .isInstanceOf(TooManyRequestsException.class);
        assertThat(gate.running()).isEqualTo(2);

        a.close();
        a.close(); // twice is harmless: one place back, not two
        assertThat(gate.running()).isEqualTo(1);
        gate.acquire(ExportGate.EXPORT_TRANSACTIONS).close();
        b.close();
        assertThat(gate.running()).isZero();
    }

    @Test
    void outcomes_areCountedOnce_andARefusalBeforeTheFirstRowCountsNothing() {
        as(UUID.randomUUID());
        ExportGate.Permit truncated = gate.acquire(ExportGate.EXPORT_VOUCHERS);
        truncated.completed(true);
        truncated.close();
        ExportGate.Permit failed = gate.acquire(ExportGate.EXPORT_VOUCHERS);
        failed.failed();
        failed.close();
        gate.acquire(ExportGate.EXPORT_VOUCHERS).close(); // refused before writing: no outcome

        assertThat(count("vouchers", "truncated")).isEqualTo(1);
        assertThat(count("vouchers", "failed")).isEqualTo(1);
        assertThat(count("vouchers", "completed")).isZero();
    }

    @Test
    void theUnlimitedGate_ofAControllerBuiltByHand_letsEverythingThrough() {
        ExportGate open = ExportGate.unlimited();
        as(UUID.randomUUID());
        for (int i = 0; i < 20; i++) {
            open.acquire(ExportGate.EXPORT_TRANSACTIONS);
        }
    }
}

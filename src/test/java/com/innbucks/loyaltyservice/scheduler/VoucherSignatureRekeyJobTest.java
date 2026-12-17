package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.security.CryptoSigner;
import com.innbucks.loyaltyservice.service.VoucherService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionOperations;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link VoucherSignatureRekeyJob} re-signs only rows signed with the placeholder,
 * with a guarded UPDATE, page by page. Its SQL runs against Postgres in CI's
 * integration suite through the scheduled run; here the decisions are pinned.
 */
class VoucherSignatureRekeyJobTest {

    private static final String SECRET = "a-real-host-secret-a-real-host-secret-0001";
    private static final CryptoSigner LEGACY = new CryptoSigner(VoucherService.LEGACY_PLACEHOLDER_SECRET);
    private static final CryptoSigner CURRENT = new CryptoSigner(SECRET);

    private record Fake(UUID id, UUID tenant, String code, String sig) {
    }

    private static String payload(Fake f) {
        return VoucherService.signedPayload(f.tenant(), null, f.code());
    }

    @SuppressWarnings("unchecked")
    private static JdbcTemplate jdbcOver(List<Fake> rows) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(inv -> {
            UUID after = inv.getArgument(2);
            int limit = inv.getArgument(3);
            RowMapper<Object> mapper = inv.getArgument(1);
            List<Object> out = new ArrayList<>();
            for (Fake f : rows.stream().sorted((a, b) -> a.id().compareTo(b.id())).toList()) {
                if (f.id().compareTo(after) > 0 && out.size() < limit) {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(f.id());
                    when(rs.getObject("tenant_id", UUID.class)).thenReturn(f.tenant());
                    when(rs.getObject("template_id", UUID.class)).thenReturn(null);
                    when(rs.getString("code")).thenReturn(f.code());
                    when(rs.getString("signature")).thenReturn(f.sig());
                    out.add(mapper.mapRow(rs, out.size()));
                }
            }
            return out;
        });
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(1);
        return jdbc;
    }

    private static Fake legacyRow(long n) {
        UUID tenant = UUID.randomUUID();
        String code = "90878765987645" + String.format("%02d", n);
        Fake f = new Fake(new UUID(0, n), tenant, code, null);
        return new Fake(f.id(), tenant, code, LEGACY.sign(payload(f)));
    }

    @Test
    void onlyPlaceholderSignedRows_areReSigned_withAGuardedUpdate() throws Exception {
        Fake old = legacyRow(1);
        Fake already = new Fake(new UUID(0, 2), UUID.randomUUID(), "1234567890123452", null);
        already = new Fake(already.id(), already.tenant(), already.code(), CURRENT.sign(payload(already)));
        Fake tampered = new Fake(new UUID(0, 3), UUID.randomUUID(), "1234567890123460", "deadbeef");
        JdbcTemplate jdbc = jdbcOver(List.of(old, already, tampered));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        var job = new VoucherSignatureRekeyJob(jdbc, TransactionOperations.withoutTransaction(), SECRET, true, 500, meters);

        assertThat(job.rekeyAll()).isEqualTo(1);
        verify(jdbc).update(eq("UPDATE vouchers SET signature = ? WHERE id = ? AND signature = ?"),
                eq(CURRENT.sign(payload(old))), eq(old.id()), eq(old.sig()));
        verify(jdbc, never()).update(anyString(), any(), eq(already.id()), any());
        verify(jdbc, never()).update(anyString(), any(), eq(tampered.id()), any());
        assertThat(meters.get(VoucherService.LEGACY_SIGNATURE_METRIC).tag("outcome", "resigned").counter().count())
                .isEqualTo(1);
    }

    @Test
    void itPagesThroughEveryRow() throws Exception {
        List<Fake> rows = new ArrayList<>();
        for (long i = 1; i <= 7; i++) rows.add(legacyRow(i));
        JdbcTemplate jdbc = jdbcOver(rows);
        var job = new VoucherSignatureRekeyJob(jdbc, TransactionOperations.withoutTransaction(), SECRET, true, 3, null);

        assertThat(job.rekeyAll()).isEqualTo(7);
    }

    @Test
    void withThePlaceholderAsTheSecret_itNeverRuns() throws Exception {
        JdbcTemplate jdbc = jdbcOver(List.of(legacyRow(1)));
        var job = new VoucherSignatureRekeyJob(jdbc, TransactionOperations.withoutTransaction(),
                VoucherService.LEGACY_PLACEHOLDER_SECRET, true, 500, null);

        job.run();
        verify(jdbc, never()).update(anyString(), any(), any(), any());
    }

    @Test
    void switchedOff_itNeverRuns() throws Exception {
        JdbcTemplate jdbc = jdbcOver(List.of(legacyRow(1)));
        var job = new VoucherSignatureRekeyJob(jdbc, TransactionOperations.withoutTransaction(), SECRET, false, 500, null);

        job.run();
        verify(jdbc, never()).update(anyString(), any(), any(), any());
    }
}

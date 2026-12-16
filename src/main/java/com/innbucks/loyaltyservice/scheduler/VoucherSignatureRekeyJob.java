package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.security.CryptoSigner;
import com.innbucks.loyaltyservice.service.VoucherService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/**
 * Re-signs every voucher still signed with the old placeholder secret
 * ({@link VoucherService#LEGACY_PLACEHOLDER_SECRET}) with the configured one
 * (2026-12-16). Until then {@code loyalty.voucher.*} was never bound, so every
 * voucher was signed with that public placeholder whatever the host set.
 *
 * <p>Pages the {@code vouchers} table by id (keyset, {@code batch-size} rows a
 * page, each page its own short transaction) and rewrites only a row whose
 * stored signature IS the placeholder's signature of its own payload, with a
 * guarded UPDATE ({@code AND signature = <old>}), so a row changed meanwhile is
 * left for the next run. The version column is not bumped: an in-flight redeem
 * must not fail for it. If that redeem then saves the row with the old
 * signature, the voucher is still accepted (legacy signatures are accepted while
 * {@code loyalty.voucher.accept-legacy-signature} is true) and the next run
 * re-signs it again.
 *
 * <p>Idempotent and safe on several pods; the lock only stops two scanning at
 * once. Does nothing when the configured secret is the placeholder. Once a full
 * scan re-signs nothing, it stops scanning until the next restart.
 * Counted on {@code loyalty.voucher.legacy_signature{outcome="resigned"}}.
 */
@Component
public class VoucherSignatureRekeyJob {

    private static final Logger log = LoggerFactory.getLogger(VoucherSignatureRekeyJob.class);

    private final JdbcTemplate jdbc;
    private final TransactionOperations tx;
    private final CryptoSigner current;
    private final CryptoSigner legacy;
    private final boolean enabled;
    private final int batchSize;
    private final Counter resigned;
    private volatile boolean done;

    @Autowired
    public VoucherSignatureRekeyJob(JdbcTemplate jdbc, PlatformTransactionManager txManager, LoyaltyProperties props,
                                    @Value("${loyalty.voucher.rekey.enabled:true}") boolean enabled,
                                    @Value("${loyalty.voucher.rekey.batch-size:500}") int batchSize,
                                    ObjectProvider<MeterRegistry> meters) {
        this(jdbc, new TransactionTemplate(txManager), props.voucher().secret(), enabled, batchSize,
                meters.getIfAvailable());
    }

    VoucherSignatureRekeyJob(JdbcTemplate jdbc, TransactionOperations tx, String secret, boolean enabled,
                             int batchSize, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.current = new CryptoSigner(secret);
        this.legacy = new CryptoSigner(VoucherService.LEGACY_PLACEHOLDER_SECRET);
        boolean distinct = !VoucherService.LEGACY_PLACEHOLDER_SECRET.equals(secret);
        this.enabled = enabled && distinct;
        this.batchSize = Math.max(1, Math.min(batchSize, 5000));
        this.resigned = registry == null ? null : Counter.builder(VoucherService.LEGACY_SIGNATURE_METRIC)
                .tag("outcome", "resigned")
                .description("Vouchers re-signed from the old placeholder secret to the configured one")
                .register(registry);
        if (!distinct) {
            log.warn("loyalty.voucher.secret is the public placeholder: vouchers are signed with it; set LOYALTY_VOUCHER_SECRET");
        }
    }

    private record Row(UUID id, UUID tenantId, UUID templateId, String code, String signature) {
    }

    @Scheduled(initialDelayString = "${loyalty.voucher.rekey.initial-delay:PT2M}",
            fixedDelayString = "${loyalty.voucher.rekey.fixed-delay:PT1H}")
    @SchedulerLock(name = "voucherSignatureRekey", lockAtMostFor = "PT30M", lockAtLeastFor = "PT30S")
    public void run() {
        if (!enabled || done) return;
        int total = rekeyAll();
        if (total == 0) {
            done = true;
            log.info("Voucher signatures: none left on the placeholder secret");
        } else {
            log.info("Voucher signatures: re-signed {} voucher(s) from the placeholder secret", total);
        }
    }

    /** One full scan; returns how many rows it re-signed. */
    int rekeyAll() {
        UUID after = new UUID(0L, 0L);
        int total = 0;
        while (true) {
            UUID from = after;
            List<Row> page = jdbc.query(
                    "SELECT id, tenant_id, template_id, code, signature FROM vouchers WHERE id > ? ORDER BY id LIMIT ?",
                    (rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                            rs.getObject("template_id", UUID.class), rs.getString("code"),
                            rs.getString("signature")),
                    from, batchSize);
            if (page.isEmpty()) return total;
            Integer changed = tx.execute(status -> {
                int n = 0;
                for (Row r : page) {
                    String payload = VoucherService.signedPayload(r.tenantId(), r.templateId(), r.code());
                    if (r.signature() != null && legacy.verify(payload, r.signature())) {
                        n += jdbc.update("UPDATE vouchers SET signature = ? WHERE id = ? AND signature = ?",
                                current.sign(payload), r.id(), r.signature());
                    }
                }
                return n;
            });
            int c = changed == null ? 0 : changed;
            total += c;
            if (resigned != null && c > 0) resigned.increment(c);
            if (page.size() < batchSize) return total;
            after = page.get(page.size() - 1).id();
        }
    }
}

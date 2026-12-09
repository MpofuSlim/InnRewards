package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.FraudAttempt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Writes a refusal's fraud evidence AFTER the refused work's transaction has
 * ended (FC-96, security review 2026-12-08), so no request ever holds one pooled
 * connection while it waits for a second.
 *
 * <h2>Why</h2>
 * {@link FraudService#record} runs {@code REQUIRES_NEW}: that is how a refusal's
 * evidence survives the rollback its throw causes. Called from inside the refused
 * work's transaction (voucher redeem, a till's earn, a points adjustment) it took
 * a SECOND pooled connection while the first, and on the redeem the voucher's
 * row lock, were still held. As many refused requests at once as the pool has
 * connections each held one and waited for another: the pool ran dry and every
 * till waited behind them. FC-84 fixed the QR consume this way
 * ({@code QrService.consume}); this is the same rule for the other three.
 *
 * <h2>How</h2>
 * {@link #run} opens a scope (a thread-local) with NO transaction open and runs
 * the work, which starts its own transaction(s). A refusal inside calls
 * {@link #record}, which, inside a scope, only collects the attempt. When the
 * work has returned or thrown, and so every transaction it started has ended
 * and returned its connection, the scope writes what it collected through
 * {@link FraudService#record}: one connection at a time, and the evidence still
 * survives the refusal. A write that fails is logged and never replaces the
 * refusal: the refusal is the contract, its evidence row is not.
 *
 * <h2>Without a scope, as before</h2>
 * {@link #record} with no scope open writes at once (inside the caller's
 * transaction, if it has one), still never throwing. And {@link #run} called
 * with a transaction already open, or inside another scope, adds nothing: it
 * runs the work inline and leaves the write to the outer scope, or to now.
 * {@code FraudEvidenceWiringTest} fails the build on a controller call that
 * reaches {@link #record} without a scope around it.
 *
 * <h2>Other evidence written after the work: {@link #afterWork}</h2>
 * A refused redeem's REJECTED {@code voucher_redemptions} row is written by an
 * {@code AFTER_ROLLBACK} listener, and Spring runs that listener in the
 * transaction's after-completion, BEFORE it releases the connection: a
 * {@code REQUIRES_NEW} write there still held two (security hardening batch,
 * 2026-12-09). {@link #afterWork} hands such a write to the same scope, so it
 * runs in order with the collected fraud evidence once the work has ended.
 */
public final class FraudEvidence {

    private static final Logger log = LoggerFactory.getLogger(FraudEvidence.class);

    private static final ThreadLocal<List<Runnable>> SCOPE = new ThreadLocal<>();

    private FraudEvidence() {
    }

    /** One refused attempt, as {@link FraudService#record} takes it. */
    private record Attempt(FraudService fraud, UUID tenantId, UUID userId, UUID merchantId, String voucherCode,
                           FraudAttempt.Reason reason, String detail, String deviceFingerprint,
                           String ipAddress) {
    }

    /** True while this thread is inside a scope opened by {@link #run}. */
    public static boolean deferring() {
        return SCOPE.get() != null;
    }

    /**
     * Run {@code work} and write the evidence its refusals collected once it has
     * ended. Call it with no transaction open; the work starts its own.
     *
     * @return the work's result; its exception propagates untouched
     */
    public static <T> T run(Supplier<T> work) {
        if (SCOPE.get() != null || TransactionSynchronizationManager.isActualTransactionActive()) {
            return work.get();
        }
        List<Runnable> collected = new ArrayList<>();
        SCOPE.set(collected);
        try {
            return work.get();
        } finally {
            SCOPE.remove();
            for (Runnable write : collected) {
                runQuietly(write);
            }
        }
    }

    /**
     * Record a refused attempt: collected inside a scope, written at once
     * without one. Never throws.
     */
    public static void record(FraudService fraud, UUID tenantId, UUID userId, UUID merchantId,
                              String voucherCode, FraudAttempt.Reason reason, String detail,
                              String deviceFingerprint, String ipAddress) {
        Attempt a = new Attempt(fraud, tenantId, userId, merchantId, voucherCode, reason, detail,
                deviceFingerprint, ipAddress);
        afterWork(() -> write(a));
    }

    /**
     * Run {@code write} once the scope's work has ended (every transaction it
     * started has released its connection), in order with the fraud evidence the
     * scope collected; with no scope open, run it now. Never throws: a failed
     * write is logged by the caller's own handling or here, and the work's
     * outcome stands. {@code write} must open its own transaction if it needs one.
     */
    public static void afterWork(Runnable write) {
        List<Runnable> collected = SCOPE.get();
        if (collected != null) {
            collected.add(write);
            return;
        }
        runQuietly(write);
    }

    private static void runQuietly(Runnable write) {
        try {
            write.run();
        } catch (RuntimeException e) {
            log.warn("A write deferred until after the refused work failed; the refusal stands: {}",
                    e.toString());
        }
    }

    private static void write(Attempt a) {
        try {
            a.fraud().record(a.tenantId(), a.userId(), a.merchantId(), a.voucherCode(), a.reason(), a.detail(),
                    a.deviceFingerprint(), a.ipAddress());
        } catch (RuntimeException e) {
            log.warn("Could not record a {} fraud attempt for merchant {}; the refusal stands: {}",
                    a.reason(), a.merchantId(), e.toString());
        }
    }
}

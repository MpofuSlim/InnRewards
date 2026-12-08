package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.QrToken;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.QrTokenRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FC-84 (security review 2026-12-08): a refused QR consume writes its fraud
 * evidence only once the consume's own transaction has ENDED, so a burst of
 * bad consumes never holds one pooled connection while waiting for a second.
 *
 * <p>The transaction manager here counts the "connections" its transactions
 * hold. Before FC-84 the evidence was written (REQUIRES_NEW) from inside the
 * consume, so at that moment the consume's transaction was still open: these
 * cases fail on that code.
 */
class QrConsumeEvidenceAfterTransactionTest {

    private static final UUID TENANT = UUID.randomUUID();

    private final QrTokenRepository qrs = mock(QrTokenRepository.class);
    private final FraudService fraud = mock(FraudService.class);
    private final UserService userService = mock(UserService.class);
    private final CountingTransactionManager txManager = new CountingTransactionManager();

    private final QrService qrService = newService();

    private QrService newService() {
        LoyaltyProperties props = new LoyaltyProperties(null, new LoyaltyProperties.Qr(
                "unit-test-qr-secret-unit-test-qr-secret-unit-test", 300), null, null, null, null, null);
        QrService s = new QrService(qrs, mock(TransactionService.class), mock(TransferService.class), fraud,
                userService, new MerchantAuthz(mock(MerchantRepository.class), mock(ShopRepository.class)),
                mock(StaffRegistry.class), props,
                new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"));
        s.setTransactionManager(txManager);
        return s;
    }

    private final List<Integer> openWhenRecorded = new ArrayList<>();
    private final List<Boolean> txActiveWhenRecorded = new ArrayList<>();

    private UUID customer() {
        UUID userId = UUID.randomUUID();
        LoyaltyUser u = new LoyaltyUser();
        u.setId(userId);
        u.setTenantId(TENANT);
        u.setPhoneNumber("+263771234567");
        when(userService.require(TENANT, userId)).thenReturn(u);
        doAnswer(inv -> {
            openWhenRecorded.add(txManager.open.get());
            txActiveWhenRecorded.add(TransactionSynchronizationManager.isActualTransactionActive());
            return new FraudAttempt();
        }).when(fraud).record(any(), any(), any(), any(), any(), anyString(), any(), any());
        return userId;
    }

    @Test
    void anUnknownToken_isRefused_andItsEvidenceIsWrittenAfterTheTransactionEnded() {
        UUID userId = customer();
        when(qrs.lockByToken("no-such-token")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> qrService.consume(TENANT,
                new Dtos.QrConsumeRequest("no-such-token", "sig", userId, null)))
                .isInstanceOf(LoyaltyException.class);

        verify(fraud).record(eq(TENANT), eq(userId), any(), any(),
                eq(FraudAttempt.Reason.INVALID_CODE), eq("qr token not found"), any(), any());
        assertThat(txManager.begun.get()).as("the consume ran in a transaction").isEqualTo(1);
        assertThat(openWhenRecorded).as("no connection held while the evidence is written").containsExactly(0);
        assertThat(txActiveWhenRecorded).containsExactly(false);
        assertThat(txManager.rolledBack.get()).as("the refused consume rolled back").isEqualTo(1);
    }

    @Test
    void aReusedToken_isRefused_andItsEvidenceIsWrittenAfterTheTransactionEnded() {
        UUID userId = customer();
        QrToken q = new QrToken();
        q.setTenantId(TENANT);
        q.setSourceType(QrToken.SourceType.MERCHANT);
        q.setSourceId(UUID.randomUUID());
        q.setTransactionType(com.innbucks.loyaltyservice.entity.TransactionType.QR_PAY);
        q.setToken("used-token");
        q.setExpiresAt(Instant.now().plusSeconds(60));
        q.setUsedAt(Instant.now());
        String signature = new com.innbucks.loyaltyservice.security.CryptoSigner(
                "unit-test-qr-secret-unit-test-qr-secret-unit-test").sign(
                q.getTenantId() + "|" + q.getSourceType() + "|" + q.getSourceId()
                        + "|" + q.getTransactionType() + "|" + q.getToken() + "|"
                        + "|" + q.getExpiresAt().toEpochMilli());
        when(qrs.lockByToken("used-token")).thenReturn(Optional.of(q));

        assertThatThrownBy(() -> qrService.consume(TENANT,
                new Dtos.QrConsumeRequest("used-token", signature, userId, null)))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> assertThat(e.getCode()).isEqualTo("QR_REUSED"));

        verify(fraud).record(eq(TENANT), eq(userId), any(), any(),
                eq(FraudAttempt.Reason.QR_REUSED), anyString(), any(), any());
        assertThat(openWhenRecorded).containsExactly(0);
        assertThat(txActiveWhenRecorded).containsExactly(false);
    }

    @Test
    void anEvidenceWriteThatFails_neverReplacesTheRefusal() {
        UUID userId = customer();
        when(qrs.lockByToken("no-such-token")).thenReturn(Optional.empty());
        doAnswer(inv -> {
            throw new IllegalStateException("database down");
        }).when(fraud).record(any(), any(), any(), any(), any(), anyString(), any(), any());

        assertThatThrownBy(() -> qrService.consume(TENANT,
                new Dtos.QrConsumeRequest("no-such-token", "sig", userId, null)))
                .isInstanceOf(LoyaltyException.class);
    }

    @Test
    void aConsumeRefusedForAnotherCustomersAccount_writesNoEvidence() {
        UUID victim = customer();
        org.mockito.Mockito.doThrow(LoyaltyException.forbidden("NOT_WALLET_OWNER", "x"))
                .when(userService).requireCallerOwns(any());

        assertThatThrownBy(() -> qrService.consume(TENANT,
                new Dtos.QrConsumeRequest("t", "s", victim, null)))
                .isInstanceOf(LoyaltyException.class);
        verify(fraud, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    /** A transaction manager whose transactions each "hold a connection" from begin to cleanup. */
    static final class CountingTransactionManager extends AbstractPlatformTransactionManager {
        final AtomicInteger open = new AtomicInteger();
        final AtomicInteger begun = new AtomicInteger();
        final AtomicInteger rolledBack = new AtomicInteger();

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            begun.incrementAndGet();
            open.incrementAndGet();
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rolledBack.incrementAndGet();
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            open.decrementAndGet();
        }
    }
}

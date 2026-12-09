package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.integration.VoucherRedemptionAuditWriter;
import com.innbucks.loyaltyservice.integration.VoucherRedemptionRejectedEvent;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Security hardening batch (2026-12-09): the last two writes FC-96 left taking a
 * SECOND pooled connection while the refused work still held its first.
 *
 * <ul>
 *   <li>A refused redeem's REJECTED audit row. Its {@code AFTER_ROLLBACK}
 *       listener runs in the rollback's after-completion, BEFORE Spring releases
 *       the connection, and it used to open a {@code REQUIRES_NEW} transaction
 *       right there.</li>
 *   <li>The staff voucher transfer's STAFF_RECIPIENT evidence, written by
 *       {@code FraudService.record} ({@code REQUIRES_NEW}) inside the transfer's
 *       transaction and under the voucher's row lock.</li>
 * </ul>
 *
 * Both run here through real Spring machinery (a {@link TransactionInterceptor}
 * reading the real {@code @Transactional} attributes, and for the audit row the
 * real {@code @TransactionalEventListener} dispatch) over FC-84's counting
 * transaction manager, which counts the "connections" its transactions hold from
 * begin to cleanup. Each write records that count; on the old code the audit row
 * saw 2 and the evidence 1, now 1 (its own) and 0.
 */
class EvidenceAfterTheConnectionIsReleasedTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String HOLDER_PHONE = "+263771111111";
    private static final String STAFF_PHONE = "+263773333333";

    private final QrConsumeEvidenceAfterTransactionTest.CountingTransactionManager txManager =
            new QrConsumeEvidenceAfterTransactionTest.CountingTransactionManager();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        ProxyFactory pf = new ProxyFactory(target);
        pf.setProxyTargetClass(true);
        pf.addAdvice(new TransactionInterceptor(txManager, new AnnotationTransactionAttributeSource()));
        return (T) pf.getProxy();
    }

    // ------------------------------------------------------------- the REJECTED audit row

    @Test
    void aRefusedRedeemsAuditRow_isWrittenOnlyAfterTheRedeemReleasedItsConnection() {
        VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
        VoucherRepository vouchers = mock(VoucherRepository.class);
        List<Integer> heldAtTheWrite = new ArrayList<>();
        when(redemptions.saveAndFlush(any(VoucherRedemption.class))).thenAnswer(inv -> {
            heldAtTheWrite.add(txManager.open.get());
            return inv.getArgument(0);
        });
        List<Integer> heldAtTheFlip = new ArrayList<>();
        when(vouchers.markExpiredIfDue(any())).thenAnswer(inv -> {
            heldAtTheFlip.add(txManager.open.get());
            return 1;
        });

        // The listener bean as the application has it (transaction advice
        // included), dispatched by Spring's own transactional-event machinery.
        VoucherRedemptionAuditWriter writer =
                transactional(new VoucherRedemptionAuditWriter(redemptions, vouchers, txManager));
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean("voucherRedemptionAuditWriter", VoucherRedemptionAuditWriter.class, () -> writer);
            ctx.registerBean(TransactionalEventListenerFactory.class);
            ctx.refresh();

            UUID voucherId = UUID.randomUUID();
            TransactionTemplate redeem = new TransactionTemplate(txManager);
            // VoucherService.redeemIdempotent opens this scope around the redeem.
            assertThatThrownBy(() -> FraudEvidence.run(() -> redeem.execute(status -> {
                ctx.publishEvent(new VoucherRedemptionRejectedEvent(TENANT, voucherId, null, MERCHANT,
                        "WESTGATE", "10.0.0.1", "fp", "expired", true, UUID.randomUUID(), null, Boolean.TRUE));
                throw LoyaltyException.badRequest("VOUCHER_EXPIRED", "This voucher has expired.");
            }))).isInstanceOf(LoyaltyException.class);

            verify(redemptions).saveAndFlush(any(VoucherRedemption.class));
            verify(vouchers).markExpiredIfDue(voucherId);
        }

        assertThat(txManager.rolledBack.get()).as("the refused redeem rolled back").isEqualTo(1);
        assertThat(heldAtTheWrite)
                .as("only the audit row's own transaction is open when it is written: the redeem's "
                        + "connection was released first")
                .containsExactly(1);
        assertThat(heldAtTheFlip).as("the expiry flip shares the audit row's transaction").containsExactly(1);
        assertThat(txManager.open.get()).isZero();
    }

    @Test
    void withNoScopeOpen_theAuditRowIsStillWritten() {
        VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
        when(redemptions.saveAndFlush(any(VoucherRedemption.class))).thenAnswer(inv -> inv.getArgument(0));
        VoucherRedemptionAuditWriter writer =
                new VoucherRedemptionAuditWriter(redemptions, mock(VoucherRepository.class), txManager);

        writer.onRedemptionRejected(new VoucherRedemptionRejectedEvent(TENANT, UUID.randomUUID(), null, MERCHANT,
                null, null, null, "revoked", false, null, null, Boolean.FALSE));

        verify(redemptions).saveAndFlush(any(VoucherRedemption.class));
        assertThat(txManager.begun.get()).as("in its own transaction").isEqualTo(1);
    }

    // ------------------------------------------------------------- staff voucher transfer

    @Test
    void aStaffTransferToTheirOwnPhone_writesItsEvidenceAfterTheTransfersTransaction() {
        VoucherRepository vouchers = mock(VoucherRepository.class);
        MerchantRepository merchants = mock(MerchantRepository.class);
        UserService userService = mock(UserService.class);
        FraudService fraud = mock(FraudService.class);
        List<Integer> heldWhenRecorded = new ArrayList<>();
        List<Boolean> txActiveWhenRecorded = new ArrayList<>();
        doAnswer(inv -> {
            heldWhenRecorded.add(txManager.open.get());
            txActiveWhenRecorded.add(TransactionSynchronizationManager.isActualTransactionActive());
            return new FraudAttempt();
        }).when(fraud).record(any(), any(), any(), any(), any(), anyString(), any(), any());

        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setTenantId(TENANT);
        when(merchants.findById(MERCHANT)).thenReturn(Optional.of(m));
        LoyaltyProperties props = mock(LoyaltyProperties.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
        when(props.voucher().secret()).thenReturn("test-voucher-secret");

        VoucherService service = transactional(new VoucherService(
                vouchers, mock(VoucherBatchRepository.class), mock(VoucherRedemptionRepository.class),
                mock(MerchantService.class), new MerchantAuthz(merchants, mock(ShopRepository.class)),
                new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
                mock(com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository.class),
                mock(LoyaltyUserRepository.class), userService, mock(NotificationGateway.class), fraud,
                new LoyaltyMetrics(new SimpleMeterRegistry()), mock(MemberActivityNotifier.class), props,
                new ExchangeRateService(mock(com.innbucks.loyaltyservice.repository.ExchangeRateRepository.class),
                        new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
                        new BigDecimal("25")),
                mock(org.springframework.context.ApplicationEventPublisher.class)));

        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT);
        v.setCode("4829137605128368");
        v.setSignature("sig");
        v.setStatus(Voucher.Status.ISSUED);
        v.setAssignedUserId(UUID.randomUUID());
        v.setAssigneePhone(HOLDER_PHONE);
        v.setUsesRemaining(1);
        v.setIssuedAt(Instant.now().minus(1, ChronoUnit.DAYS));
        v.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setValue(new BigDecimal("10.0000"));
        v.setCurrency("USD");
        when(vouchers.lockById(v.getId())).thenReturn(Optional.of(v));
        LoyaltyUser staffAsRecipient = new LoyaltyUser();
        staffAsRecipient.setId(UUID.randomUUID());
        staffAsRecipient.setPhoneNumber(STAFF_PHONE);
        when(userService.findOrCreatePending(eq(TENANT), eq(STAFF_PHONE), any())).thenReturn(staffAsRecipient);

        var auth = new UsernamePasswordAuthenticationToken("staff@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        auth.setDetails(new CallerDetails(MERCHANT, null, STAFF_PHONE, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);

        // VoucherController.transfer opens this scope (FraudEvidenceWiringTest).
        assertThatThrownBy(() -> FraudEvidence.run(() -> service.transfer(TENANT, v.getId(),
                new Dtos.VoucherTransferRequest(null, STAFF_PHONE, null))))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("STAFF_RECIPIENT"));

        verify(fraud).record(eq(TENANT), any(), eq(MERCHANT), any(), eq(FraudAttempt.Reason.STAFF_RECIPIENT),
                anyString(), any(), any());
        assertThat(txManager.rolledBack.get()).as("the transfer ran in a transaction that rolled back").isEqualTo(1);
        assertThat(heldWhenRecorded).as("no connection held while the evidence is written").containsExactly(0);
        assertThat(txActiveWhenRecorded).containsExactly(false);
        assertThat(v.getAssigneePhone()).isEqualTo(HOLDER_PHONE);
    }
}

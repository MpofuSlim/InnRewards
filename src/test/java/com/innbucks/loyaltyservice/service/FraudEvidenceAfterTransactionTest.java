package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.util.VoucherCodes;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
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
 * FC-96 (security review 2026-12-08): the voucher-redeem, earn and adjustment
 * refusals write their fraud evidence only once the refused work's transaction
 * has ENDED, so no request holds one pooled connection while it waits for a
 * second. FC-84 did this for the QR consume ({@link QrConsumeEvidenceAfterTransactionTest}).
 *
 * <p>Each service runs behind a real Spring {@link TransactionInterceptor}
 * reading its real {@code @Transactional} attributes, over the QR test's
 * transaction manager, which counts the "connections" its transactions hold
 * from begin to cleanup. The evidence write records that count: before FC-96
 * it ran inside the transaction (1 held); now it runs after (0). Every case
 * here fails on the code before the fix.
 */
class FraudEvidenceAfterTransactionTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();

    private final QrConsumeEvidenceAfterTransactionTest.CountingTransactionManager txManager =
            new QrConsumeEvidenceAfterTransactionTest.CountingTransactionManager();
    private final FraudService fraud = mock(FraudService.class);
    private final List<Integer> heldWhenRecorded = new ArrayList<>();
    private final List<Boolean> txActiveWhenRecorded = new ArrayList<>();

    FraudEvidenceAfterTransactionTest() {
        doAnswer(inv -> {
            heldWhenRecorded.add(txManager.open.get());
            txActiveWhenRecorded.add(TransactionSynchronizationManager.isActualTransactionActive());
            return new FraudAttempt();
        }).when(fraud).record(any(), any(), any(), any(), any(), anyString(), any(), any());
    }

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

    private void assertWrittenAfterTheTransaction() {
        assertThat(txManager.begun.get()).as("the refused work ran in a transaction").isPositive();
        assertThat(txManager.rolledBack.get()).as("and it rolled back").isPositive();
        assertThat(heldWhenRecorded).as("no connection held while the evidence is written").containsOnly(0);
        assertThat(txActiveWhenRecorded).containsOnly(false);
    }

    private static void authenticate(String role, UUID merchantId, String phone, UUID userUuid) {
        var auth = new UsernamePasswordAuthenticationToken("staff@test.local", null,
                List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(merchantId, null, phone, userUuid));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    // ------------------------------------------------------------------ voucher redeem

    private final VoucherRepository vouchers = mock(VoucherRepository.class);

    @SuppressWarnings("unchecked")
    private VoucherService voucherService() {
        ObjectProvider<VoucherService> self = mock(ObjectProvider.class);
        LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);
        when(metrics.redemptionLatency()).thenReturn(mock(io.micrometer.core.instrument.Timer.class));
        VoucherService target = new VoucherService(vouchers, mock(VoucherBatchRepository.class),
                mock(VoucherRedemptionRepository.class), mock(MerchantService.class), mock(MerchantAuthz.class),
                new SupportedCurrencies("USD", "USD"), mock(LoyaltyRuleRepository.class),
                mock(LoyaltyUserRepository.class), mock(UserService.class), mock(NotificationGateway.class),
                fraud, metrics, mock(MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null),
                new ExchangeRateService(mock(ExchangeRateRepository.class),
                        new SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
                mock(ApplicationEventPublisher.class), self);
        VoucherService proxy = transactional(target);
        when(self.getObject()).thenReturn(proxy);
        return proxy;
    }

    /** A well-formed code (its check digit is right), so the miss is a counted, recorded guess. */
    private static String unknownButWellFormedCode() {
        String first = "482913760512836";
        return first + VoucherCodes.checkDigit(first);
    }

    @Test
    void aRefusedVoucherRedeem_writesItsEvidenceAfterTheRedeemsTransaction() {
        authenticate("ROLE_SHOP_USER", MERCHANT, null, UUID.randomUUID());
        String code = unknownButWellFormedCode();
        when(vouchers.lockByCode(code)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> voucherService().redeemIdempotent(TENANT, MERCHANT,
                new Dtos.RedeemVoucherRequest(MERCHANT, code, null, null, null, null, null, "RCT-1")))
                .isInstanceOf(LoyaltyException.class);

        verify(fraud).record(eq(TENANT), any(), eq(MERCHANT), eq(code), eq(FraudAttempt.Reason.INVALID_CODE),
                anyString(), any(), any());
        assertWrittenAfterTheTransaction();
    }

    @Test
    void aRefusedPartnerRedeem_writesItsEvidenceAfterTheRedeemsTransaction() {
        String code = unknownButWellFormedCode();
        when(vouchers.lockByCode(code)).thenReturn(Optional.empty());
        VoucherService.PartnerRedeemScope scope = new VoucherService.PartnerRedeemScope(
                UUID.randomUUID(), "end-user-1", null, "ONLINE", null, false, null);

        assertThatThrownBy(() -> voucherService().redeemForPartnerIdempotent(TENANT, MERCHANT,
                new Dtos.RedeemVoucherRequest(MERCHANT, code, null, null, null, null, null, "P-1"), scope))
                .isInstanceOf(LoyaltyException.class);

        verify(fraud).record(eq(TENANT), any(), eq(MERCHANT), eq(code), eq(FraudAttempt.Reason.INVALID_CODE),
                anyString(), any(), any());
        assertWrittenAfterTheTransaction();
    }

    @Test
    void anEvidenceWriteThatFails_neverReplacesTheRedeemRefusal() {
        authenticate("ROLE_SHOP_USER", MERCHANT, null, UUID.randomUUID());
        String code = unknownButWellFormedCode();
        when(vouchers.lockByCode(code)).thenReturn(Optional.empty());
        doAnswer(inv -> {
            throw new IllegalStateException("database down");
        }).when(fraud).record(any(), any(), any(), any(), any(), anyString(), any(), any());

        assertThatThrownBy(() -> voucherService().redeemIdempotent(TENANT, MERCHANT,
                new Dtos.RedeemVoucherRequest(MERCHANT, code, null, null, null, null, null, "RCT-2")))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getStatus().value()).isEqualTo(404));
    }

    // ------------------------------------------------------------------ earn and adjustment

    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final UserService users = mock(UserService.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final StaffRegistry staffRegistry = mock(StaffRegistry.class);

    private TransactionService transactionService(LoyaltyProperties props) {
        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setCurrency("USD");
        m.setStatus(Merchant.Status.ACTIVE);
        when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(m);
        return transactional(new TransactionService(transactions, users, merchants, mock(WalletService.class),
                mock(RulesEngine.class), new LoyaltyMetrics(new SimpleMeterRegistry()),
                mock(MemberActivityNotifier.class), props, fraud, staffRegistry,
                new SupportedCurrencies("USD", "USD"),
                new ExchangeRateService(mock(ExchangeRateRepository.class),
                        new SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
                mock(MerchantAuthz.class)));
    }

    private LoyaltyUser customer(String phone) {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(UUID.randomUUID());
        u.setTenantId(TENANT);
        u.setPhoneNumber(phone);
        u.setStatus(LoyaltyUser.Status.ACTIVE);
        return u;
    }

    private static Dtos.TransactionRequest earnTo(String phone) {
        return new Dtos.TransactionRequest(MERCHANT, null, phone, TransactionType.PURCHASE,
                new BigDecimal("50"), null, "RCT-9");
    }

    @Test
    void aSelfEarn_writesItsEvidenceAfterTheEarnsTransaction() {
        String cashier = "+263771234567";
        authenticate("ROLE_SHOP_USER", MERCHANT, cashier, UUID.randomUUID());
        LoyaltyUser self = customer(cashier);
        when(users.findOrCreatePending(TENANT, cashier, MERCHANT)).thenReturn(self);
        TransactionService service = transactionService(new LoyaltyProperties(null, null, null, null, null, null, null));

        assertThatThrownBy(() -> FraudEvidence.run(() -> service.post(TENANT, MERCHANT, earnTo(cashier),
                EarnChannel.TYPED_PHONE)))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> assertThat(e.getCode()).isEqualTo("SELF_EARN"));

        verify(fraud).record(eq(TENANT), any(), eq(MERCHANT), any(), eq(FraudAttempt.Reason.SELF_EARN),
                anyString(), any(), any());
        assertWrittenAfterTheTransaction();
    }

    @Test
    void aStaffRecipientEarn_writesItsEvidenceAfterTheEarnsTransaction() {
        authenticate("ROLE_SHOP_USER", MERCHANT, null, UUID.randomUUID());
        String colleague = "+263779999999";
        when(users.findOrCreatePending(TENANT, colleague, MERCHANT)).thenReturn(customer(colleague));
        when(staffRegistry.isStaffPhone(MERCHANT, colleague)).thenReturn(true);
        TransactionService service = transactionService(new LoyaltyProperties(null, null, null, null, null, null, null));

        assertThatThrownBy(() -> FraudEvidence.run(() -> service.post(TENANT, MERCHANT, earnTo(colleague),
                EarnChannel.TYPED_PHONE)))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("STAFF_RECIPIENT"));

        verify(fraud).record(eq(TENANT), any(), eq(MERCHANT), any(), eq(FraudAttempt.Reason.STAFF_RECIPIENT),
                anyString(), any(), any());
        assertWrittenAfterTheTransaction();
    }

    @Test
    void aRefusedAdjustment_writesItsEvidenceAfterTheAdjustmentsTransaction() {
        authenticate("ROLE_SHOP_ADMIN", MERCHANT, null, UUID.randomUUID());
        LoyaltyUser target = customer("+263771112223");
        when(users.require(TENANT, target.getId())).thenReturn(target);
        TransactionService service = transactionService(new LoyaltyProperties(null, null, null, null, null,
                new LoyaltyProperties.Adjustment(new BigDecimal("5000"), new BigDecimal("20000")), null));

        assertThatThrownBy(() -> FraudEvidence.run(() -> service.adjust(TENANT, target.getId(), MERCHANT,
                new BigDecimal("5001"), "too much")))
                .isInstanceOf(LoyaltyException.class);

        verify(fraud).record(eq(TENANT), eq(target.getId()), eq(MERCHANT), any(),
                eq(FraudAttempt.Reason.ADJUSTMENT_LIMIT), anyString(), any(), any());
        assertWrittenAfterTheTransaction();
    }

    @Test
    void anEvidenceWriteThatFails_neverReplacesTheEarnRefusal() {
        String cashier = "+263771234567";
        authenticate("ROLE_SHOP_USER", MERCHANT, cashier, UUID.randomUUID());
        when(users.findOrCreatePending(TENANT, cashier, MERCHANT)).thenReturn(customer(cashier));
        doAnswer(inv -> {
            throw new IllegalStateException("database down");
        }).when(fraud).record(any(), any(), any(), any(), any(), anyString(), any(), any());
        TransactionService service = transactionService(new LoyaltyProperties(null, null, null, null, null, null, null));

        // With a scope and without one: the refusal is what reaches the caller.
        assertThatThrownBy(() -> FraudEvidence.run(() -> service.post(TENANT, MERCHANT, earnTo(cashier),
                EarnChannel.TYPED_PHONE)))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> assertThat(e.getCode()).isEqualTo("SELF_EARN"));
        assertThatThrownBy(() -> service.post(TENANT, MERCHANT, earnTo(cashier), EarnChannel.TYPED_PHONE))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> assertThat(e.getCode()).isEqualTo("SELF_EARN"));
    }

    // ------------------------------------------------------------------ the scope itself

    @Test
    void aScopeOpenedInsideATransaction_addsNothing_andANestedScopeDefersToTheOuterOne() {
        List<String> order = new ArrayList<>();
        doAnswer(inv -> {
            order.add("written");
            return new FraudAttempt();
        }).when(fraud).record(any(), any(), any(), any(), any(), anyString(), any(), any());

        FraudEvidence.run(() -> {
            FraudEvidence.run(() -> {
                FraudEvidence.record(fraud, TENANT, null, MERCHANT, null, FraudAttempt.Reason.SELF_EARN,
                        "inner", null, null);
                order.add("inner ended");
                return null;
            });
            order.add("outer body ended");
            return null;
        });
        assertThat(order).containsExactly("inner ended", "outer body ended", "written");
        assertThat(FraudEvidence.deferring()).isFalse();
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.TransferProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.PointsLedgerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code GET /loyalty/users/me/transfer-limits} (2026-12-14): the Super app reads
 * the rules {@link TransferService} enforces, and the caller's count is taken by
 * the SAME query the transfer refuses on ({@code sentInWindow}). These cases pin
 * that the answer and the refusal agree, and that the read creates nothing.
 */
class TransferLimitsReadTest {

    private static final String PHONE = "+263770000001";
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID SENDER_ID = UUID.randomUUID();
    private static final UUID RECIPIENT_ID = UUID.randomUUID();

    private final UserService users = mock(UserService.class);
    private final WalletService walletService = mock(WalletService.class);
    private final PointsLedgerRepository ledger = mock(PointsLedgerRepository.class);
    private final TransferService service = new TransferService(users, walletService,
            mock(LoyaltyTransactionRepository.class), mock(MerchantRepository.class),
            mock(MemberActivityNotifier.class));

    private Wallet wallet;

    @BeforeEach
    void seed() {
        service.setLimits(TransferProperties.defaults(), ledger);
        when(users.recipientCountry()).thenReturn("ZW");
        wallet = new Wallet();
        wallet.setId(UUID.randomUUID());
        wallet.setPhoneNumber(PHONE);
        when(walletService.findMainWallet(PHONE)).thenReturn(Optional.of(wallet));
        when(walletService.mainWallet(PHONE)).thenReturn(wallet);
    }

    private void sent(long count) {
        when(ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(eq(wallet.getId()), eq("transfer-out"),
                any(Instant.class))).thenReturn(count);
    }

    @Test
    void theAnswerNamesTheEnforcedRules_andTheCallersCount() {
        sent(3);

        Dtos.TransferLimitsResponse r = service.limitsFor(PHONE);

        assertThat(r.minPoints()).isEqualTo(1);
        assertThat(r.wholePointsOnly()).isTrue();
        assertThat(r.maxPerWindow()).isEqualTo(20);
        assertThat(r.window()).isEqualTo("PT24H");
        assertThat(r.usedInWindow()).isEqualTo(3);
        assertThat(r.remainingInWindow()).isEqualTo(17);
        assertThat(r.recipientRule()).isEqualTo("LOCAL_MOBILE");
        assertThat(r.recipientCountry()).isEqualTo("ZW");
    }

    @Test
    void theReadAndTheTransferCountWithTheSameQuery_overTheSameWindow() {
        sent(20);

        Dtos.TransferLimitsResponse r = service.limitsFor(PHONE);
        assertThat(r.remainingInWindow()).isZero();

        // ...and the transfer, at that same count, refuses.
        LoyaltyUser sender = new LoyaltyUser();
        sender.setId(SENDER_ID);
        sender.setPhoneNumber(PHONE);
        when(users.require(TENANT, SENDER_ID)).thenReturn(sender);
        assertThatThrownBy(() -> service.transfer(TENANT,
                new Dtos.TransferRequest(SENDER_ID, RECIPIENT_ID, null, new BigDecimal("5"), null)))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TRANSFER_LIMIT_REACHED"));

        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);
        verify(ledger, times(2)).countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(
                eq(wallet.getId()), eq("transfer-out"), since.capture());
        Instant expected = Instant.now().minus(Duration.ofHours(24));
        for (Instant s : since.getAllValues()) {
            assertThat(s).isCloseTo(expected, within(Duration.ofSeconds(5)));
        }
    }

    @Test
    void remainingNeverGoesBelowZero() {
        sent(25);   // the limit was lowered after these were made
        assertThat(service.limitsFor(PHONE).remainingInWindow()).isZero();
    }

    @Test
    void aCallerWithNoWalletHasUsedNothing_andNothingIsCreated() {
        when(walletService.findMainWallet(PHONE)).thenReturn(Optional.empty());

        Dtos.TransferLimitsResponse r = service.limitsFor(PHONE);

        assertThat(r.usedInWindow()).isZero();
        assertThat(r.remainingInWindow()).isEqualTo(20);
        verify(walletService, never()).mainWallet(anyString());
        verify(ledger, never()).countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any());
        verify(ledger, never()).lockTransferSender(anyString());
    }

    @Test
    void theReadTakesNoLock() {
        sent(1);
        service.limitsFor(PHONE);
        verify(ledger, never()).lockTransferSender(anyString());
    }

    @Test
    void noCountOnThisCell_isNullNotZero() {
        service.setLimits(new TransferProperties(new BigDecimal("5"), 0, Duration.ofHours(1)), ledger);

        Dtos.TransferLimitsResponse r = service.limitsFor(PHONE);

        assertThat(r.minPoints()).isEqualTo(5);
        assertThat(r.maxPerWindow()).isNull();
        assertThat(r.usedInWindow()).isNull();
        assertThat(r.remainingInWindow()).isNull();
        assertThat(r.window()).isEqualTo("PT1H");
        verify(ledger, never()).countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any());
    }

    @Test
    void configuredValuesAreWhatTheAnswerSays() {
        service.setLimits(new TransferProperties(new BigDecimal("10.0000"), 5, Duration.ofMinutes(30)), ledger);
        sent(2);

        Dtos.TransferLimitsResponse r = service.limitsFor(PHONE);

        assertThat(List.of(r.minPoints(), (long) r.maxPerWindow(), r.usedInWindow(), r.remainingInWindow()))
                .containsExactly(10L, 5L, 2L, 3L);
        assertThat(r.window()).isEqualTo("PT30M");
    }
}

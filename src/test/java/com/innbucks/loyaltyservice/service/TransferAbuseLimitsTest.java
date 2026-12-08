package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.TransferProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.PhoneRegistrationRepository;
import com.innbucks.loyaltyservice.repository.PointsLedgerRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.util.MsisdnValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FC-84 (security review 2026-12-08): a points transfer is whole points, at
 * least a floor, a bounded number per sender, and only to a local mobile.
 *
 * <p>Before FC-84, 0.00004 points passed the "greater than zero" check, was
 * stored as 0 on both legs and still sent "you received points" to any number
 * in the world, creating an account for it; 0.00005 rounded to 0.0001 on the
 * credit leg. Each refusal case below fails on that code.
 */
class TransferAbuseLimitsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID SENDER_ID = UUID.randomUUID();
    private static final UUID RECIPIENT_ID = UUID.randomUUID();

    private final UserService users = mock(UserService.class);
    private final WalletService walletService = mock(WalletService.class);
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final PointsLedgerRepository ledger = mock(PointsLedgerRepository.class);
    private final MemberActivityNotifier notifier = mock(MemberActivityNotifier.class);

    private final TransferService service = new TransferService(users, walletService, transactions,
            mock(MerchantRepository.class), notifier);

    private Wallet from;

    @BeforeEach
    void seed() {
        service.setLimits(TransferProperties.defaults(), ledger);
        LoyaltyUser sender = user(SENDER_ID, "+263770000001");
        LoyaltyUser recipient = user(RECIPIENT_ID, "+263770000002");
        when(users.require(TENANT, SENDER_ID)).thenReturn(sender);
        when(users.require(TENANT, RECIPIENT_ID)).thenReturn(recipient);
        from = wallet(sender.getPhoneNumber());
        when(walletService.mainWallet(sender.getPhoneNumber())).thenReturn(from);
        when(walletService.mainWallet(recipient.getPhoneNumber())).thenReturn(wallet(recipient.getPhoneNumber()));
        when(walletService.apply(any(), any(), any(), any(), any())).thenReturn(new BigDecimal("90"));
        when(walletService.totalBalance(any())).thenReturn(new BigDecimal("90"));
    }

    private static LoyaltyUser user(UUID id, String phone) {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(id);
        u.setPhoneNumber(phone);
        u.setMerchantId(UUID.randomUUID());
        return u;
    }

    private static Wallet wallet(String phone) {
        Wallet w = new Wallet();
        w.setId(UUID.randomUUID());
        w.setPhoneNumber(phone);
        return w;
    }

    private static Dtos.TransferRequest toUser(String points) {
        return new Dtos.TransferRequest(SENDER_ID, RECIPIENT_ID, null, new BigDecimal(points), "gift");
    }

    private void assertRefused(Dtos.TransferRequest req, String code) {
        assertThatThrownBy(() -> service.transfer(TENANT, req))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> assertThat(e.getCode()).isEqualTo(code));
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
        verify(transactions, never()).save(any());
        verify(notifier, never()).notifyTransferReceived(any(), any(), any());
        verify(users, never()).findOrCreatePending(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.00004", "0.00005", "0.5", "2.5", "10.0001"})
    @DisplayName("a fraction of a point is refused before anything moves, and nobody is messaged")
    void aFractionOfAPoint_isRefused(String points) {
        assertRefused(toUser(points), "TRANSFER_WHOLE_POINTS_ONLY");
    }

    @Test
    void theRefusalSaysWhy() {
        assertThatThrownBy(() -> service.transfer(TENANT, toUser("0.00004")))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus().value()).isEqualTo(400);
                    assertThat(e.getMessage()).isEqualTo("Points can only be transferred in whole numbers.");
                });
    }

    @Test
    @DisplayName("whole points written with trailing zeros (\"250.0000\") still transfer")
    void wholePointsWithTrailingZeros_transfer() {
        service.transfer(TENANT, toUser("250.0000"));
        verify(walletService, org.mockito.Mockito.times(2)).apply(any(), any(), any(), any(), any());
    }

    @Test
    void belowTheConfiguredMinimum_isRefused() {
        service.setLimits(new TransferProperties(new BigDecimal("5"), null, null), ledger);
        assertThatThrownBy(() -> service.transfer(TENANT, toUser("4")))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("TRANSFER_BELOW_MINIMUM");
                    assertThat(e.getMessage()).isEqualTo("You can transfer at least 5 points.");
                });
        service.transfer(TENANT, toUser("5"));
    }

    @Test
    void theDefaultMinimum_isOneWholePoint() {
        assertThat(TransferProperties.defaults().minPoints()).isEqualByComparingTo("1");
        assertThat(TransferProperties.defaults().maxPerWindow()).isEqualTo(20);
        assertThat(TransferProperties.defaults().window()).isEqualTo(Duration.ofHours(24));
        service.transfer(TENANT, toUser("1"));
    }

    @Test
    void aMinimumThatIsNotAWholePositiveNumber_failsTheBoot() {
        assertThatThrownBy(() -> new TransferProperties(new BigDecimal("0.5"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransferProperties(BigDecimal.ZERO, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("the sender's 21st transfer in the window is 429, counted under the sender's lock")
    void theSendersLimit_isA429_takenUnderTheLock() {
        when(ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(eq(from.getId()), eq("transfer-out"),
                any(Instant.class))).thenReturn(20L);

        assertThatThrownBy(() -> service.transfer(TENANT, toUser("10")))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus().value()).isEqualTo(429);
                    assertThat(e.getCode()).isEqualTo("TRANSFER_LIMIT_REACHED");
                    assertThat(e.getMessage())
                            .isEqualTo("You've made 20 transfers in the last 24 hours. Please try again later.");
                });
        InOrder order = inOrder(ledger);
        order.verify(ledger).lockTransferSender(from.getId().toString());
        order.verify(ledger).countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
        verify(notifier, never()).notifyTransferReceived(any(), any(), any());
    }

    @Test
    @DisplayName("a refused phone transfer creates no account for the number it named")
    void aRefusedPhoneTransfer_createsNoAccount() {
        when(ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(20L);
        assertRefused(new Dtos.TransferRequest(SENDER_ID, null, "+263779990001", new BigDecimal("10"), null),
                "TRANSFER_LIMIT_REACHED");
    }

    @Test
    void underTheLimit_transfers_andTheCountWindowIsTheConfiguredOne() {
        when(ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(19L);
        Instant before = Instant.now();

        service.transfer(TENANT, toUser("10"));

        org.mockito.ArgumentCaptor<Instant> since = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(ledger).countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(eq(from.getId()), eq("transfer-out"),
                since.capture());
        assertThat(since.getValue()).isBetween(before.minus(Duration.ofHours(24)).minusSeconds(1),
                Instant.now().minus(Duration.ofHours(24)));
        verify(walletService).apply(eq(from.getId()), any(), any(), eq("transfer-out"), any());
    }

    @Test
    void aWindowOfNoCount_turnsTheLimitOff() {
        service.setLimits(new TransferProperties(null, 0, null), ledger);
        service.transfer(TENANT, toUser("10"));
        verify(ledger, never()).lockTransferSender(anyString());
    }

    @Test
    @DisplayName("a phone recipient goes through the local-mobile rule")
    void aPhoneRecipient_isCheckedForALocalMobile() {
        when(users.normalizeLocalMobile("+12025550123")).thenThrow(LoyaltyException.badRequest(
                "RECIPIENT_NOT_LOCAL_MOBILE", "Points can only be sent to a local mobile number."));
        assertRefused(new Dtos.TransferRequest(SENDER_ID, null, "+12025550123", new BigDecimal("10"), null),
                "RECIPIENT_NOT_LOCAL_MOBILE");
    }

    // --------------------------------------------------- the phone rule itself

    private final UserService realUsers = new UserService(mock(LoyaltyUserRepository.class),
            mock(WalletRepository.class), mock(UserServiceClient.class), mock(LoyaltyMetrics.class),
            mock(PhoneRegistrationRepository.class), mock(OnDemandEligibilityCheck.class));

    @ParameterizedTest
    @ValueSource(strings = {"0771234567", "+263771234567", "263782606983", "0712345678", "0733123456"})
    void aZimbabweMobile_inAnySpelling_isAccepted(String raw) {
        assertThat(realUsers.normalizeLocalMobile(raw)).startsWith("+2637");
    }

    @ParameterizedTest
    @ValueSource(strings = {"+12025550123", "+447911123456", "+27821234567", "+254712345678", "0242700000"})
    @DisplayName("another country's number, or a Zimbabwe landline, is RECIPIENT_NOT_LOCAL_MOBILE")
    void anyOtherNumber_isRefused(String raw) {
        assertThatThrownBy(() -> realUsers.normalizeLocalMobile(raw))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("RECIPIENT_NOT_LOCAL_MOBILE");
                    assertThat(e.getMessage()).isEqualTo("Points can only be sent to a local mobile number.");
                });
    }

    @Test
    void anUnparseableNumber_keepsItsBadPhone() {
        assertThatThrownBy(() -> realUsers.normalizeLocalMobile("not a phone"))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> assertThat(e.getCode()).isEqualTo("BAD_PHONE"));
    }

    @Test
    void isLocalMobile_readsTheNumbersOwnCountry() {
        assertThat(MsisdnValidator.isLocalMobile("+263771234567", "ZW")).isTrue();
        assertThat(MsisdnValidator.isLocalMobile("+254712345678", "ZW")).isFalse();
        assertThat(MsisdnValidator.isLocalMobile("+254712345678", "KE")).isTrue();
        assertThat(MsisdnValidator.isLocalMobile(null, "ZW")).isFalse();
    }
}

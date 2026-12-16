package com.innbucks.loyaltyservice.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.TransferProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.PointsLedgerRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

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
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The transfer value limits (2026-12-16): at most {@code max-points-per-transfer}
 * in one transfer and {@code max-points-per-window} sent out of one wallet in the
 * window, in the three modes, under the SAME sender lock as the FC-84 count and
 * before the recipient is resolved. The transfer-limits read shows them only
 * where they are enforced.
 */
class TransferValueLimitsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID SENDER_ID = UUID.randomUUID();
    private static final UUID RECIPIENT_ID = UUID.randomUUID();
    private static final String SENDER_PHONE = "+263770000001";

    private final UserService users = mock(UserService.class);
    private final WalletService walletService = mock(WalletService.class);
    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final PointsLedgerRepository ledger = mock(PointsLedgerRepository.class);
    private final MemberActivityNotifier notifier = mock(MemberActivityNotifier.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final TransferService service = new TransferService(users, walletService, transactions,
            mock(MerchantRepository.class), notifier);

    private Wallet from;
    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void seed() {
        service.setValueLimitMetrics(new LoyaltyMetrics(registry));
        LoyaltyUser sender = user(SENDER_ID, SENDER_PHONE);
        LoyaltyUser recipient = user(RECIPIENT_ID, "+263770000002");
        when(users.require(TENANT, SENDER_ID)).thenReturn(sender);
        when(users.require(TENANT, RECIPIENT_ID)).thenReturn(recipient);
        when(users.recipientCountry()).thenReturn("ZW");
        from = wallet(SENDER_PHONE);
        when(walletService.mainWallet(SENDER_PHONE)).thenReturn(from);
        when(walletService.findMainWallet(SENDER_PHONE)).thenReturn(Optional.of(from));
        when(walletService.mainWallet(recipient.getPhoneNumber())).thenReturn(wallet(recipient.getPhoneNumber()));
        when(walletService.apply(any(), any(), any(), any(), any())).thenReturn(new BigDecimal("90"));
        when(walletService.totalBalance(any())).thenReturn(new BigDecimal("90"));

        logger = (Logger) LoggerFactory.getLogger(TransferService.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    private void limits(LimitMode mode) {
        limits(mode, 20);
    }

    private void limits(LimitMode mode, int maxPerWindow) {
        service.setLimits(new TransferProperties(null, maxPerWindow, null, mode, null, null), ledger);
    }

    /** What the sender's wallet already sent in the window: the transfer-out rows' (negative) deltas. */
    private void sent(String points) {
        when(ledger.sumDeltaByWalletIdAndReasonSince(eq(from.getId()), eq("transfer-out"), any(Instant.class)))
                .thenReturn(new BigDecimal(points).negate());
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

    private static Dtos.TransferRequest toPhone(String points) {
        return new Dtos.TransferRequest(SENDER_ID, null, "+263779990001", new BigDecimal(points), null);
    }

    private double count(String check, String outcome) {
        return registry.get("loyalty.transfer.value_limit").tag("check", check).tag("outcome", outcome)
                .counter().count();
    }

    private void assertNothingMoved() {
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
        verify(transactions, never()).save(any());
        verify(notifier, never()).notifyTransferReceived(any(), any(), any());
        verify(users, never()).findOrCreatePending(any(), any(), any());
    }

    // ------------------------------------------------------------------ metrics

    @Test
    void everySeriesIsRegisteredAtZero() {
        for (String check : List.of("per_transfer", "per_window")) {
            for (String outcome : List.of("would_refuse", "refused")) {
                assertThat(count(check, outcome)).isZero();
            }
        }
    }

    // ------------------------------------------------------------------ OFF

    @Test
    @DisplayName("OFF: no value check, no sum, no metric; with the count off too, no lock")
    void off_checksNothing() {
        limits(LimitMode.OFF, 0);

        service.transfer(TENANT, toUser("99999999"));

        verify(ledger, never()).lockTransferSender(anyString());
        verify(ledger, never()).sumDeltaByWalletIdAndReasonSince(any(), any(), any());
        assertThat(registry.get("loyalty.transfer.value_limit").counters())
                .allSatisfy(c -> assertThat(c.count()).isZero());
    }

    @Test
    @DisplayName("a TransferService built by hand (no metrics wired) checks no value limit, as before")
    void unwired_checksNoValueLimit() {
        TransferService handBuilt = new TransferService(users, walletService, transactions,
                mock(MerchantRepository.class), notifier);
        handBuilt.setLimits(new TransferProperties(null, 0, null, LimitMode.ENFORCE, null, null), ledger);

        handBuilt.transfer(TENANT, toUser("99999999"));

        verify(ledger, never()).lockTransferSender(anyString());
        verify(ledger, never()).sumDeltaByWalletIdAndReasonSince(any(), any(), any());
    }

    // ------------------------------------------------------------------ per transfer

    @Test
    void watch_aTransferAboveTheMaximum_goesThrough_andIsCounted() {
        limits(LimitMode.WATCH);
        sent("0");

        service.transfer(TENANT, toUser("50001"));

        verify(walletService, times(2)).apply(any(), any(), any(), any(), any());
        assertThat(count("per_transfer", "would_refuse")).isEqualTo(1);
        assertThat(count("per_transfer", "refused")).isZero();
    }

    @Test
    void enforce_aTransferAboveTheMaximum_is400_andNothingMoves() {
        limits(LimitMode.ENFORCE);
        sent("0");

        assertThatThrownBy(() -> service.transfer(TENANT, toPhone("50001")))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus().value()).isEqualTo(400);
                    assertThat(e.getCode()).isEqualTo("TRANSFER_ABOVE_MAXIMUM");
                    assertThat(e.getMessage()).isEqualTo("You can transfer at most 50000 points at a time.");
                });
        assertNothingMoved();
        assertThat(count("per_transfer", "refused")).isEqualTo(1);
    }

    @Test
    void enforce_exactlyTheMaximum_transfers() {
        limits(LimitMode.ENFORCE);
        sent("0");
        service.transfer(TENANT, toUser("50000"));
        assertThat(count("per_transfer", "refused")).isZero();
    }

    @Test
    void theConfiguredMaximum_isInTheMessage_singularForOne() {
        service.setLimits(new TransferProperties(null, 20, null, LimitMode.ENFORCE, BigDecimal.ONE, null), ledger);
        sent("0");
        assertThatThrownBy(() -> service.transfer(TENANT, toUser("2")))
                .isInstanceOfSatisfying(LoyaltyException.class, e ->
                        assertThat(e.getMessage()).isEqualTo("You can transfer at most 1 point at a time."));
    }

    // ------------------------------------------------------------------ per window

    @Test
    void watch_aTransferPastTheWindowLimit_goesThrough_andIsCounted() {
        limits(LimitMode.WATCH);
        sent("99000");

        service.transfer(TENANT, toUser("1001"));

        verify(walletService, times(2)).apply(any(), any(), any(), any(), any());
        assertThat(count("per_window", "would_refuse")).isEqualTo(1);
    }

    @Test
    void enforce_aTransferPastTheWindowLimit_is429_andCreatesNoAccount() {
        limits(LimitMode.ENFORCE);
        sent("99000");

        assertThatThrownBy(() -> service.transfer(TENANT, toPhone("1001")))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus().value()).isEqualTo(429);
                    assertThat(e.getCode()).isEqualTo("TRANSFER_VALUE_LIMIT_REACHED");
                    assertThat(e.getMessage()).isEqualTo("You can transfer at most 100000 points in 24 hours.");
                });
        assertNothingMoved();
        assertThat(count("per_window", "refused")).isEqualTo(1);
    }

    @Test
    void enforce_upToTheWindowLimit_transfers() {
        limits(LimitMode.ENFORCE);
        sent("99000");
        service.transfer(TENANT, toUser("1000"));
        assertThat(count("per_window", "refused")).isZero();
    }

    @Test
    void theWindowMessage_rendersTheConfiguredWindow() {
        service.setLimits(new TransferProperties(null, 20, Duration.ofHours(1), LimitMode.ENFORCE, null,
                new BigDecimal("500")), ledger);
        sent("0");
        assertThatThrownBy(() -> service.transfer(TENANT, toUser("501")))
                .isInstanceOfSatisfying(LoyaltyException.class, e ->
                        assertThat(e.getMessage()).isEqualTo("You can transfer at most 500 points in 1 hour."));
        assertThat(TransferService.inHours(Duration.ofHours(24))).isEqualTo("24 hours");
        assertThat(TransferService.inHours(Duration.ofMinutes(90))).isEqualTo("90 minutes");
    }

    // ------------------------------------------------------------------ the lock and the order

    @Test
    @DisplayName("count, then per transfer, then the window sum: all under the ONE sender lock, before the recipient")
    void allUnderTheSameLock_beforeTheRecipient() {
        limits(LimitMode.WATCH);
        sent("0");
        LoyaltyUser newcomer = user(UUID.randomUUID(), "+263779990001");
        when(users.normalizeLocalMobile("+263779990001")).thenReturn("+263779990001");
        when(users.findOrCreatePending(eq(TENANT), eq("+263779990001"), any())).thenReturn(newcomer);
        when(walletService.mainWallet("+263779990001")).thenReturn(wallet("+263779990001"));

        service.transfer(TENANT, toPhone("10"));

        InOrder order = inOrder(ledger, users);
        order.verify(ledger).lockTransferSender(from.getId().toString());
        order.verify(ledger).countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any());
        order.verify(ledger).sumDeltaByWalletIdAndReasonSince(eq(from.getId()), eq("transfer-out"), any());
        order.verify(users).findOrCreatePending(any(), any(), any());
        verify(ledger, times(1)).lockTransferSender(anyString());
    }

    @Test
    void withTheCountOff_theValueWindowStillTakesTheLock() {
        limits(LimitMode.ENFORCE, 0);
        sent("0");

        service.transfer(TENANT, toUser("10"));

        verify(ledger).lockTransferSender(from.getId().toString());
        verify(ledger, never()).countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any());
    }

    @Test
    void theCountRefusesFirst_asBefore() {
        limits(LimitMode.ENFORCE);
        when(ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(20L);

        assertThatThrownBy(() -> service.transfer(TENANT, toUser("99999")))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TRANSFER_LIMIT_REACHED"));
        verify(ledger, never()).sumDeltaByWalletIdAndReasonSince(any(), any(), any());
    }

    @Test
    void theWindowIsTheConfiguredOne() {
        service.setLimits(new TransferProperties(null, 20, Duration.ofHours(6), LimitMode.WATCH, null, null),
                ledger);
        sent("0");
        Instant before = Instant.now();

        service.transfer(TENANT, toUser("10"));

        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);
        verify(ledger).sumDeltaByWalletIdAndReasonSince(eq(from.getId()), eq("transfer-out"), since.capture());
        assertThat(since.getValue()).isCloseTo(before.minus(Duration.ofHours(6)), within(Duration.ofSeconds(5)));
    }

    // ------------------------------------------------------------------ the transfer QR

    @Test
    void aTransferQr_aboveTheMaximum_isCountedInWatch_andRefusedWhenEnforced() {
        limits(LimitMode.WATCH);
        service.requireTransferable(new BigDecimal("60000"));
        assertThat(count("per_transfer", "would_refuse")).isEqualTo(1);

        limits(LimitMode.ENFORCE);
        assertThatThrownBy(() -> service.requireTransferable(new BigDecimal("60000")))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TRANSFER_ABOVE_MAXIMUM"));
        service.requireTransferable(new BigDecimal("50000"));
        assertThat(count("per_transfer", "refused")).isEqualTo(1);
        // The QR issue takes no lock and reads no ledger.
        verify(ledger, never()).lockTransferSender(anyString());
    }

    // ------------------------------------------------------------------ the WARN

    @Test
    @DisplayName("one WARN per check and wallet, naming the wallet and the numbers, never the phone")
    void theWarning_isThrottled_andNamesNoPhone() {
        limits(LimitMode.WATCH);
        sent("0");

        service.transfer(TENANT, toUser("60000"));
        service.transfer(TENANT, toUser("60000"));

        List<ILoggingEvent> warnings = appender.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
        assertThat(warnings).singleElement().satisfies(e -> {
            assertThat(e.getFormattedMessage()).contains("per_transfer", "would refuse", from.getId().toString(),
                    "points=60000", "limit=50000");
            assertThat(e.getFormattedMessage()).doesNotContain("263770000001");
        });
        assertThat(count("per_transfer", "would_refuse")).isEqualTo(2);
    }

    // ------------------------------------------------------------------ the read

    @Test
    @DisplayName("watch mode: the transfer-limits answer is exactly what it was, with no value fields")
    void watch_theReadIsUnchanged() {
        limits(LimitMode.WATCH);
        sent("2500");
        when(ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(3L);

        Dtos.TransferLimitsResponse r = service.limitsFor(SENDER_PHONE);

        assertThat(r).isEqualTo(new Dtos.TransferLimitsResponse(1, true, 20, "PT24H", 3L, 17L, "LOCAL_MOBILE",
                "ZW"));
        // The four value keys are left out, not written as null (the byte-for-byte
        // body through the real MVC stack is TransferLimitsWatchModeBodyTest).
        assertThat(json(r)).doesNotContain("maxPointsPerTransfer", "maxPointsPerWindow",
                "pointsTransferredInWindow", "pointsLeftInWindow");
        verify(ledger, never()).sumDeltaByWalletIdAndReasonSince(any(), any(), any());
        verify(ledger, never()).lockTransferSender(anyString());
    }

    @Test
    void enforce_theReadAddsTheValueFields() {
        limits(LimitMode.ENFORCE);
        sent("2500");
        when(ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(3L);

        Dtos.TransferLimitsResponse r = service.limitsFor(SENDER_PHONE);

        assertThat(r.maxPointsPerTransfer()).isEqualTo(50000L);
        assertThat(r.maxPointsPerWindow()).isEqualTo(100000L);
        assertThat(r.pointsTransferredInWindow()).isEqualTo(2500L);
        assertThat(r.pointsLeftInWindow()).isEqualTo(97500L);
        assertThat(json(r)).contains("\"maxPointsPerTransfer\":50000", "\"maxPointsPerWindow\":100000",
                "\"pointsTransferredInWindow\":2500", "\"pointsLeftInWindow\":97500");
        verify(ledger, never()).lockTransferSender(anyString());
    }

    @Test
    void enforce_aCallerWithNoWallet_hasSentNothing_andLeftNeverGoesBelowZero() {
        limits(LimitMode.ENFORCE);
        when(walletService.findMainWallet("+263770000099")).thenReturn(Optional.empty());
        Dtos.TransferLimitsResponse none = service.limitsFor("+263770000099");
        assertThat(none.pointsTransferredInWindow()).isZero();
        assertThat(none.pointsLeftInWindow()).isEqualTo(100000L);

        sent("150000");   // the limit was lowered after these were sent
        assertThat(service.limitsFor(SENDER_PHONE).pointsLeftInWindow()).isZero();
    }

    @Test
    void theProperties_defaultToWatch_andRefuseNonsense() {
        TransferProperties d = TransferProperties.defaults();
        assertThat(d.valueLimits()).isEqualTo(LimitMode.WATCH);
        assertThat(d.maxPointsPerTransfer()).isEqualByComparingTo("50000");
        assertThat(d.maxPointsPerWindow()).isEqualByComparingTo("100000");
        assertThat(new TransferProperties(null, null, null).valueLimits()).isEqualTo(LimitMode.WATCH);
        assertThatThrownBy(() -> new TransferProperties(null, null, null, null, new BigDecimal("0.5"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransferProperties(null, null, null, null, null, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransferProperties(new BigDecimal("10"), null, null, null, new BigDecimal("5"),
                null)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("min-points");
    }

    /** What Spring MVC (Jackson 3) writes for the answer. */
    private static String json(Object value) {
        return tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(value);
    }
}

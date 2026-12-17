package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.QrLimitProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.QrToken;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.QrTokenRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The QR limits (2026-12-17): the TTL cap, the live-QR cap per issuer and the
 * consume-miss evidence budget, each by caller kind and mode, and their wiring
 * in {@link QrService} (issued_by stamped, refusals before the row is saved, a
 * suppressed QR_NOT_FOUND row with the same 404).
 */
class QrLimitsTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private static final UUID CUSTOMER_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SUPERVISOR_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");

    private QrTokenRepository qrs;
    private FixedWindowCounter counter;
    private SimpleMeterRegistry registry;

    @BeforeEach
    void setUp() {
        qrs = mock(QrTokenRepository.class);
        counter = mock(FixedWindowCounter.class);
        registry = new SimpleMeterRegistry();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private QrLimits limits(QrLimitProperties props) {
        return new QrLimits(props, qrs, counter, registry, Clock.fixed(NOW, ZoneOffset.UTC), false);
    }

    private static QrLimitProperties props(LimitMode till, LimitMode customer) {
        return new QrLimitProperties(till, customer, 900, 3, 2);
    }

    private static void signIn(String subject, CallerDetails details, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken(subject, null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(details);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void asCustomer() {
        signIn("+263771234567", new CallerDetails(null, null, "+263771234567", CUSTOMER_ID, null, true),
                "ROLE_CUSTOMER");
    }

    private static void asSupervisor() {
        signIn("supervisor@shop.co.zw", new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), null,
                SUPERVISOR_ID, null, false), "ROLE_SHOP_ADMIN");
    }

    private double limit(String check, String caller, String outcome) {
        var c = registry.find(QrLimits.LIMIT_METRIC).tag("check", check).tag("caller", caller)
                .tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    private double miss(String outcome) {
        var c = registry.find(QrLimits.MISS_METRIC).tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    // ------------------------------------------------------------ series

    @Test
    void everySeries_isRegisteredAtZero() {
        limits(QrLimitProperties.defaults());
        for (String caller : List.of("till", "customer")) {
            assertThat(limit("ttl", caller, "would_clamp")).isZero();
            assertThat(limit("ttl", caller, "clamped")).isZero();
            assertThat(limit("live", caller, "would_refuse")).isZero();
            assertThat(limit("live", caller, "refused")).isZero();
        }
        assertThat(miss("recorded")).isZero();
        assertThat(miss("not_recorded")).isZero();
        assertThat(miss("unchecked")).isZero();
    }

    // ------------------------------------------------------------ TTL

    @Test
    void aCustomersLongTtl_isLoweredToTheCap() {
        asCustomer();
        assertThat(limits(QrLimitProperties.defaults()).ttl(86_400)).isEqualTo(900);
        assertThat(limit("ttl", "customer", "clamped")).isEqualTo(1);
    }

    @Test
    void aTillsLongTtl_inWatchMode_isKept_andCounted() {
        asSupervisor();
        assertThat(limits(QrLimitProperties.defaults()).ttl(86_400)).isEqualTo(86_400);
        assertThat(limit("ttl", "till", "would_clamp")).isEqualTo(1);
        assertThat(limit("ttl", "till", "clamped")).isZero();
    }

    @Test
    void aTtlWithinTheCap_isUntouched_andNotCounted() {
        asCustomer();
        assertThat(limits(QrLimitProperties.defaults()).ttl(900)).isEqualTo(900);
        assertThat(limit("ttl", "customer", "clamped")).isZero();
    }

    @Test
    void anEnforcedTill_isLowered_andOff_isNot() {
        asSupervisor();
        assertThat(limits(props(LimitMode.ENFORCE, LimitMode.ENFORCE)).ttl(5000)).isEqualTo(900);
        assertThat(limits(props(LimitMode.OFF, LimitMode.ENFORCE)).ttl(5000)).isEqualTo(5000);
    }

    // ------------------------------------------------------------ live cap

    @Test
    void aCustomerAtTheCap_isRefused_underTheIssuerLock_withRetryAfterTheFirstExpiry() {
        asCustomer();
        when(qrs.countLiveIssuedBy(CUSTOMER_ID, NOW)).thenReturn(3L);
        when(qrs.firstLiveExpiryIssuedBy(CUSTOMER_ID, NOW)).thenReturn(NOW.plusSeconds(120));
        assertThatThrownBy(() -> limits(props(LimitMode.WATCH, LimitMode.ENFORCE)).requireRoomForLive(CUSTOMER_ID))
                .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("QR_LIMIT_REACHED");
                    assertThat(e.getMessage()).isEqualTo(
                            "You have too many QR codes waiting to be scanned. Use one or let it expire, then try again.");
                    assertThat(e.getRetryAfterSeconds()).isEqualTo(121);
                });
        verify(qrs).lockIssuer(CUSTOMER_ID.toString());
        assertThat(limit("live", "customer", "refused")).isEqualTo(1);
    }

    @Test
    void aCustomerUnderTheCap_isAllowed() {
        asCustomer();
        when(qrs.countLiveIssuedBy(CUSTOMER_ID, NOW)).thenReturn(2L);
        limits(props(LimitMode.WATCH, LimitMode.ENFORCE)).requireRoomForLive(CUSTOMER_ID);
        assertThat(limit("live", "customer", "refused")).isZero();
    }

    @Test
    void aTillAtTheCap_inWatchMode_isCounted_allowed_andTakesNoLock() {
        asSupervisor();
        when(qrs.countLiveIssuedBy(SUPERVISOR_ID, NOW)).thenReturn(60L);
        limits(QrLimitProperties.defaults()).requireRoomForLive(SUPERVISOR_ID);
        assertThat(limit("live", "till", "would_refuse")).isEqualTo(1);
        verify(qrs, never()).lockIssuer(any());
    }

    @Test
    void noIssuer_orNoCap_countsNothing() {
        asCustomer();
        limits(QrLimitProperties.defaults()).requireRoomForLive(null);
        limits(new QrLimitProperties(null, null, null, 0, null)).requireRoomForLive(CUSTOMER_ID);
        verify(qrs, never()).countLiveIssuedBy(any(), any());
    }

    // ------------------------------------------------------------ miss evidence

    @Test
    void missEvidence_isWrittenUpToTheBudget_thenNot() {
        asCustomer();
        QrLimits l = limits(props(LimitMode.WATCH, LimitMode.ENFORCE));
        when(counter.count(anyList(), anyList()))
                .thenReturn(List.of(new FixedWindowCounter.Window(2, 1000)))
                .thenReturn(List.of(new FixedWindowCounter.Window(3, 1000)));
        assertThat(l.recordMissEvidence()).isTrue();
        assertThat(l.recordMissEvidence()).isFalse();
        assertThat(miss("recorded")).isEqualTo(1);
        assertThat(miss("not_recorded")).isEqualTo(1);
        verify(counter, org.mockito.Mockito.times(2)).count(
                eq(List.of(QrLimits.MISS_KEY_PREFIX + FixedWindowCounter.ref("user:" + CUSTOMER_ID))),
                eq(List.of(Duration.ofHours(1))));
    }

    @Test
    void missEvidence_withRedisUnavailable_isWritten() {
        asCustomer();
        when(counter.count(anyList(), anyList())).thenReturn(null);
        assertThat(limits(QrLimitProperties.defaults()).recordMissEvidence()).isTrue();
        assertThat(miss("unchecked")).isEqualTo(1);
    }

    // ------------------------------------------------------------ QrService wiring

    private final TransactionService transactionService = mock(TransactionService.class);
    private final TransferService transferService = mock(TransferService.class);
    private final FraudService fraud = mock(FraudService.class);
    private final UserService userService = mock(UserService.class);

    private QrService qrService(QrLimits limits) {
        QrService s = new QrService(qrs, transactionService, transferService, fraud, userService,
                new MerchantAuthz(mock(MerchantRepository.class), mock(ShopRepository.class)),
                mock(StaffRegistry.class),
                new LoyaltyProperties(null, new LoyaltyProperties.Qr(
                        "unit-test-qr-secret-unit-test-qr-secret-unit-test", 300), null, null, null, null, null),
                new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"));
        s.setQrLimits(limits);
        return s;
    }

    private Dtos.QrIssueRequest transferQr(UUID wallet, Integer ttl) {
        when(userService.require(any(), eq(wallet))).thenReturn(mock(LoyaltyUser.class));
        return new Dtos.QrIssueRequest(QrToken.SourceType.USER, wallet, TransactionType.TRANSFER, null, "USD", ttl);
    }

    @Test
    void issue_stampsTheIssuer_andLowersACustomersTtl() {
        asCustomer();
        UUID wallet = UUID.randomUUID();
        Instant before = Instant.now();
        Dtos.QrPayload payload = qrService(limits(QrLimitProperties.defaults()))
                .issue(UUID.randomUUID(), transferQr(wallet, 86_400));
        ArgumentCaptor<QrToken> saved = ArgumentCaptor.forClass(QrToken.class);
        verify(qrs).save(saved.capture());
        assertThat(saved.getValue().getIssuedBy()).isEqualTo(CUSTOMER_ID);
        assertThat(payload.expiresAt()).isCloseTo(before.plusSeconds(900), within(Duration.ofSeconds(5)));
    }

    @Test
    void issue_withoutAUserIdOnTheToken_stampsTheSendersAccount() {
        signIn("+263771234567", new CallerDetails(null, null, "+263771234567", null, null, true), "ROLE_CUSTOMER");
        UUID wallet = UUID.randomUUID();
        qrService(limits(QrLimitProperties.defaults())).issue(UUID.randomUUID(), transferQr(wallet, null));
        ArgumentCaptor<QrToken> saved = ArgumentCaptor.forClass(QrToken.class);
        verify(qrs).save(saved.capture());
        assertThat(saved.getValue().getIssuedBy()).isEqualTo(wallet);
    }

    @Test
    void issue_atTheLiveCap_isRefusedBeforeTheRowIsSaved() {
        asCustomer();
        when(qrs.countLiveIssuedBy(eq(CUSTOMER_ID), any())).thenReturn(50L);
        UUID wallet = UUID.randomUUID();
        assertThatThrownBy(() -> qrService(new QrLimits(QrLimitProperties.defaults(), qrs, counter, registry,
                Clock.systemUTC(), false)).issue(UUID.randomUUID(), transferQr(wallet, null)))
                .isInstanceOf(TooManyRequestsException.class);
        verify(qrs, never()).save(any());
    }

    @Test
    void consume_ofAnUnknownToken_overTheMissBudget_answersTheSame404_andWritesNoRow() {
        asCustomer();
        UUID tenant = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        when(userService.require(tenant, account)).thenReturn(mock(LoyaltyUser.class));
        when(qrs.lockByToken("nope")).thenReturn(Optional.empty());
        when(counter.count(anyList(), anyList())).thenReturn(List.of(new FixedWindowCounter.Window(21, 1000)));
        QrService s = qrService(limits(QrLimitProperties.defaults()));
        assertThatThrownBy(() -> s.consume(tenant, new Dtos.QrConsumeRequest("nope", "sig", account, null)))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("NOT_FOUND");
                    assertThat(e.getMessage()).isEqualTo("This QR code is invalid or has expired.");
                });
        verify(fraud, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void consume_ofAnUnknownToken_withinTheMissBudget_writesTheRow() {
        asCustomer();
        UUID tenant = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        when(userService.require(tenant, account)).thenReturn(mock(LoyaltyUser.class));
        when(qrs.lockByToken("nope")).thenReturn(Optional.empty());
        when(counter.count(anyList(), anyList())).thenReturn(List.of(new FixedWindowCounter.Window(1, 1000)));
        QrService s = qrService(limits(QrLimitProperties.defaults()));
        assertThatThrownBy(() -> s.consume(tenant, new Dtos.QrConsumeRequest("nope", "sig", account, null)))
                .isInstanceOf(LoyaltyException.class);
        verify(fraud).record(eq(tenant), eq(account), any(), any(), eq(FraudAttempt.Reason.QR_NOT_FOUND), any(),
                any(), any());
    }
}

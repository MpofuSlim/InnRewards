package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.TillPresenceProperties;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.PresenceAttemptsLockedException;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The till's side of presence codes, with the code store mocked and the
 * lockout on its in-memory store (Redis absent): who may present a code, the
 * opaque refusal, the per-till and per-shop lockouts, the switch, the
 * finish calls and the metrics.
 */
class TillPresenceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final String PHONE = "+263771234567";

    private final PresenceCodeService codes = mock(PresenceCodeService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private TillPresence presence(boolean required) {
        TillPresenceProperties props = new TillPresenceProperties(required, null, null, Duration.ofMinutes(15),
                5, 20, Duration.ofMinutes(30), 1000);
        @SuppressWarnings("unchecked")
        ObjectProvider<StringRedisTemplate> noRedis = mock(ObjectProvider.class);
        when(codes.tillRef(anyString())).thenAnswer(inv -> "ref-" + inv.getArgument(0));
        return new TillPresence(props, codes, new PresenceCodeGuard(props, noRedis, Clock.systemUTC()),
                new LoyaltyMetrics(registry));
    }

    private static UUID asTill(String role) {
        UUID account = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken("pos-key:" + account, null,
                java.util.List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), null, account));
        SecurityContextHolder.getContext().setAuthentication(auth);
        return account;
    }

    private static void asCustomer() {
        var auth = new UsernamePasswordAuthenticationToken("+263771234567", null,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, PHONE, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private void codeResolves(PresenceCodeService.Outcome outcome) {
        when(codes.resolve(anyString(), any(), anyString(), any(), any(), any())).thenReturn(
                outcome == PresenceCodeService.Outcome.MISS ? PresenceCodeService.Resolution.MISS
                        : new PresenceCodeService.Resolution(outcome, PHONE, "loyalty:presence:c:x", true));
    }

    private double count(String outcome) {
        return registry.counter("loyalty.presence.code", "outcome", outcome).count();
    }

    @Test
    void everyOutcomeIsRegisteredAtZero() {
        presence(false);
        for (String outcome : LoyaltyMetrics.PRESENCE_CODE_OUTCOMES) {
            assertThat(registry.find("loyalty.presence.code").tag("outcome", outcome).counter())
                    .as(outcome).isNotNull();
        }
        for (String endpoint : LoyaltyMetrics.TILL_PHONE_FORM_ENDPOINTS) {
            assertThat(registry.find("loyalty.till.phone_form").tag("endpoint", endpoint)
                    .tag("outcome", "allowed").counter()).isNotNull();
        }
    }

    @Test
    void aTillLooksUpTheCustomerBehindACode_boundToItsOwnAccount() {
        TillPresence p = presence(false);
        UUID account = asTill("ROLE_SHOP_USER");
        codeResolves(PresenceCodeService.Outcome.OK);

        assertThat(p.lookup(TENANT, "482913", TillPresence.shop(UUID.randomUUID()))).isEqualTo(PHONE);

        verify(codes).resolve("482913", TENANT, "ref-" + account, PresenceCodeService.Mode.LOOKUP, null, null);
        assertThat(count("looked_up")).isEqualTo(1);
    }

    @Test
    void aCustomerCannotPresentACode_evenTheirOwn() {
        TillPresence p = presence(false);
        asCustomer();
        assertThatThrownBy(() -> p.claimForSpend(TENANT, "482913", null, "R"))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getCode()).isEqualTo("PRESENCE_CODE_TILL_ONLY");
                });
        verify(codes, never()).resolve(anyString(), any(), anyString(), any(), any(), any());
    }

    @Test
    void aWrongCode_isOneOpaqueRefusal_andFiveFromOneTillLockThatTill_only() {
        TillPresence p = presence(false);
        codeResolves(PresenceCodeService.Outcome.MISS);
        UUID shop = UUID.randomUUID();
        asTill("ROLE_SHOP_USER");
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> p.lookup(TENANT, "000000", TillPresence.shop(shop)))
                    .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                        assertThat(e.getCode()).isEqualTo("PRESENCE_CODE_INVALID");
                        assertThat(e.getMessage())
                                .isEqualTo("This presence code is not valid. Ask the customer to show a new one.");
                    });
        }
        // Locked: even a right code is refused, and the store is not asked.
        codeResolves(PresenceCodeService.Outcome.OK);
        assertThatThrownBy(() -> p.lookup(TENANT, "482913", TillPresence.shop(shop)))
                .isInstanceOf(PresenceAttemptsLockedException.class);
        verify(codes, times(5)).resolve(anyString(), any(), anyString(), any(), any(), any());
        assertThat(count("refused")).isEqualTo(5);
        assertThat(count("locked")).isEqualTo(1);

        // Another till at the same shop is still served.
        asTill("ROLE_SHOP_USER");
        assertThat(p.lookup(TENANT, "482913", TillPresence.shop(shop))).isEqualTo(PHONE);
    }

    @Test
    void twentyWrongCodesAtOneShop_lockEveryTillThere_howeverManyLoginsSpreadThem() {
        TillPresence p = presence(false);
        codeResolves(PresenceCodeService.Outcome.MISS);
        UUID shop = UUID.randomUUID();
        for (int i = 0; i < 20; i++) {
            asTill("ROLE_SHOP_USER");
            assertThatThrownBy(() -> p.lookup(TENANT, "000000", TillPresence.shop(shop)))
                    .isInstanceOf(LoyaltyException.class).isNotInstanceOf(PresenceAttemptsLockedException.class);
        }
        asTill("ROLE_SHOP_USER");
        assertThatThrownBy(() -> p.lookup(TENANT, "000000", TillPresence.shop(shop)))
                .isInstanceOf(PresenceAttemptsLockedException.class);
        // Another shop is not affected.
        assertThatThrownBy(() -> p.lookup(TENANT, "000000", TillPresence.shop(UUID.randomUUID())))
                .isNotInstanceOf(PresenceAttemptsLockedException.class);
    }

    @Test
    void rightCodesNeverCount_andAnUnavailableStoreCostsNoBudget() {
        TillPresence p = presence(false);
        asTill("ROLE_SHOP_USER");
        UUID shop = UUID.randomUUID();
        codeResolves(PresenceCodeService.Outcome.OK);
        for (int i = 0; i < 10; i++) {
            p.lookup(TENANT, "482913", TillPresence.shop(shop));
        }
        when(codes.resolve(anyString(), any(), anyString(), any(), any(), any()))
                .thenThrow(PresenceCodeService.unavailable());
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> p.lookup(TENANT, "482913", TillPresence.shop(shop)))
                    .isInstanceOfSatisfying(LoyaltyException.class,
                            e -> assertThat(e.getCode()).isEqualTo("PRESENCE_UNAVAILABLE"));
        }
        assertThat(count("unavailable")).isEqualTo(10);
        assertThat(count("refused")).isZero();
    }

    @Test
    void aSpend_isFinishedSpentOnSuccess_releasedOnFailure_andAReplayFinishesNothing() {
        TillPresence p = presence(false);
        UUID account = asTill("ROLE_SHOP_ADMIN");
        codeResolves(PresenceCodeService.Outcome.OK);

        TillPresence.Claim ok = p.claimForSpend(TENANT, "482913", null, "POS-1");
        assertThat(ok.phone()).isEqualTo(PHONE);
        verify(codes).resolve(eq("482913"), eq(TENANT), eq("ref-" + account),
                eq(PresenceCodeService.Mode.SPEND), eq("POS-1"), anyString());
        p.spent(ok);
        verify(codes).finish("loyalty:presence:c:x", "ref-" + account, ok.token(), true, true);
        assertThat(count("spent")).isEqualTo(1);

        TillPresence.Claim failed = p.claimForSpend(TENANT, "482913", null, "  ");
        verify(codes).resolve(eq("482913"), eq(TENANT), anyString(), eq(PresenceCodeService.Mode.SPEND),
                eq(null), anyString());
        p.release(failed);
        verify(codes).finish("loyalty:presence:c:x", "ref-" + account, failed.token(), true, false);

        codeResolves(PresenceCodeService.Outcome.REPLAY);
        TillPresence.Claim replay = p.claimForSpend(TENANT, "482913", null, "POS-1");
        assertThat(replay.replay()).isTrue();
        p.spent(replay);
        p.release(replay);
        p.spent(null);
        p.release(null);
        verify(codes, times(2)).finish(anyString(), anyString(), anyString(), anyBoolean(), anyBoolean());
        assertThat(count("replayed")).isEqualTo(1);
    }

    @Test
    void theSwitchOff_countsThePhoneForm_andOn_refusesIt() {
        presence(false).phoneForm(LoyaltyMetrics.TILL_REDEEM);
        assertThat(registry.counter("loyalty.till.phone_form", "endpoint", "redeem", "outcome", "allowed")
                .count()).isEqualTo(1);

        TillPresence on = presence(true);
        assertThat(on.required()).isTrue();
        assertThatThrownBy(() -> on.phoneForm(LoyaltyMetrics.TILL_BALANCE_LOOKUP))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getCode()).isEqualTo("PRESENCE_CODE_REQUIRED");
                });
        assertThat(registry.counter("loyalty.till.phone_form", "endpoint", "balance_lookup", "outcome",
                "refused").count()).isEqualTo(1);
    }

    @Test
    void theOutletOfACallWithNoShopInItsPath_isTheCallersShop_elseTheMerchant() {
        UUID shop = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken("x", null,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(UUID.randomUUID(), shop, null, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
        UUID merchant = UUID.randomUUID();
        assertThat(TillPresence.outletOf(merchant)).isEqualTo(new PresenceCodeGuard.Identity("shop", shop.toString()));

        auth.setDetails(new CallerDetails(merchant, null, null, UUID.randomUUID()));
        assertThat(TillPresence.outletOf(merchant))
                .isEqualTo(new PresenceCodeGuard.Identity("merchant", merchant.toString()));
        assertThat(TillPresence.outletOf(null)).isNull();
    }
}

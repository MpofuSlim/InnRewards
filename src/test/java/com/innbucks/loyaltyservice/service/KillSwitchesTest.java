package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.KillSwitchProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.RuntimeSwitchChange;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.RuntimeSwitchChangeRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.PartnerRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The kill switches that act (2026-12-18): the tenant suspension, a closed
 * merchant or shop, and the runtime off-switches, for every kind of caller.
 */
class KillSwitchesTest {

    private static final UUID TENANT = UUID.randomUUID();

    private TenantRepository tenants;
    private ShopRepository shops;
    private RuntimeSwitchChangeRepository changes;
    private SimpleMeterRegistry registry;

    @BeforeEach
    void setUp() {
        tenants = mock(TenantRepository.class);
        shops = mock(ShopRepository.class);
        changes = mock(RuntimeSwitchChangeRepository.class);
        when(changes.findLatestPerSwitch()).thenReturn(List.of());
        registry = new SimpleMeterRegistry();
        asPortalAdmin();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private KillSwitches switches(LimitMode partnerMode) {
        return new KillSwitches(tenants, shops, changes,
                new KillSwitchProperties(partnerMode, Duration.ofSeconds(10), Duration.ofSeconds(5)), registry);
    }

    private void tenantIs(Tenant.Status status) {
        Tenant t = new Tenant();
        t.setId(TENANT);
        t.setStatus(status);
        when(tenants.findById(TENANT)).thenReturn(Optional.of(t));
    }

    private double count(String gate, String outcome) {
        var c = registry.find(KillSwitches.METER).tag("gate", gate).tag("outcome", outcome).counter();
        return c == null ? -1 : c.count();
    }

    private static void as(String name, CallerDetails details, String... authorities) {
        var auth = new UsernamePasswordAuthenticationToken(name, null,
                java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(details);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void asPortalAdmin() {
        as("admin@shop.example", new CallerDetails(null, null, null, UUID.randomUUID()), "ROLE_MERCHANT_ADMIN");
    }

    private static void asPosKey() {
        UUID key = UUID.randomUUID();
        as("pos-key:" + key, new CallerDetails(UUID.randomUUID(), UUID.randomUUID(), null, key), "ROLE_SHOP_USER");
    }

    // ------------------------------------------------------------------ tenant

    @Test
    void anActiveTenant_isOpen_andCountsNothing() {
        tenantIs(Tenant.Status.ACTIVE);
        KillSwitches k = switches(LimitMode.WATCH);
        assertThatCode(() -> k.requireTenantOpen(TENANT)).doesNotThrowAnyException();
        assertThat(count(KillSwitches.GATE_TENANT, "refused")).isZero();
        assertThat(count(KillSwitches.GATE_TENANT, "would_refuse")).isZero();
    }

    @Test
    void aSuspendedOrInactiveTenant_refusesOurOwnCallers_403TenantSuspended() {
        for (Tenant.Status s : List.of(Tenant.Status.SUSPENDED, Tenant.Status.INACTIVE)) {
            tenantIs(s);
            KillSwitches k = switches(LimitMode.WATCH);
            assertThatThrownBy(() -> k.requireTenantOpen(TENANT))
                    .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                        assertThat(e.getCode()).isEqualTo("TENANT_SUSPENDED");
                        assertThat(e.getMessage()).isEqualTo(
                                "This loyalty programme is suspended. Points and vouchers can't be used in it right now.");
                    });
        }
        assertThat(count(KillSwitches.GATE_TENANT, "refused")).isEqualTo(2);
    }

    @Test
    void aPlainCustomer_isRefusedToo() {
        tenantIs(Tenant.Status.SUSPENDED);
        as("+263771234567", new CallerDetails(null, null, "+263771234567", UUID.randomUUID()), "ROLE_CUSTOMER");
        assertThatThrownBy(() -> switches(LimitMode.WATCH).requireTenantOpen(TENANT))
                .isInstanceOf(LoyaltyException.class);
    }

    @Test
    void aPosKey_isWatched_byDefault_andRefused_whenEnforced() {
        tenantIs(Tenant.Status.SUSPENDED);
        asPosKey();
        assertThatCode(() -> switches(LimitMode.WATCH).requireTenantOpen(TENANT)).doesNotThrowAnyException();
        assertThat(count(KillSwitches.GATE_TENANT, "would_refuse")).isEqualTo(1);
        assertThatThrownBy(() -> switches(LimitMode.ENFORCE).requireTenantOpen(TENANT))
                .isInstanceOf(LoyaltyException.class);
    }

    @Test
    void thePartnerApi_andTheSupportPortal_areWatchedToo() {
        tenantIs(Tenant.Status.SUSPENDED);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(PartnerRequest.ATTRIBUTE, "verified");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        SecurityContextHolder.clearContext();
        assertThat(KillSwitches.callerKind()).isEqualTo("partner_api");
        assertThatCode(() -> switches(LimitMode.WATCH).requireTenantOpen(TENANT)).doesNotThrowAnyException();
        RequestContextHolder.resetRequestAttributes();

        as("agent@bank.example", new CallerDetails(null, null, null, UUID.randomUUID()),
                "ROLE_CALL_CENTER_AGENT", "loyalty-support:read", "loyalty-support:manage");
        assertThat(KillSwitches.callerKind()).isEqualTo("support");
        assertThatCode(() -> switches(LimitMode.WATCH).requireTenantOpen(TENANT)).doesNotThrowAnyException();
        assertThat(count(KillSwitches.GATE_TENANT, "would_refuse")).isEqualTo(2);
    }

    @Test
    void superAdmin_holdingEveryPermission_isNotThePortal_andIsRefused() {
        tenantIs(Tenant.Status.SUSPENDED);
        as("owner@innbucks.co.zw", new CallerDetails(null, null, null, UUID.randomUUID()),
                "ROLE_SUPER_ADMIN", "loyalty-support:manage");
        assertThat(KillSwitches.callerKind()).isEqualTo("other");
        assertThatThrownBy(() -> switches(LimitMode.WATCH).requireTenantOpen(TENANT))
                .isInstanceOf(LoyaltyException.class);
    }

    @Test
    void theStatus_isCachedBriefly_andForgottenOnSuspend() {
        tenantIs(Tenant.Status.ACTIVE);
        KillSwitches k = switches(LimitMode.WATCH);
        k.requireTenantOpen(TENANT);
        k.requireTenantOpen(TENANT);
        verify(tenants, times(1)).findById(TENANT);
        tenantIs(Tenant.Status.SUSPENDED);
        k.forgetTenant(TENANT);
        assertThatThrownBy(() -> k.requireTenantOpen(TENANT)).isInstanceOf(LoyaltyException.class);
    }

    @Test
    void anUnknownOrUnreadableTenant_isLeftToTheCodeThatAnswersIt() {
        when(tenants.findById(any())).thenReturn(Optional.empty());
        KillSwitches k = switches(LimitMode.WATCH);
        assertThatCode(() -> k.requireTenantOpen(UUID.randomUUID())).doesNotThrowAnyException();
        assertThatCode(() -> k.requireTenantOpen(null)).doesNotThrowAnyException();
        when(tenants.findById(any())).thenThrow(new IllegalStateException("db down"));
        assertThatCode(() -> k.requireTenantOpen(UUID.randomUUID())).doesNotThrowAnyException();
    }

    // ------------------------------------------------------------------ places

    private Shop shop(Shop.Status status) {
        Shop s = new Shop();
        s.setId(UUID.randomUUID());
        s.setTenantId(TENANT);
        s.setStatus(status);
        when(shops.findById(s.getId())).thenReturn(Optional.of(s));
        return s;
    }

    private static Merchant merchant(Merchant.Status status) {
        Merchant m = new Merchant();
        m.setId(UUID.randomUUID());
        m.setTenantId(TENANT);
        m.setStatus(status);
        return m;
    }

    @Test
    void anEarn_fromAClosedShop_isShopInactive_andAnOpenOrUnknownShopIsNotAsked() {
        KillSwitches k = switches(LimitMode.WATCH);
        Shop closed = shop(Shop.Status.INACTIVE);
        assertThatThrownBy(() -> k.requireShopOpenForEarn(TENANT, closed.getId()))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getCode()).isEqualTo("SHOP_INACTIVE");
                    assertThat(e.getMessage()).isEqualTo("This shop isn't accepting purchases right now.");
                });
        assertThatCode(() -> k.requireShopOpenForEarn(TENANT, shop(Shop.Status.ACTIVE).getId()))
                .doesNotThrowAnyException();
        assertThatCode(() -> k.requireShopOpenForEarn(TENANT, null)).doesNotThrowAnyException();
        assertThatCode(() -> k.requireShopOpenForEarn(UUID.randomUUID(), closed.getId()))
                .as("another tenant's shop is not this earn's").doesNotThrowAnyException();
    }

    @Test
    void aBurn_asksTheShopFirst_thenTheMerchant_withTheVoucherRedeemsWords() {
        KillSwitches k = switches(LimitMode.WATCH);
        Shop closed = shop(Shop.Status.INACTIVE);
        Merchant closedMerchant = merchant(Merchant.Status.INACTIVE);
        assertThatThrownBy(() -> k.requireOpenForBurn(TENANT, closedMerchant, closed.getId()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("SHOP_INACTIVE"));
        assertThatThrownBy(() -> k.requireOpenForBurn(TENANT, closedMerchant, null))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("MERCHANT_INACTIVE");
                    assertThat(e.getMessage()).isEqualTo("merchant is not active; no loyalty operations will run");
                });
        assertThatCode(() -> k.requireOpenForBurn(TENANT, merchant(Merchant.Status.ACTIVE),
                shop(Shop.Status.ACTIVE).getId())).doesNotThrowAnyException();
    }

    @Test
    void aPosKey_atAClosedPlace_isWatchedByDefault() {
        asPosKey();
        KillSwitches k = switches(LimitMode.WATCH);
        Shop closed = shop(Shop.Status.INACTIVE);
        assertThatCode(() -> k.requireOpenForBurn(TENANT, merchant(Merchant.Status.INACTIVE), closed.getId()))
                .doesNotThrowAnyException();
        assertThatCode(() -> k.requireShopOpenForEarn(TENANT, closed.getId())).doesNotThrowAnyException();
        assertThat(count(KillSwitches.GATE_SHOP, "would_refuse")).isEqualTo(2);
        assertThat(count(KillSwitches.GATE_MERCHANT, "would_refuse")).isEqualTo(1);
        assertThatThrownBy(() -> switches(LimitMode.ENFORCE).requireShopOpenForEarn(TENANT, closed.getId()))
                .isInstanceOf(LoyaltyException.class);
    }

    // ---------------------------------------------------------------- switches

    private static RuntimeSwitchChange change(String name, boolean enabled) {
        RuntimeSwitchChange c = new RuntimeSwitchChange();
        c.setSwitchName(name);
        c.setEnabled(enabled);
        return c;
    }

    @Test
    void everySwitchIsOn_untilChanged() {
        KillSwitches k = switches(LimitMode.WATCH);
        for (KillSwitches.Feature f : KillSwitches.Feature.values()) {
            assertThat(k.isOn(f)).isTrue();
            assertThatCode(() -> k.require(f)).doesNotThrowAnyException();
        }
    }

    @Test
    void anOffSwitch_refusesEveryone_503FeaturePaused_partnersIncluded() {
        when(changes.findLatestPerSwitch()).thenReturn(List.of(change("transfers", false), change("exports", true)));
        asPosKey();
        KillSwitches k = switches(LimitMode.WATCH);
        assertThatThrownBy(() -> k.require(KillSwitches.Feature.TRANSFERS))
                .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getCode()).isEqualTo("FEATURE_PAUSED");
                    assertThat(e.getMessage()).isEqualTo("Points transfers are paused right now. Please try again later.");
                });
        assertThatThrownBy(() -> k.requireForSupport(KillSwitches.Feature.TRANSFERS))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("feature_paused"));
        assertThatCode(() -> k.require(KillSwitches.Feature.EXPORTS)).doesNotThrowAnyException();
        assertThat(count("transfers", "refused")).isEqualTo(2);
        assertThat(registry.find(KillSwitches.OFF_GAUGE).tag("switch", "transfers").gauge().value()).isEqualTo(1);
        assertThat(registry.find(KillSwitches.OFF_GAUGE).tag("switch", "exports").gauge().value()).isZero();
    }

    @Test
    void theSwitches_areReadOncePerTtl_andAReloadSeesAChangeAtOnce() {
        KillSwitches k = switches(LimitMode.WATCH);
        for (int i = 0; i < 20; i++) {
            k.isOn(KillSwitches.Feature.ADJUSTMENTS);
        }
        verify(changes, times(1)).findLatestPerSwitch();
        when(changes.findLatestPerSwitch()).thenReturn(List.of(change("adjustments", false)));
        assertThat(k.isOn(KillSwitches.Feature.ADJUSTMENTS)).as("cached").isTrue();
        k.reload();
        assertThat(k.isOn(KillSwitches.Feature.ADJUSTMENTS)).isFalse();
    }

    @Test
    void anUnreadableSwitchTable_keepsTheLastKnownState() {
        when(changes.findLatestPerSwitch()).thenReturn(List.of(change("voucherIssue", false)));
        KillSwitches k = new KillSwitches(tenants, shops, changes,
                new KillSwitchProperties(LimitMode.WATCH, Duration.ofSeconds(10), Duration.ZERO), registry);
        assertThat(k.isOn(KillSwitches.Feature.VOUCHER_ISSUE)).isFalse();
        when(changes.findLatestPerSwitch()).thenThrow(new IllegalStateException("db down"));
        assertThat(k.isOn(KillSwitches.Feature.VOUCHER_ISSUE)).isFalse();
    }

    @Test
    void anUnknownStoredName_isIgnored() {
        when(changes.findLatestPerSwitch()).thenReturn(List.of(change("somethingRetired", false)));
        KillSwitches k = switches(LimitMode.WATCH);
        for (KillSwitches.Feature f : KillSwitches.Feature.values()) {
            assertThat(k.isOn(f)).isTrue();
        }
    }

    // ------------------------------------------------------------------ setup

    @Test
    void allOpen_checksNothing_andTouchesNothing() {
        KillSwitches k = KillSwitches.allOpen();
        k.requireTenantOpen(TENANT);
        k.requireShopOpenForEarn(TENANT, UUID.randomUUID());
        k.requireOpenForBurn(TENANT, merchant(Merchant.Status.INACTIVE), UUID.randomUUID());
        for (KillSwitches.Feature f : KillSwitches.Feature.values()) {
            k.require(f);
        }
        verifyNoInteractions(tenants, shops, changes);
    }

    @Test
    void everySeries_isRegisteredAtZero() {
        switches(LimitMode.WATCH);
        for (String gate : List.of(KillSwitches.GATE_TENANT, KillSwitches.GATE_MERCHANT, KillSwitches.GATE_SHOP)) {
            assertThat(count(gate, "refused")).isZero();
            assertThat(count(gate, "would_refuse")).isZero();
        }
        for (KillSwitches.Feature f : KillSwitches.Feature.values()) {
            assertThat(count(f.key(), "refused")).isZero();
            assertThat(registry.find(KillSwitches.OFF_GAUGE).tag("switch", f.key()).gauge()).isNotNull();
        }
        verify(tenants, never()).findById(any());
    }

    @Test
    void theProperties_haveSafeDefaults_andRefuseAnExemption() {
        KillSwitchProperties d = KillSwitchProperties.defaults();
        assertThat(d.partnerMode()).isEqualTo(LimitMode.WATCH);
        assertThat(d.tenantStatusTtl()).isEqualTo(Duration.ofSeconds(10));
        assertThat(d.switchTtl()).isEqualTo(Duration.ofSeconds(5));
        assertThatThrownBy(() -> new KillSwitchProperties(LimitMode.OFF, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KillSwitchProperties(null, Duration.ofMinutes(2), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KillSwitchProperties(null, null, Duration.ofSeconds(11)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void featureNames_areTheApiNames() {
        assertThat(java.util.Arrays.stream(KillSwitches.Feature.values()).map(KillSwitches.Feature::key))
                .containsExactly("transfers", "adjustments", "exports", "voucherIssue", "customerMessages");
        assertThat(KillSwitches.Feature.byKey("Transfers")).isEmpty();
    }
}

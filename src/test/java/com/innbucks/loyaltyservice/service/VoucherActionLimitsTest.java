package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.VoucherActionLimitProperties;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder;
import com.innbucks.loyaltyservice.exception.TooManyRequestsException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Staff voucher revokes and transfers are capped per operator, watch mode for
 * tills, enforced for the Foundry portal; a paid voucher's revoke tells its
 * holder (2026-12-18, "Staff voucher revokes and transfers are capped").
 */
class VoucherActionLimitsTest {

    private static final UUID OPERATOR = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID SHOP = UUID.randomUUID();

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FakeCounter counter = new FakeCounter();
    private final VoucherPurchaseOrderRepository orders = mock(VoucherPurchaseOrderRepository.class);
    private final MemberActivityNotifier notifier = mock(MemberActivityNotifier.class);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void everySeriesIsRegisteredAtZero() {
        limits(VoucherActionLimitProperties.defaults());
        for (String action : List.of("revoke", "transfer")) {
            for (String caller : List.of("pos_key", "shop_staff", "staff")) {
                for (String outcome : List.of("would_refuse", "refused")) {
                    assertThat(registry.find(VoucherActionLimits.METRIC).tags("action", action, "caller", caller,
                            "outcome", outcome).counter().count()).isZero();
                }
            }
            assertThat(registry.find(VoucherActionLimits.UNAVAILABLE_METRIC).tag("action", action).counter()
                    .count()).isZero();
        }
        for (String caller : List.of("pos_key", "shop_staff", "staff", "super_admin")) {
            assertThat(registry.find(VoucherActionLimits.PAID_REVOKED_METRIC).tag("caller", caller).counter()
                    .count()).isZero();
        }
    }

    @Test
    void aPortalAdmin_isRefusedPastTheCap_with429AndRetryAfter() {
        VoucherActionLimits limits = limits(props(3, 3));
        authenticate("admin@m.example", OPERATOR, null, null, "ROLE_MERCHANT_ADMIN");
        for (int i = 0; i < 3; i++) {
            limits.spend(VoucherActionLimits.Action.REVOKE);
        }
        assertThatThrownBy(() -> limits.spend(VoucherActionLimits.Action.REVOKE))
                .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVOKE_LIMIT_EXCEEDED");
                    assertThat(e.getMessage()).isEqualTo(
                            "You've revoked the most vouchers allowed in 24 hours. Ask a super admin to revoke this one.");
                    assertThat(e.getRetryAfterSeconds()).isEqualTo(3600);
                });
        assertThat(outcome("revoke", "staff", "refused")).isEqualTo(1);
        // One key per operator and action, never an id in clear, a 24h window.
        assertThat(counter.keys).allMatch(k -> k.startsWith("loyalty:voucher-action:revoke:") && !k.contains(OPERATOR.toString()));
        assertThat(counter.windows).containsOnly(Duration.ofHours(24));
    }

    @Test
    void transfersHaveTheirOwnCount_andTheirOwnCode() {
        VoucherActionLimits limits = limits(props(3, 1));
        authenticate("admin@m.example", OPERATOR, null, null, "ROLE_MERCHANT_ADMIN");
        limits.spend(VoucherActionLimits.Action.REVOKE);
        limits.spend(VoucherActionLimits.Action.TRANSFER);
        assertThatThrownBy(() -> limits.spend(VoucherActionLimits.Action.TRANSFER))
                .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("TRANSFER_LIMIT_EXCEEDED");
                    assertThat(e.getMessage()).isEqualTo("You've transferred the most customer vouchers allowed "
                            + "in 24 hours. Ask a super admin to transfer this one.");
                });
    }

    @Test
    void aShopPinnedSupervisorsRevoke_isOnlyWatched_byDefault_POSGuideSection10_2() {
        VoucherActionLimits limits = limits(props(1, 1));
        authenticate("sup@shop.example", OPERATOR, MERCHANT, SHOP, "ROLE_SHOP_ADMIN");
        for (int i = 0; i < 5; i++) {
            limits.spend(VoucherActionLimits.Action.REVOKE);
        }
        assertThat(outcome("revoke", "shop_staff", "would_refuse")).isEqualTo(4);
        assertThat(outcome("revoke", "shop_staff", "refused")).isZero();
        // ...but its transfer (not a till action) is enforced.
        limits.spend(VoucherActionLimits.Action.TRANSFER);
        assertThatThrownBy(() -> limits.spend(VoucherActionLimits.Action.TRANSFER))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void aPosKey_isOnlyWatched_andKeyedByItsKeyId() {
        VoucherActionLimits limits = limits(props(1, 1));
        authenticate("pos-key:" + OPERATOR, OPERATOR, MERCHANT, SHOP, "ROLE_SHOP_USER");
        for (int i = 0; i < 3; i++) {
            limits.spend(VoucherActionLimits.Action.REVOKE);
            limits.spend(VoucherActionLimits.Action.TRANSFER);
        }
        assertThat(outcome("revoke", "pos_key", "would_refuse")).isEqualTo(2);
        assertThat(outcome("transfer", "pos_key", "would_refuse")).isEqualTo(2);
    }

    @Test
    void enforcingTheShopStaffRevoke_isAPerHostSwitch() {
        VoucherActionLimitProperties p = bind(Map.of(
                "loyalty.voucher-actions.max-revokes-per-operator", "1",
                "loyalty.voucher-actions.revoke-shop-staff-mode", "ENFORCE"));
        assertThat(p.revokeShopStaffMode()).isEqualTo(LimitMode.ENFORCE);
        VoucherActionLimits limits = limits(p);
        authenticate("sup@shop.example", OPERATOR, MERCHANT, SHOP, "ROLE_SHOP_ADMIN");
        limits.spend(VoucherActionLimits.Action.REVOKE);
        assertThatThrownBy(() -> limits.spend(VoucherActionLimits.Action.REVOKE))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void superAdminAndCustomers_areNeverCounted() {
        VoucherActionLimits limits = limits(props(1, 1));
        authenticate("owner@innbucks.example", OPERATOR, null, null, "ROLE_SUPER_ADMIN");
        for (int i = 0; i < 5; i++) {
            limits.spend(VoucherActionLimits.Action.REVOKE);
        }
        authenticate("+263771234567", OPERATOR, null, null, "ROLE_CUSTOMER");
        for (int i = 0; i < 5; i++) {
            limits.spend(VoucherActionLimits.Action.TRANSFER);
        }
        assertThat(counter.keys).isEmpty();
    }

    @Test
    void redisUnavailable_allowsIt_andCountsThat() {
        counter.down = true;
        VoucherActionLimits limits = limits(props(1, 1));
        authenticate("admin@m.example", OPERATOR, null, null, "ROLE_MERCHANT_ADMIN");
        for (int i = 0; i < 3; i++) {
            assertThatCode(() -> limits.spend(VoucherActionLimits.Action.REVOKE)).doesNotThrowAnyException();
        }
        assertThat(registry.find(VoucherActionLimits.UNAVAILABLE_METRIC).tag("action", "revoke").counter().count())
                .isEqualTo(3);
    }

    @Test
    void offOrZero_countsNothing() {
        VoucherActionLimits off = limits(bind(Map.of("loyalty.voucher-actions.revoke-staff-mode", "off")));
        authenticate("admin@m.example", OPERATOR, null, null, "ROLE_MERCHANT_ADMIN");
        off.spend(VoucherActionLimits.Action.REVOKE);
        VoucherActionLimits zero = limits(props(0, 0));
        zero.spend(VoucherActionLimits.Action.TRANSFER);
        assertThat(counter.keys).isEmpty();
    }

    @Test
    void aPaidVoucher_isDetectedFromItsPaidOrder() {
        UUID voucherId = UUID.randomUUID();
        when(orders.existsByVoucherIdAndStatus(voucherId, VoucherPurchaseOrder.Status.PAID)).thenReturn(true);
        VoucherActionLimits limits = limits(VoucherActionLimitProperties.defaults());
        assertThat(limits.isPaid(voucherId)).isTrue();
        assertThat(limits.isPaid(UUID.randomUUID())).isFalse();
        assertThat(limits.isPaid(null)).isFalse();
    }

    @Test
    void aPaidRevoke_isCounted_andTheHolderToldWithoutTheCode() {
        VoucherActionLimits limits = limits(VoucherActionLimitProperties.defaults());
        authenticate("admin@m.example", OPERATOR, null, null, "ROLE_MERCHANT_ADMIN");
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setMerchantId(MERCHANT);
        v.setValue(new BigDecimal("10.0000"));
        v.setCurrency("USD");
        v.setCode("4829137605128368");

        limits.revokedPaid(v, "+263771111111");

        verify(notifier).notifyVoucherRevoked(MERCHANT, "+263771111111", new BigDecimal("10.0000"), "USD");
        assertThat(registry.find(VoucherActionLimits.PAID_REVOKED_METRIC).tag("caller", "staff").counter().count())
                .isEqualTo(1);
    }

    @Test
    void aPaidRevokeWithNoHolderPhone_isCounted_andTellsNobody() {
        VoucherActionLimits limits = limits(VoucherActionLimitProperties.defaults());
        authenticate("owner@innbucks.example", OPERATOR, null, null, "ROLE_SUPER_ADMIN");
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        limits.revokedPaid(v, null);
        verifyNoInteractions(notifier);
        assertThat(registry.find(VoucherActionLimits.PAID_REVOKED_METRIC).tag("caller", "super_admin").counter()
                .count()).isEqualTo(1);
    }

    @Test
    void theProperties_bindThroughTheRealBinder_andRefuseNonsense() {
        VoucherActionLimitProperties p = bind(Map.of(
                "loyalty.voucher-actions.window", "PT2H",
                "loyalty.voucher-actions.max-revokes-per-operator", "7",
                "loyalty.voucher-actions.max-transfers-per-operator", "9",
                "loyalty.voucher-actions.transfer-staff-mode", "watch"));
        assertThat(p.window()).isEqualTo(Duration.ofHours(2));
        assertThat(p.maxRevokesPerOperator()).isEqualTo(7);
        assertThat(p.maxTransfersPerOperator()).isEqualTo(9);
        assertThat(p.transferStaffMode()).isEqualTo(LimitMode.WATCH);
        assertThat(p.revokeStaffMode()).isEqualTo(LimitMode.ENFORCE);
        assertThat(p.revokeShopStaffMode()).isEqualTo(LimitMode.WATCH);
        assertThat(VoucherActionLimits.revokeMessage(Duration.ofHours(2))).contains("in 2 hours");
        assertThatThrownBy(() -> new VoucherActionLimitProperties(null, -1, null, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VoucherActionLimitProperties(Duration.ofSeconds(5), null, null, null, null,
                null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theYamlNamesEveryKey() throws Exception {
        String yaml = new String(getClass().getResourceAsStream("/application.yaml").readAllBytes());
        for (String key : List.of("max-revokes-per-operator", "max-transfers-per-operator", "revoke-pos-key-mode",
                "revoke-shop-staff-mode", "revoke-staff-mode", "transfer-pos-key-mode", "transfer-shop-staff-mode",
                "transfer-staff-mode")) {
            assertThat(yaml).contains("    " + key + ":");
        }
    }

    // ---- fixtures ----

    private VoucherActionLimits limits(VoucherActionLimitProperties p) {
        return new VoucherActionLimits(p, counter, orders, notifier, registry);
    }

    private static VoucherActionLimitProperties props(int maxRevokes, int maxTransfers) {
        return new VoucherActionLimitProperties(null, maxRevokes, maxTransfers, null, null, null, null, null, null);
    }

    private static VoucherActionLimitProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(new HashMap<>(values)))
                .bindOrCreate("loyalty.voucher-actions", VoucherActionLimitProperties.class);
    }

    private double outcome(String action, String caller, String outcome) {
        return registry.find(VoucherActionLimits.METRIC).tags("action", action, "caller", caller, "outcome", outcome)
                .counter().count();
    }

    private static void authenticate(String subject, UUID userId, UUID merchantId, UUID shopId, String role) {
        var auth = new UsernamePasswordAuthenticationToken(subject, null, List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new CallerDetails(merchantId, shopId, null, userId, null, true));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /** Redis as a map: counts per key, a full-hour TTL left. */
    static final class FakeCounter extends FixedWindowCounter {
        final Map<String, Long> counts = new HashMap<>();
        final List<String> keys = new ArrayList<>();
        final List<Duration> windows = new ArrayList<>();
        boolean down;

        FakeCounter() {
            super(null);
        }

        @Override
        public List<Window> count(List<String> k, List<Duration> w) {
            if (down) {
                return null;
            }
            keys.addAll(k);
            windows.addAll(w);
            List<Window> out = new ArrayList<>();
            for (String key : k) {
                out.add(new Window(counts.merge(key, 1L, Long::sum), 3_600_000L));
            }
            return out;
        }
    }
}

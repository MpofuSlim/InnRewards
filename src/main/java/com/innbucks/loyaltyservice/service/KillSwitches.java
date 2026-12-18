package com.innbucks.loyaltyservice.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.innbucks.loyaltyservice.config.KillSwitchProperties;
import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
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
import com.innbucks.loyaltyservice.security.SupportPermissions;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The kill switches that ACT (2026-12-18, "Kill switches that act" in
 * CLAUDE.md). One place answers three questions that used to be answered
 * nowhere:
 *
 * <ol>
 *   <li><b>Is the tenant suspended?</b> {@code POST /loyalty/tenants/{id}/suspend}
 *       only ever WROTE {@code tenants.status}; nothing read it. A value-moving
 *       write in a tenant that is not ACTIVE is now {@code 403 TENANT_SUSPENDED}
 *       ({@link #requireTenantOpen}). Reads are never asked: support, reports and
 *       balances keep working so staff can help customers.</li>
 *   <li><b>Is the place open?</b> A points burn at a switched-off merchant, and an
 *       earn or burn from a switched-off shop, are refused with the codes and words
 *       the voucher redeem and the till checkout already use
 *       ({@link #requireShopOpenForEarn}, {@link #requireOpenForBurn}).</li>
 *   <li><b>Is the feature paused?</b> Five runtime off-switches, stored in the
 *       database (V86) and read with a short cache, refuse
 *       {@code 503 FEATURE_PAUSED} while OFF ({@link #require}); customer messages
 *       are skipped instead ({@link #isOn}).</li>
 * </ol>
 *
 * <p><b>Partners.</b> The first two are NEW refusals on paths a partner uses (a
 * POS key's till, the partner voucher API, the bank's support portal), and a
 * tenant, merchant or shop may already have been switched off before this
 * release, when doing so changed nothing for them. So for a partner caller they
 * run in {@code loyalty.kill-switches.partner-mode} (default WATCH: counted on
 * {@code loyalty.kill_switch{outcome=would_refuse}}, warned about, allowed); every
 * other caller is refused. The runtime switches refuse everyone: pulling one is
 * always a deliberate act.
 *
 * <p>Never throws for its own faults on the read side: an unreadable tenant or
 * switch state is treated as open (the request then fails or succeeds on its own
 * merits, exactly as before this class existed).
 */
@Slf4j
@Component
public class KillSwitches {

    /** {@code 403}: the tenant is not ACTIVE. */
    public static final String TENANT_SUSPENDED = "TENANT_SUSPENDED";
    static final String TENANT_SUSPENDED_MESSAGE =
            "This loyalty programme is suspended. Points and vouchers can't be used in it right now.";

    /** {@code 503}: a runtime off-switch is OFF. */
    public static final String FEATURE_PAUSED = "FEATURE_PAUSED";
    /** The same refusal on the support portal's surface, in its lowercase style. */
    public static final String SUPPORT_FEATURE_PAUSED = "feature_paused";

    static final String METER = "loyalty.kill_switch";
    static final String OFF_GAUGE = "loyalty.kill_switch.off";

    /** The {@code gate} tag of a place or tenant refusal. */
    static final String GATE_TENANT = "tenant_suspended";
    static final String GATE_MERCHANT = "merchant_inactive";
    static final String GATE_SHOP = "shop_inactive";

    /** The runtime off-switches. A switch with no stored change is ON. */
    public enum Feature {
        TRANSFERS("transfers", "Points transfers are paused right now. Please try again later."),
        ADJUSTMENTS("adjustments", "Points adjustments are paused right now. Please try again later."),
        EXPORTS("exports", "Report exports are paused right now. Please try again later."),
        VOUCHER_ISSUE("voucherIssue", "Issuing vouchers is paused right now. Please try again later."),
        CUSTOMER_MESSAGES("customerMessages", "Customer messages are paused right now. Please try again later.");

        private final String key;
        private final String message;

        Feature(String key, String message) {
            this.key = key;
            this.message = message;
        }

        /** The switch's name in the API, the table and the metrics. */
        public String key() {
            return key;
        }

        /** The {@code FEATURE_PAUSED} message while the switch is OFF. */
        public String message() {
            return message;
        }

        /** The switch named {@code key} (exact spelling), if any. */
        public static Optional<Feature> byKey(String key) {
            for (Feature f : values()) {
                if (f.key.equals(key)) {
                    return Optional.of(f);
                }
            }
            return Optional.empty();
        }
    }

    private record Snapshot(Map<Feature, Boolean> on, long loadedAtNanos) {
    }

    private final TenantRepository tenants;
    private final ShopRepository shops;
    private final RuntimeSwitchChangeRepository switches;
    private final KillSwitchProperties props;
    private final MeterRegistry meters;
    private final boolean checksNothing;
    private final Cache<UUID, Tenant.Status> tenantStatus;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final LimitBreaches breaches;
    private final AtomicBoolean reloading = new AtomicBoolean();
    private volatile Snapshot snapshot;

    @Autowired
    public KillSwitches(TenantRepository tenants, ShopRepository shops, RuntimeSwitchChangeRepository switches,
                        KillSwitchProperties props, ObjectProvider<MeterRegistry> meters) {
        this(tenants, shops, switches, props, meters.getIfAvailable(), false);
    }

    KillSwitches(TenantRepository tenants, ShopRepository shops, RuntimeSwitchChangeRepository switches,
                 KillSwitchProperties props, MeterRegistry meters) {
        this(tenants, shops, switches, props, meters, false);
    }

    private KillSwitches(TenantRepository tenants, ShopRepository shops, RuntimeSwitchChangeRepository switches,
                         KillSwitchProperties props, MeterRegistry meters, boolean checksNothing) {
        this.tenants = tenants;
        this.shops = shops;
        this.switches = switches;
        this.props = props == null ? KillSwitchProperties.defaults() : props;
        this.meters = meters;
        this.checksNothing = checksNothing;
        this.tenantStatus = Caffeine.newBuilder()
                .expireAfterWrite(this.props.tenantStatusTtl())
                .maximumSize(10_000)
                .build();
        this.breaches = new LimitBreaches(log, "Kill switch", this::count, Clock.systemUTC());
        if (meters != null) {
            // Registered at 0 at startup: increase() cannot see a series' first sample.
            for (String gate : List.of(GATE_TENANT, GATE_MERCHANT, GATE_SHOP)) {
                for (String outcome : LoyaltyMetrics.LIMIT_OUTCOMES) {
                    counter(gate, outcome);
                }
            }
            for (Feature f : Feature.values()) {
                counter(f.key(), LoyaltyMetrics.LIMIT_REFUSED);
                Gauge.builder(OFF_GAUGE, this, k -> k.isOn(f) ? 0 : 1)
                        .tag("switch", f.key())
                        .description("1 while a runtime off-switch is OFF")
                        .register(meters);
            }
        }
    }

    /**
     * Switches that check nothing, count nothing and are always ON: what a service
     * built with {@code new} in a unit test uses, so those tests keep their
     * meaning. Never wired in the application.
     */
    public static KillSwitches allOpen() {
        return new KillSwitches(null, null, null, null, null, true);
    }

    // ------------------------------------------------------------------ tenant

    /**
     * Refuses a value-moving write in a tenant that is not ACTIVE
     * ({@code 403 TENANT_SUSPENDED}); a partner caller is watched per
     * {@code partner-mode}. A null or unknown tenant is left to the code that
     * already answers it.
     */
    public void requireTenantOpen(UUID tenantId) {
        if (checksNothing || tenantId == null) {
            return;
        }
        Tenant.Status status = statusOf(tenantId);
        if (status == null || status == Tenant.Status.ACTIVE) {
            return;
        }
        if (breaches.breached(modeForCaller(), GATE_TENANT, String.valueOf(tenantId),
                () -> "tenant=" + tenantId + " status=" + status + " caller=" + callerKind())) {
            throw LoyaltyException.forbidden(TENANT_SUSPENDED, TENANT_SUSPENDED_MESSAGE);
        }
    }

    /** Forget a tenant's cached status on this replica (suspend / activate call it). */
    public void forgetTenant(UUID tenantId) {
        if (tenantId != null && !checksNothing) {
            tenantStatus.invalidate(tenantId);
        }
    }

    private Tenant.Status statusOf(UUID tenantId) {
        Tenant.Status cached = tenantStatus.getIfPresent(tenantId);
        if (cached != null) {
            return cached;
        }
        try {
            Tenant.Status read = tenants.findById(tenantId).map(Tenant::getStatus).orElse(null);
            if (read != null && !props.tenantStatusTtl().isZero()) {
                tenantStatus.put(tenantId, read);
            }
            return read;
        } catch (RuntimeException e) {
            log.warn("Tenant status could not be read for {}; treating it as open: {}", tenantId, e.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------ places

    /**
     * An earn from a switched-off shop: {@code 400 SHOP_INACTIVE}, the till
     * checkout's code and words. {@code shopId} is the shop the earn is
     * attributed to (the till's pin, or the shop that issued a merchant QR). A
     * null, unknown or other tenant's shop is not asked. The merchant's own
     * status is checked by the earn itself, as it always was.
     */
    public void requireShopOpenForEarn(UUID tenantId, UUID shopId) {
        if (checksNothing || shopId == null || shops == null) {
            return;
        }
        Shop shop = shops.findById(shopId).filter(s -> tenantId == null || tenantId.equals(s.getTenantId()))
                .orElse(null);
        if (shop != null && shop.getStatus() != Shop.Status.ACTIVE
                && breaches.breached(modeForCaller(), GATE_SHOP, String.valueOf(shopId),
                        () -> "earn tenant=" + tenantId + " shop=" + shopId + " caller=" + callerKind())) {
            throw LoyaltyException.badRequest(VoucherService.SHOP_INACTIVE, VoucherService.SHOP_INACTIVE_MESSAGE);
        }
    }

    /**
     * A points burn at a switched-off place: the till's own shop ({@code shopPin},
     * the token's shop claim) with {@code 400 SHOP_INACTIVE}, then the burning
     * merchant with {@code 400 MERCHANT_INACTIVE}: the voucher redeem's order,
     * codes and words exactly (2026-12-14).
     */
    public void requireOpenForBurn(UUID tenantId, Merchant merchant, UUID shopPin) {
        if (checksNothing) {
            return;
        }
        if (shopPin != null && shops != null) {
            Shop shop = shops.findById(shopPin).filter(s -> tenantId == null || tenantId.equals(s.getTenantId()))
                    .orElse(null);
            if (shop != null && shop.getStatus() != Shop.Status.ACTIVE
                    && breaches.breached(modeForCaller(), GATE_SHOP, String.valueOf(shopPin),
                            () -> "burn tenant=" + tenantId + " shop=" + shopPin + " caller=" + callerKind())) {
                throw LoyaltyException.badRequest(VoucherService.SHOP_INACTIVE, VoucherService.SHOP_INACTIVE_MESSAGE);
            }
        }
        if (merchant != null && merchant.getStatus() != Merchant.Status.ACTIVE
                && breaches.breached(modeForCaller(), GATE_MERCHANT, String.valueOf(merchant.getId()),
                        () -> "burn tenant=" + tenantId + " merchant=" + merchant.getId()
                                + " caller=" + callerKind())) {
            throw LoyaltyException.badRequest(VoucherService.MERCHANT_INACTIVE,
                    VoucherService.MERCHANT_INACTIVE_MESSAGE);
        }
    }

    // ---------------------------------------------------------------- switches

    /** Refuses {@code 503 FEATURE_PAUSED} while {@code feature}'s switch is OFF; everyone, partners included. */
    public void require(Feature feature) {
        if (isOn(feature)) {
            return;
        }
        count(feature.key(), LoyaltyMetrics.LIMIT_REFUSED);
        throw LoyaltyException.serviceUnavailable(FEATURE_PAUSED, feature.message());
    }

    /** {@link #require} on the support portal's surface: {@code 503 feature_paused}, its lowercase style. */
    public void requireForSupport(Feature feature) {
        if (isOn(feature)) {
            return;
        }
        count(feature.key(), LoyaltyMetrics.LIMIT_REFUSED);
        throw LoyaltyException.serviceUnavailable(SUPPORT_FEATURE_PAUSED, feature.message());
    }

    /** Whether {@code feature}'s switch is ON, from a snapshot at most {@code switch-ttl} old. */
    public boolean isOn(Feature feature) {
        if (checksNothing) {
            return true;
        }
        Snapshot s = current();
        return s == null || s.on().getOrDefault(feature, Boolean.TRUE);
    }

    /** Read the switches again now (a change on this replica calls it after commit). */
    public void reload() {
        if (checksNothing) {
            return;
        }
        Snapshot loaded = load();
        if (loaded != null) {
            snapshot = loaded;
        }
    }

    private Snapshot current() {
        Snapshot s = snapshot;
        long now = System.nanoTime();
        if (s != null && now - s.loadedAtNanos() < props.switchTtl().toNanos()) {
            return s;
        }
        if (s == null) {
            // First read: everyone waits for it once.
            synchronized (this) {
                if (snapshot == null) {
                    snapshot = load();
                }
                return snapshot;
            }
        }
        // Stale: one caller reloads, everyone else keeps the snapshot it has.
        if (reloading.compareAndSet(false, true)) {
            try {
                Snapshot loaded = load();
                if (loaded != null) {
                    snapshot = loaded;
                    return loaded;
                }
            } finally {
                reloading.set(false);
            }
        }
        return s;
    }

    private Snapshot load() {
        try {
            Map<Feature, Boolean> on = new EnumMap<>(Feature.class);
            for (RuntimeSwitchChange c : switches.findLatestPerSwitch()) {
                Feature.byKey(c.getSwitchName()).ifPresent(f -> on.put(f, c.isEnabled()));
            }
            return new Snapshot(Map.copyOf(on), System.nanoTime());
        } catch (RuntimeException e) {
            // Keep what we had (or ON, at the very first read): a database we
            // cannot read fails every request on its own.
            log.warn("Runtime switches could not be read; keeping the last known state: {}", e.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------ callers

    private LimitMode modeForCaller() {
        return partnerCaller() ? props.partnerMode() : LimitMode.ENFORCE;
    }

    /**
     * A partner caller: a POS API key's till token, a verified partner voucher
     * API request, or the bank's support portal (a support permission without
     * SUPER_ADMIN, whose token carries every permission through the wildcard).
     * Read from the verified token and the verified request only.
     */
    static boolean partnerCaller() {
        return !"other".equals(callerKind());
    }

    static String callerKind() {
        if (CallerDetails.isPosApiKey()) {
            return "pos_key";
        }
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request != null
                && request.getAttribute(PartnerRequest.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST) != null) {
            return "partner_api";
        }
        if (CallerDetails.hasAnyRole(SupportPermissions.READ, SupportPermissions.MANAGE, SupportPermissions.SUPERVISE)
                && !CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return "support";
        }
        return "other";
    }

    private void count(String gate, String outcome) {
        Counter c = counter(gate, outcome);
        if (c != null) {
            c.increment();
        }
    }

    private Counter counter(String gate, String outcome) {
        if (meters == null) {
            return null;
        }
        return counters.computeIfAbsent(gate + '|' + outcome, k -> Counter.builder(METER)
                .tag("gate", gate)
                .tag("outcome", outcome)
                .description("Requests a kill switch refused, or would refuse in watch mode")
                .register(meters));
    }
}

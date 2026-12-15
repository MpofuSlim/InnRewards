package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.AccessPolicy;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The Super app's "where can I spend this voucher?" answer (2026-12-14,
 * {@code GET /loyalty/users/me/vouchers/{voucherId}/where}).
 *
 * <p><b>The list is the redeem's own rule, never a second copy.</b> Every ACTIVE
 * merchant of the voucher's program is put through
 * {@link VoucherService#acceptsAt}, the predicate the redeem's
 * {@code WRONG_MERCHANT} refusal asks, so a merchant listed here takes the
 * voucher and an active merchant left out refuses it. Which merchants and shops
 * are open is {@link VoucherService#takesVouchers}, the rule the redeem's
 * {@code MERCHANT_INACTIVE} / {@code SHOP_INACTIVE} refusals ask (owner decision,
 * 2026-12-14): a switched-off merchant or shop is neither listed nor accepted.
 * The status queries below are a pre-filter; the predicate decides.
 *
 * <p><b>Only the holder reads it</b> ({@link AccessPolicy#holdsVoucher}): an
 * unknown voucher and another customer's are the same 404, so it is no
 * existence oracle. It never carries a code.
 *
 * <p>A partner voucher is spent only through its partner, so it answers
 * {@code redeemableIn: "PARTNER"} and no merchants. Bounded: at most
 * {@value #MAX_MERCHANTS} merchants and {@value #MAX_SHOPS} shops, with
 * {@code truncated} saying a list was cut.
 */
@Service
public class VoucherPlacesService {

    /** At most this many merchants in one answer. */
    public static final int MAX_MERCHANTS = 200;
    /** At most this many shops in one answer, across its merchants. */
    public static final int MAX_SHOPS = 200;

    private final VoucherRepository vouchers;
    private final VoucherService voucherService;
    private final MerchantRepository merchants;
    private final MerchantService merchantService;
    private final ShopRepository shops;

    public VoucherPlacesService(VoucherRepository vouchers, VoucherService voucherService,
                                MerchantRepository merchants, MerchantService merchantService,
                                ShopRepository shops) {
        this.vouchers = vouchers;
        this.voucherService = voucherService;
        this.merchants = merchants;
        this.merchantService = merchantService;
        this.shops = shops;
    }

    @Transactional(readOnly = true)
    public Dtos.VoucherPlacesResponse placesFor(UUID voucherId) {
        Voucher v = vouchers.findById(voucherId).orElse(null);
        if (v == null || !AccessPolicy.holdsVoucher(v.getPartnerId(), () -> voucherService.holderPhone(v))) {
            // One answer for "no such voucher" and "not yours".
            throw LoyaltyException.notFound("voucher");
        }
        String scope = v.getRedeemScope() == null ? null : v.getRedeemScope().name();
        if (v.getPartnerId() != null) {
            return new Dtos.VoucherPlacesResponse(v.getId(), scope, VoucherService.PARTNER_REDEEMABLE_IN,
                    List.of(), false);
        }

        UUID tenantId = v.getTenantId();
        List<Merchant> active = merchants.findByTenantIdAndStatus(tenantId, Merchant.Status.ACTIVE);
        Supplier<Merchant> issuer = issuerOf(v, tenantId, active);
        List<Merchant> accepting = active.stream()
                .filter(VoucherService::takesVouchers)
                .filter(m -> VoucherService.acceptsAt(v, tenantId, m.getId(), () -> m, issuer))
                .sorted(Comparator.comparing((Merchant m) -> m.getName() == null ? "" : m.getName().toLowerCase(Locale.ROOT))
                        .thenComparing(Merchant::getId))
                .toList();

        boolean truncated = accepting.size() > MAX_MERCHANTS;
        if (truncated) {
            accepting = accepting.subList(0, MAX_MERCHANTS);
        }

        Map<UUID, List<Dtos.VoucherPlaceShop>> shopsByMerchant = new LinkedHashMap<>();
        if (!accepting.isEmpty()) {
            List<Shop> found = shops.findByTenantIdAndMerchantIdInAndStatus(tenantId,
                    accepting.stream().map(Merchant::getId).toList(), Shop.Status.ACTIVE,
                    PageRequest.of(0, MAX_SHOPS + 1, Sort.by("name", "id")))
                    .stream().filter(VoucherService::takesVouchers).toList();
            if (found.size() > MAX_SHOPS) {
                truncated = true;
                found = found.subList(0, MAX_SHOPS);
            }
            for (Shop s : found) {
                shopsByMerchant.computeIfAbsent(s.getMerchantId(), k -> new ArrayList<>())
                        .add(new Dtos.VoucherPlaceShop(s.getId(), s.getName(), s.getAddress()));
            }
        }

        List<Dtos.VoucherPlaceMerchant> places = accepting.stream()
                .map(m -> new Dtos.VoucherPlaceMerchant(m.getId(), m.getName(), m.getCategory(),
                        List.copyOf(shopsByMerchant.getOrDefault(m.getId(), List.of()))))
                .toList();
        return new Dtos.VoucherPlacesResponse(v.getId(), scope, null, places, truncated);
    }

    /**
     * The voucher's own merchant, read at most once: from the active list when it
     * is there, else as the redeem reads it ({@link MerchantService#requireMerchant}).
     */
    private Supplier<Merchant> issuerOf(Voucher v, UUID tenantId, List<Merchant> active) {
        Merchant[] memo = new Merchant[1];
        return () -> {
            if (memo[0] == null) {
                memo[0] = active.stream().filter(m -> m.getId().equals(v.getMerchantId())).findFirst()
                        .orElseGet(() -> merchantService.requireMerchant(tenantId, v.getMerchantId()));
            }
            return memo[0];
        };
    }
}

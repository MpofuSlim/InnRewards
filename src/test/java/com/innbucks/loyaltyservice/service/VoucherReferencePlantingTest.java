package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.VoucherCodeGuessException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.integration.VoucherRedemptionRejectedEvent;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.CryptoSigner;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FC-91, the voucher half of FC-78: a customer could redeem their own voucher
 * under a till's NEXT receipt number, and the till's later redeem of that
 * voucher under that receipt was answered with the customer's use
 * ({@code replayed: true}, nothing spent this time), whatever the till asked
 * for. Now a customer's reference is kept in their own namespace, and a till's
 * replay answers only a use that till made: the same poster, the same shop, or
 * a staff-written use for a till with no shop (V75 attribution).
 *
 * <p>Pure Mockito over {@link VoucherService}; the database half is
 * {@code VoucherReferencePlantingIT}. Every planting case fails on the code
 * before the fix.
 */
class VoucherReferencePlantingTest {

    static final UUID TENANT = UUID.randomUUID();
    static final UUID MERCHANT = UUID.randomUUID();
    static final UUID SHOP = UUID.randomUUID();
    static final UUID OTHER_SHOP = UUID.randomUUID();
    static final UUID KEY = UUID.randomUUID();
    static final UUID OTHER_KEY = UUID.randomUUID();
    static final UUID CUSTOMER_UUID = UUID.randomUUID();
    static final UUID PARTNER = UUID.randomUUID();
    static final String HOLDER_PHONE = "+263786546765";
    static final String RECEIPT = "TILL-1-20261208-0042-VCH";
    private static final String VOUCHER_SECRET = "change-me-voucher-secret-change-me-voucher-secret";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
    private final LoyaltyUserRepository users = mock(LoyaltyUserRepository.class);
    private final UserService userService = mock(UserService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final CryptoSigner signer = new CryptoSigner(VOUCHER_SECRET);

    /** Every SUCCESS row the service wrote, plus any seeded as already there. */
    private final List<VoucherRedemption> written = new ArrayList<>();
    private VoucherService service;
    private LoyaltyUser holder;

    @BeforeEach
    void setUp() {
        service = new VoucherService(vouchers, mock(VoucherBatchRepository.class), redemptions,
                merchants, merchantAuthz, new SupportedCurrencies("USD", "USD"),
                mock(LoyaltyRuleRepository.class), users, userService, mock(NotificationGateway.class),
                mock(FraudService.class), metrics,
                mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null),
                new ExchangeRateService(mock(ExchangeRateRepository.class),
                        new SupportedCurrencies("USD", "USD"), new BigDecimal("25")),
                events);
        when(metrics.redemptionLatency()).thenReturn(mock(io.micrometer.core.instrument.Timer.class));
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenReturn(new Merchant());
        when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(new Merchant());
        when(redemptions.save(any())).thenAnswer(inv -> stamp(inv.getArgument(0)));
        when(redemptions.saveAndFlush(any())).thenAnswer(inv -> stamp(inv.getArgument(0)));
        when(redemptions.existsByVoucherIdAndResult(any(), eq(VoucherRedemption.Result.SUCCESS)))
                .thenAnswer(inv -> written.stream().anyMatch(r -> r.getVoucherId().equals(inv.getArgument(0))));
        when(redemptions.findFirstByMerchantIdAndReferenceAndResult(any(), any(), any()))
                .thenAnswer(inv -> written.stream()
                        .filter(r -> r.getMerchantId().equals(inv.getArgument(0)))
                        .filter(r -> inv.getArgument(1).equals(r.getReference()))
                        .findFirst());
        holder = new LoyaltyUser();
        holder.setId(UUID.randomUUID());
        holder.setTenantId(TENANT);
        holder.setPhoneNumber(HOLDER_PHONE);
        holder.setStatus(LoyaltyUser.Status.ACTIVE);
        when(users.findByTenantIdAndPhoneNumber(TENANT, HOLDER_PHONE)).thenReturn(Optional.of(holder));
        when(userService.spendabilityOf(holder)).thenReturn(UserService.Spendability.OK);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private VoucherRedemption stamp(VoucherRedemption r) {
        if (r.getId() == null) r.setId(UUID.randomUUID());
        r.setRedeemedAt(Instant.now());
        written.add(r);
        return r;
    }

    private Voucher voucher(String code) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT);
        v.setStatus(Voucher.Status.ISSUED);
        v.setUsesRemaining(1);
        v.setValue(new BigDecimal("50.00"));
        v.setRemainingBalance(new BigDecimal("50.00"));
        v.setBaseValue(new BigDecimal("50.0000"));
        v.setCurrency("USD");
        v.setAssigneePhone(HOLDER_PHONE);
        v.setExpiresAt(Instant.now().plus(365, ChronoUnit.DAYS));
        v.setCode(code);
        v.setSignature(signer.sign(TENANT + ":-:" + code));
        when(vouchers.lockByCode(code)).thenReturn(Optional.of(v));
        return v;
    }

    private Voucher voucher() {
        return voucher("4829137605128368");
    }

    /** A use already in the ledger under {@code reference}, made by whoever the three markers say. */
    private VoucherRedemption seeded(Voucher v, String reference, UUID redeemedBy, UUID shop, Boolean staff) {
        VoucherRedemption r = new VoucherRedemption();
        r.setId(UUID.randomUUID());
        r.setTenantId(TENANT);
        r.setVoucherId(v.getId());
        r.setMerchantId(MERCHANT);
        r.setResult(VoucherRedemption.Result.SUCCESS);
        r.setReference(reference);
        r.setAmount(new BigDecimal("0.0100"));
        r.setBalanceAfter(new BigDecimal("49.9900"));
        r.setRedeemedBy(redeemedBy);
        r.setShopId(shop);
        r.setPostedByStaff(staff);
        r.setRedeemedAt(Instant.now());
        written.add(r);
        v.setRemainingBalance(new BigDecimal("49.99"));
        return r;
    }

    private Dtos.RedemptionResponse redeem(Voucher v, String amount, String reference) {
        return service.redeemIdempotent(TENANT, MERCHANT, new Dtos.RedeemVoucherRequest(MERCHANT, v.getCode(),
                null, "TILL-1", "device-1", "10.0.0.1", new BigDecimal(amount), reference));
    }

    private void assertDuplicateReference(Voucher v, String amount, String reference) {
        int before = written.size();
        BigDecimal balance = v.getRemainingBalance();
        assertThatThrownBy(() -> redeem(v, amount, reference))
                .isInstanceOf(LoyaltyException.class)
                .isNotInstanceOf(VoucherCodeGuessException.class)
                .satisfies(e -> {
                    LoyaltyException le = (LoyaltyException) e;
                    assertThat(le.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(le.getCode()).isEqualTo("DUPLICATE_REFERENCE");
                    assertThat(le.getMessage())
                            .isEqualTo("This reference was already used for another voucher redemption.");
                });
        assertThat(written).hasSize(before);
        assertThat(v.getRemainingBalance()).isEqualByComparingTo(balance);
    }

    // ---- callers ----

    /** A POS key's till token: subject pos-key:id, userUuid = key id, its shop (or none). */
    static void asKey(UUID key, UUID shop) {
        var auth = new UsernamePasswordAuthenticationToken(CallerDetails.POS_KEY_SUBJECT_PREFIX + key, null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT, shop, null, key));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    static void asMerchantAdmin(UUID userUuid) {
        var auth = new UsernamePasswordAuthenticationToken("admin@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
        auth.setDetails(new CallerDetails(null, null, null, userUuid));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /** The voucher's holder, in the app: their token proves HOLDER_PHONE. */
    static void asHolder(UUID userUuid) {
        var auth = new UsernamePasswordAuthenticationToken(HOLDER_PHONE, null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, HOLDER_PHONE, userUuid));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    // =====================================================================
    // A till's replay
    // =====================================================================

    @Nested
    class TheTill {

        @Test
        void aUseTheCustomerMadeUnderTheTillsReceipt_isA409_neverTheTillsReplay() {
            // Before the fix the customer's own use of one cent under the till's
            // next receipt; written by the old build, so raw and with no markers.
            Voucher v = voucher();
            seeded(v, RECEIPT, null, null, null);

            asKey(KEY, SHOP);
            // Before: 200, replayed: true, value 0.01, nothing spent, the till
            // reads the customer's use as its own $20.
            assertDuplicateReference(v, "20.00", RECEIPT);
        }

        @Test
        void aUseMarkedAsACustomers_isA409ForEveryKindOfTill() {
            Voucher v = voucher();
            seeded(v, RECEIPT, CUSTOMER_UUID, null, Boolean.FALSE);

            asKey(KEY, SHOP);
            assertDuplicateReference(v, "20.00", RECEIPT);
            asKey(OTHER_KEY, null);
            assertDuplicateReference(v, "20.00", RECEIPT);
            asMerchantAdmin(UUID.randomUUID());
            assertDuplicateReference(v, "20.00", RECEIPT);
        }

        @Test
        void aUseFromBeforeTheMarkers_neverReplays_evenForATokenWithNoUserUuid() {
            // NULL poster on the row, NULL userUuid on the token: the poster half
            // would match. A row with no marker never replays for a till.
            Voucher v = voucher();
            seeded(v, RECEIPT, null, null, null);

            asKey(null, null);
            assertDuplicateReference(v, "20.00", RECEIPT);
        }

        @Test
        void aCallWithNoTokenAtAll_stillReplaysAnUnattributedUse() {
            // An in-process caller (no security context) replays a use with no
            // attribution, as before; only a token-bearing till is refused it.
            Voucher v = voucher();
            VoucherRedemption first = seeded(v, RECEIPT, null, null, null);

            SecurityContextHolder.clearContext();
            assertThat(redeem(v, "20.00", RECEIPT).redemptionId()).isEqualTo(first.getId());
            assertThat(written).hasSize(1);
        }

        @Test
        void theTillsOwnRetry_replays_andSpendsNothing() {
            Voucher v = voucher();
            VoucherRedemption first = seeded(v, RECEIPT, KEY, SHOP, Boolean.TRUE);

            asKey(KEY, SHOP);
            Dtos.RedemptionResponse again = redeem(v, "20.00", RECEIPT);

            assertThat(again.replayed()).isTrue();
            assertThat(again.redemptionId()).isEqualTo(first.getId());
            assertThat(again.reference()).isEqualTo(RECEIPT);
            assertThat(written).hasSize(1);
        }

        @Test
        void aRetryUnderAnotherKeyOfTheSameShop_replays() {
            // POS guide v2.4 §2.4: during a rotation both keys work. A 409 here
            // would send the till to "use a new reference" and spend it again.
            Voucher v = voucher();
            VoucherRedemption first = seeded(v, RECEIPT, OTHER_KEY, SHOP, Boolean.TRUE);

            asKey(KEY, SHOP);
            assertThat(redeem(v, "20.00", RECEIPT).redemptionId()).isEqualTo(first.getId());
            assertThat(written).hasSize(1);
        }

        @Test
        void aUseAnotherShopsTillMade_isA409ForATillWithAShop_markerOrNot() {
            Voucher v = voucher();
            seeded(v, RECEIPT, OTHER_KEY, OTHER_SHOP, Boolean.TRUE);

            asKey(KEY, SHOP);
            assertDuplicateReference(v, "20.00", RECEIPT);
        }

        @Test
        void aShoplessKeysRetryUnderTheRotatedKey_replays() {
            Voucher v = voucher();
            VoucherRedemption first = seeded(v, RECEIPT, OTHER_KEY, null, Boolean.TRUE);

            asKey(KEY, null);
            assertThat(redeem(v, "20.00", RECEIPT).redemptionId()).isEqualTo(first.getId());
            assertThat(written).hasSize(1);
        }

        @Test
        void anotherMerchantAdminsRetry_replays() {
            Voucher v = voucher();
            VoucherRedemption first = seeded(v, RECEIPT, UUID.randomUUID(), null, Boolean.TRUE);

            asMerchantAdmin(UUID.randomUUID());
            assertThat(redeem(v, "20.00", RECEIPT).redemptionId()).isEqualTo(first.getId());
            assertThat(written).hasSize(1);
        }

        @Test
        void aTillsUse_recordsWhoMadeIt_atWhichShop_fromTheToken() {
            Voucher v = voucher();
            asKey(KEY, SHOP);
            redeem(v, "20.00", RECEIPT);

            VoucherRedemption r = written.get(0);
            assertThat(r.getReference()).isEqualTo(RECEIPT);
            assertThat(r.getRedeemedBy()).isEqualTo(KEY);
            assertThat(r.getShopId()).isEqualTo(SHOP);
            assertThat(r.getPostedByStaff()).isTrue();
        }

        @Test
        void aRefusedUse_recordsWhoWasRefused_fromTheToken() {
            Voucher v = voucher();
            v.setExpiresAt(Instant.now().minus(1, ChronoUnit.DAYS));
            asKey(KEY, SHOP);
            assertThatThrownBy(() -> redeem(v, "20.00", RECEIPT)).isInstanceOf(LoyaltyException.class);

            ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
            verify(events, org.mockito.Mockito.atLeastOnce()).publishEvent(published.capture());
            VoucherRedemptionRejectedEvent e = published.getAllValues().stream()
                    .filter(VoucherRedemptionRejectedEvent.class::isInstance)
                    .map(VoucherRedemptionRejectedEvent.class::cast)
                    .findFirst().orElseThrow();
            assertThat(e.redeemedBy()).isEqualTo(KEY);
            assertThat(e.shopId()).isEqualTo(SHOP);
            assertThat(e.postedByStaff()).isTrue();
        }
    }

    // =====================================================================
    // A customer's own reference
    // =====================================================================

    @Nested
    class TheCustomer {

        @Test
        void aCustomersReference_isStoredInTheirOwnNamespace_andEchoedAsSent() {
            Voucher v = voucher();
            asHolder(CUSTOMER_UUID);
            Dtos.RedemptionResponse r = redeem(v, "0.01", RECEIPT);

            assertThat(written.get(0).getReference()).isEqualTo("C:" + holder.getId() + ":" + RECEIPT);
            assertThat(written.get(0).getPostedByStaff()).isFalse();
            assertThat(written.get(0).getRedeemedBy()).isEqualTo(CUSTOMER_UUID);
            assertThat(written.get(0).getShopId()).isNull();
            assertThat(r.reference()).isEqualTo(RECEIPT);

            // The till's redeem under that receipt is the till's own, fresh use.
            asKey(KEY, SHOP);
            Dtos.RedemptionResponse tills = redeem(v, "20.00", RECEIPT);
            assertThat(tills.replayed()).isFalse();
            assertThat(tills.value()).isEqualByComparingTo("20");
            assertThat(written).hasSize(2);
        }

        @Test
        void aCustomersOwnRetry_replays_whateverTokenTheyRetryWith() {
            // The namespace binds the replay to them: a phone-session token (no
            // userUuid) retrying what the super-app token did still replays.
            Voucher v = voucher();
            asHolder(CUSTOMER_UUID);
            Dtos.RedemptionResponse first = redeem(v, "5.00", "ORDER-1");
            asHolder(null);
            Dtos.RedemptionResponse again = redeem(v, "5.00", "ORDER-1");

            assertThat(again.replayed()).isTrue();
            assertThat(again.redemptionId()).isEqualTo(first.redemptionId());
            assertThat(again.reference()).isEqualTo("ORDER-1");
            assertThat(written).hasSize(1);
        }

        @Test
        void aCustomersReferenceOnAnotherOfTheirVouchers_isStillA409() {
            Voucher first = voucher();
            asHolder(CUSTOMER_UUID);
            redeem(first, "5.00", "ORDER-1");
            Voucher other = voucher("7183502649174053");

            assertDuplicateReference(other, "5.00", "ORDER-1");
        }

        @Test
        void aHolderWithNoAccountInTheProgram_isNamespacedByTheVoucher() {
            when(users.findByTenantIdAndPhoneNumber(TENANT, HOLDER_PHONE)).thenReturn(Optional.empty());
            Voucher v = voucher();
            asHolder(CUSTOMER_UUID);
            redeem(v, "5.00", "ORDER-1");
            assertThat(written.get(0).getReference()).isEqualTo("C:" + v.getId() + ":ORDER-1");

            assertThat(redeem(v, "5.00", "ORDER-1").replayed()).isTrue();
            assertThat(written).hasSize(1);
        }
    }

    // =====================================================================
    // The partner API: exactly as before
    // =====================================================================

    @Nested
    class ThePartner {

        private Dtos.RedemptionResponse partnerRedeem(Voucher v, String amount, String reference, String endUser) {
            return service.redeemForPartnerIdempotent(TENANT, MERCHANT,
                    new Dtos.RedeemVoucherRequest(MERCHANT, v.getCode(), null, null, null, null,
                            new BigDecimal(amount), reference),
                    new VoucherService.PartnerRedeemScope(PARTNER, endUser, null, "API", null, false, null));
        }

        @Test
        void aPartnersUse_keepsItsReferenceAsSent_carriesNoTokenAttribution_andReplays() {
            Voucher v = voucher();
            v.setPartnerId(PARTNER);
            Dtos.RedemptionResponse first = partnerRedeem(v, "20.00", "PARTNER-REF-1", "user-1");

            VoucherRedemption r = written.get(0);
            assertThat(r.getReference()).isEqualTo("PARTNER-REF-1");
            assertThat(r.getRedeemedBy()).isNull();
            assertThat(r.getShopId()).isNull();
            assertThat(r.getPostedByStaff()).isNull();

            // No markers on the row, and a partner's retry still replays it.
            Dtos.RedemptionResponse again = partnerRedeem(v, "20.00", "PARTNER-REF-1", "user-1");
            assertThat(again.replayed()).isTrue();
            assertThat(again.redemptionId()).isEqualTo(first.redemptionId());
            assertThat(again.reference()).isEqualTo("PARTNER-REF-1");
            assertThat(written).hasSize(1);
        }

        @Test
        void aPartnersRetryForAnotherUser_isStillIdempotencyMismatch() {
            Voucher v = voucher();
            v.setPartnerId(PARTNER);
            partnerRedeem(v, "20.00", "PARTNER-REF-2", "user-1");

            assertThatThrownBy(() -> partnerRedeem(v, "20.00", "PARTNER-REF-2", "user-2"))
                    .isInstanceOf(LoyaltyException.class)
                    .extracting("code").isEqualTo("IDEMPOTENCY_MISMATCH");
            assertThat(written).hasSize(1);
        }
    }
}

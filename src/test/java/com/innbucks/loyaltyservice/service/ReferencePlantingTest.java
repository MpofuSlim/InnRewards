package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.QrToken;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.QrTokenRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FC-78: a customer could write into a merchant's {@code reference} namespace,
 * and the till's idempotent replay trusted whatever it found there.
 *
 * <ul>
 *   <li>A customer burned a few cents (or 0.0000 points) at the till's merchant
 *       under the till's NEXT receipt number; the till's real burn for that
 *       receipt was then answered as a replay, 200 "Points redeemed", with
 *       nothing debited — at every visit.</li>
 *   <li>A {@code <ref>:redeem} row seeded the same way made the till's checkout
 *       answer {@code replayed: true} with neither leg run.</li>
 *   <li>A transfer note or a QR scanner's reference stored as {@code reference}
 *       made someone else's earn (or burn) a 409, which a till reads as "already
 *       landed": that customer silently earned nothing.</li>
 * </ul>
 *
 * Each case below fails on the code before the fix.
 */
class ReferencePlantingTest {

    static final UUID TENANT = UUID.randomUUID();
    static final UUID MERCHANT = UUID.randomUUID();
    static final UUID SHOP = UUID.randomUUID();
    /** Another shop of the same merchant. */
    static final UUID OTHER_SHOP = UUID.randomUUID();
    static final UUID CUSTOMER_ID = UUID.randomUUID();
    /** The customer's own account across the fleet ({@code userUuid} on their token). */
    static final UUID CUSTOMER_UUID = UUID.randomUUID();
    static final UUID KEY = UUID.randomUUID();
    static final UUID OTHER_KEY = UUID.randomUUID();
    static final String PHONE = "+263771230001";
    static final String RECEIPT = "TILL-1-20261208-0043";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    /** A POS API key's till token, as user-service mints it (userUuid = key id). */
    static void asPosKey(UUID keyId) {
        var auth = new UsernamePasswordAuthenticationToken(CallerDetails.POS_KEY_SUBJECT_PREFIX + keyId, null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT, SHOP, null, keyId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /** A merchant-wide POS key's token that named no shop (POS guide v2.4 §2.2). */
    static void asMerchantKey(UUID keyId) {
        var auth = new UsernamePasswordAuthenticationToken(CallerDetails.POS_KEY_SUBJECT_PREFIX + keyId, null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT, null, null, keyId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /** A merchant admin: no merchant and no shop on the token. */
    static void asMerchantAdmin(UUID userUuid) {
        var auth = new UsernamePasswordAuthenticationToken("admin-" + userUuid + "@test.local", null,
                List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
        auth.setDetails(new CallerDetails(null, null, null, userUuid));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /** A plain customer, signed in to the app. */
    static void asCustomer(UUID userUuid) {
        var auth = new UsernamePasswordAuthenticationToken(PHONE, null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, PHONE, userUuid));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    static LoyaltyUser customer() {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(CUSTOMER_ID);
        u.setTenantId(TENANT);
        u.setPhoneNumber(PHONE);
        return u;
    }

    static LoyaltyTransaction row(TransactionType type, UUID postedBy, String reference) {
        return row(type, postedBy, reference, null, null);
    }

    /** {@link #row} with the V74 marker: what kind of token wrote it. */
    static LoyaltyTransaction row(TransactionType type, UUID postedBy, String reference, UUID shop,
                                  EarnChannel channel, Boolean postedByStaff) {
        LoyaltyTransaction t = row(type, postedBy, reference, shop, channel);
        t.setPostedByStaff(postedByStaff);
        return t;
    }

    /** A row written at {@code shop} (a till's) through {@code channel} (an earn's door). */
    static LoyaltyTransaction row(TransactionType type, UUID postedBy, String reference, UUID shop,
                                  EarnChannel channel) {
        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setShopId(shop);
        t.setChannel(channel);
        t.setId(UUID.randomUUID());
        t.setTenantId(TENANT);
        t.setMerchantId(MERCHANT);
        t.setUserId(CUSTOMER_ID);
        t.setType(type);
        t.setPostedBy(postedBy);
        t.setReference(reference);
        t.setAmount(new BigDecimal("0.01"));
        t.setCurrency("USD");
        t.setPointsDelta(type == TransactionType.REDEMPTION ? BigDecimal.ZERO.negate() : BigDecimal.ZERO);
        return t;
    }

    static ExchangeRateService usdOnlyFx() {
        return new ExchangeRateService(mock(ExchangeRateRepository.class),
                new SupportedCurrencies("USD", "USD"), new BigDecimal("25"));
    }

    // =====================================================================
    // POST /loyalty/redeem
    // =====================================================================

    @Nested
    class TheBurn {

        private final UserService users = mock(UserService.class);
        private final MerchantService merchants = mock(MerchantService.class);
        private final WalletService walletService = mock(WalletService.class);
        private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
        private final RedemptionRateService rateService = mock(RedemptionRateService.class);
        @SuppressWarnings("unchecked")
        private final ObjectProvider<RedemptionService> self = mock(ObjectProvider.class);
        private final RedemptionService service = new RedemptionService(users, merchants, walletService,
                transactions, mock(LoyaltyMetrics.class), rateService, mock(MemberActivityNotifier.class), self,
                new SupportedCurrencies("USD", "USD"), usdOnlyFx(), mock(MerchantAuthz.class));

        @BeforeEach
        void stubs() {
            when(users.require(TENANT, CUSTOMER_ID)).thenReturn(customer());
            Merchant m = new Merchant();
            m.setId(MERCHANT);
            m.setTenantId(TENANT);
            m.setCurrency("USD");
            when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(m);
            when(rateService.valueOf(any(), eq("USD"))).thenReturn(new BigDecimal("1.0000"));
            Wallet w = new Wallet();
            w.setId(UUID.randomUUID());
            w.setBalance(new BigDecimal("1000"));
            when(walletService.mainWallet(PHONE)).thenReturn(w);
            when(walletService.apply(any(), any(), any(), any(), any())).thenReturn(new BigDecimal("900"));
            when(self.getObject()).thenReturn(service);
        }

        private Dtos.RedemptionRequest burn(String reason, String reference) {
            return new Dtos.RedemptionRequest(MERCHANT, CUSTOMER_ID, new BigDecimal("100"), reason, reference);
        }

        @Test
        void aBurnTheCustomerPlantedUnderTheTillsReceipt_isA409ForTheTill_neverAFreeReplay() {
            // The customer's own 0-point burn, written before this fix: right
            // merchant, right customer, the till's next receipt number, and no
            // shop (a customer's token carries none).
            LoyaltyTransaction planted = row(TransactionType.REDEMPTION, CUSTOMER_UUID, RECEIPT);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(planted));

            asPosKey(KEY);
            assertThatThrownBy(() -> service.redeemPointsIdempotent(TENANT, MERCHANT, burn("till", RECEIPT), true))
                    .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                        assertThat(e.getCode()).isEqualTo("DUPLICATE_REFERENCE");
                        assertThat(e.getMessage()).isEqualTo("transaction with this merchant reference already exists");
                    });
            // No "Points redeemed", no balance read, nothing debited.
            verify(walletService, never()).mainWallet(any());
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void anUnattributedRowUnderTheReceipt_isNotTheTillsEither() {
            // A phone-session customer's token carries no userUuid, so a burn they
            // planted before the fix has posted_by NULL.
            when(transactions.findMerchantReference(MERCHANT, RECEIPT))
                    .thenReturn(Optional.of(row(TransactionType.REDEMPTION, null, RECEIPT)));

            asPosKey(KEY);
            assertThatThrownBy(() -> service.redeemPoints(TENANT, MERCHANT, burn("till", RECEIPT), true))
                    .isInstanceOf(LoyaltyException.class).extracting("code").isEqualTo("DUPLICATE_REFERENCE");
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void theTillsOwnRetry_stillReplays_withNoSecondDebit() {
            LoyaltyTransaction mine = row(TransactionType.REDEMPTION, KEY, RECEIPT);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(mine));

            asPosKey(KEY);
            RedemptionService.RedemptionResult r =
                    service.redeemPointsIdempotent(TENANT, MERCHANT, burn("till", RECEIPT), true);

            assertThat(r.transactionId()).isEqualTo(mine.getId());
            assertThat(r.balance()).isEqualByComparingTo("1000");
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void aRetryUnderAnotherKeyOfTheSameShop_replays_withNoSecondDebit() {
            // POS guide §2.4: during a rotation "both work in between", so a retry
            // can go out under the new key. A 409 here would say "nothing was
            // debited" for a burn that was, and the till would burn again.
            LoyaltyTransaction first = row(TransactionType.REDEMPTION, OTHER_KEY, RECEIPT, SHOP, null);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(first));

            asPosKey(KEY);
            RedemptionService.RedemptionResult r =
                    service.redeemPointsIdempotent(TENANT, MERCHANT, burn("till", RECEIPT), true);

            assertThat(r.transactionId()).isEqualTo(first.getId());
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void aBurnAtAnotherShopOfTheMerchant_isA409() {
            // A till's own burn there, staff-written: a caller with a shop on its
            // token keeps the shop rule all the same.
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(
                    row(TransactionType.REDEMPTION, OTHER_KEY, RECEIPT, OTHER_SHOP, null, Boolean.TRUE)));

            asPosKey(KEY);
            assertThatThrownBy(() -> service.redeemPoints(TENANT, MERCHANT, burn("till", RECEIPT), true))
                    .isInstanceOf(LoyaltyException.class).extracting("code").isEqualTo("DUPLICATE_REFERENCE");
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void anotherCallersBurnWithNoShop_isA409ForATillWithAShop() {
            // A merchant key that named no shop, or a merchant admin, wrote it: no
            // shop on the row, and this caller's token names a shop, so the shop
            // rule decides and it is not this till's.
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(
                    row(TransactionType.REDEMPTION, OTHER_KEY, RECEIPT, null, null, Boolean.TRUE)));

            asPosKey(KEY);
            assertThatThrownBy(() -> service.redeemPoints(TENANT, MERCHANT, burn("till", RECEIPT), true))
                    .isInstanceOf(LoyaltyException.class).extracting("code").isEqualTo("DUPLICATE_REFERENCE");
        }

        @Test
        void aShoplessKeysRetryUnderTheRotatedKey_replaysOnce_withNoSecondDebit() {
            // POS guide v2.4 §2.2 and §2.4: a merchant-wide key that named no shop
            // burned under the old key; the retry goes out under the new one.
            // Neither the poster nor a shop matches; the row is staff-written.
            LoyaltyTransaction first = row(TransactionType.REDEMPTION, OTHER_KEY, RECEIPT, null, null, Boolean.TRUE);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(first));

            asMerchantKey(KEY);
            RedemptionService.RedemptionResult r =
                    service.redeemPointsIdempotent(TENANT, MERCHANT, burn("till", RECEIPT), true);

            assertThat(r.transactionId()).isEqualTo(first.getId());
            assertThat(r.balance()).isEqualByComparingTo("1000");
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
            verify(transactions, never()).saveAndFlush(any());
        }

        @Test
        void anotherMerchantAdminsRetry_replays_withNoSecondDebit() {
            UUID firstAdmin = UUID.randomUUID();
            LoyaltyTransaction first = row(TransactionType.REDEMPTION, firstAdmin, RECEIPT, null, null, Boolean.TRUE);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(first));

            asMerchantAdmin(UUID.randomUUID());
            RedemptionService.RedemptionResult r =
                    service.redeemPointsIdempotent(TENANT, MERCHANT, burn("till", RECEIPT), true);

            assertThat(r.transactionId()).isEqualTo(first.getId());
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void aCustomersBurn_isA409ForAShoplessTill_markedOrFromBeforeTheMarker() {
            // FALSE: written under the customer's own token since V74. NULL: a
            // burn written before V74, with no shop, the plant this fix closes;
            // posted_by is the customer's account or NULL (a phone session).
            for (LoyaltyTransaction planted : List.of(
                    row(TransactionType.REDEMPTION, CUSTOMER_UUID, RECEIPT, null, null, Boolean.FALSE),
                    row(TransactionType.REDEMPTION, CUSTOMER_UUID, RECEIPT, null, null, null),
                    row(TransactionType.REDEMPTION, null, RECEIPT, null, null, null))) {
                when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(planted));
                for (Runnable caller : List.<Runnable>of(() -> asMerchantKey(KEY),
                        () -> asMerchantAdmin(UUID.randomUUID()))) {
                    caller.run();
                    assertThatThrownBy(() -> service.redeemPoints(TENANT, MERCHANT, burn("till", RECEIPT), true))
                            .isInstanceOf(LoyaltyException.class).extracting("code")
                            .isEqualTo("DUPLICATE_REFERENCE");
                }
            }
            verify(walletService, never()).mainWallet(any());
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void everyBurn_recordsWhatKindOfTokenWroteIt() {
            asMerchantKey(KEY);
            service.redeemPoints(TENANT, MERCHANT, burn("till", RECEIPT), true);
            asCustomer(CUSTOMER_UUID);
            service.redeemPoints(TENANT, MERCHANT, burn("coffee", "ORDER-1"), true);
            SecurityContextHolder.clearContext();
            service.redeemPoints(TENANT, MERCHANT, burn("ticket-redeem", "INN-20261208-ab12cd:redeem"));

            ArgumentCaptor<LoyaltyTransaction> saved = ArgumentCaptor.forClass(LoyaltyTransaction.class);
            verify(transactions, org.mockito.Mockito.times(3)).saveAndFlush(saved.capture());
            assertThat(saved.getAllValues()).extracting(LoyaltyTransaction::getPostedByStaff)
                    .containsExactly(Boolean.TRUE, Boolean.FALSE, null);
        }

        @Test
        void aPlainCustomersReference_isStoredInTheirOwnNamespace_neverAsTheTillsReceipt() {
            asCustomer(CUSTOMER_UUID);
            service.redeemPoints(TENANT, MERCHANT, burn("coffee", RECEIPT), true);

            String own = "C:" + CUSTOMER_ID + ":" + RECEIPT;
            verify(transactions).findMerchantReference(MERCHANT, own);
            verify(transactions, never()).findMerchantReference(MERCHANT, RECEIPT);
            ArgumentCaptor<LoyaltyTransaction> saved = ArgumentCaptor.forClass(LoyaltyTransaction.class);
            verify(transactions).saveAndFlush(saved.capture());
            assertThat(saved.getValue().getReference()).isEqualTo(own);
            assertThat(saved.getValue().getPostedBy()).isEqualTo(CUSTOMER_UUID);
        }

        @Test
        void aPlainCustomersRetry_stillReplaysTheirOwnBurn() {
            String own = "C:" + CUSTOMER_ID + ":" + RECEIPT;
            LoyaltyTransaction theirs = row(TransactionType.REDEMPTION, CUSTOMER_UUID, own);
            when(transactions.findMerchantReference(MERCHANT, own)).thenReturn(Optional.of(theirs));

            asCustomer(CUSTOMER_UUID);
            RedemptionService.RedemptionResult r =
                    service.redeemPointsIdempotent(TENANT, MERCHANT, burn("coffee", RECEIPT), true);

            assertThat(r.transactionId()).isEqualTo(theirs.getId());
            verify(walletService, never()).apply(any(), any(), any(), any(), any());
        }

        @Test
        void aPlainCustomersReason_storedInPlaceOfAReference_isTheirsToo() {
            asCustomer(null); // a phone-session token: no userUuid
            service.redeemPoints(TENANT, MERCHANT, burn(RECEIPT, null), true);

            ArgumentCaptor<LoyaltyTransaction> saved = ArgumentCaptor.forClass(LoyaltyTransaction.class);
            verify(transactions).save(saved.capture());
            assertThat(saved.getValue().getReference()).isEqualTo("C:" + CUSTOMER_ID + ":" + RECEIPT);
        }

        @Test
        void aTillsReference_isStoredExactlyAsSent() {
            asPosKey(KEY);
            service.redeemPoints(TENANT, MERCHANT, burn("till", RECEIPT), true);

            ArgumentCaptor<LoyaltyTransaction> saved = ArgumentCaptor.forClass(LoyaltyTransaction.class);
            verify(transactions).saveAndFlush(saved.capture());
            assertThat(saved.getValue().getReference()).isEqualTo(RECEIPT);
            assertThat(saved.getValue().getPostedBy()).isEqualTo(KEY);
        }

        @Test
        void anS2sBurn_keepsItsReferenceAsSent_andReplaysItsOwnRow() {
            // ticketing / payment-service: no token, posted_by NULL on both sides.
            String booking = "INN-20261208-ab12cd:redeem";
            service.redeemPoints(TENANT, MERCHANT, burn("ticket-redeem", booking));
            ArgumentCaptor<LoyaltyTransaction> saved = ArgumentCaptor.forClass(LoyaltyTransaction.class);
            verify(transactions).saveAndFlush(saved.capture());
            assertThat(saved.getValue().getReference()).isEqualTo(booking);

            LoyaltyTransaction first = row(TransactionType.REDEMPTION, null, booking);
            when(transactions.findMerchantReference(MERCHANT, booking)).thenReturn(Optional.of(first));
            assertThat(service.redeemPoints(TENANT, MERCHANT, burn("ticket-redeem", booking)).transactionId())
                    .isEqualTo(first.getId());
        }
    }

    // =====================================================================
    // POST /loyalty/shops/{shopId}/guest-checkout
    // =====================================================================

    @Nested
    class TheTillCheckout {

        private final ShopRepository shops = mock(ShopRepository.class);
        private final MerchantService merchants = mock(MerchantService.class);
        private final UserService users = mock(UserService.class);
        private final TransactionService transactionService = mock(TransactionService.class);
        private final RedemptionService redemptionService = mock(RedemptionService.class);
        private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
        private final ShopCheckoutService service = new ShopCheckoutService(shops, merchants, users,
                transactionService, redemptionService, mock(WalletRepository.class), mock(LoyaltyMetrics.class),
                transactions);

        private final String burnRef = RECEIPT + ":redeem";

        @BeforeEach
        void stubs() {
            Shop shop = new Shop();
            shop.setId(SHOP);
            shop.setTenantId(TENANT);
            shop.setMerchantId(MERCHANT);
            when(shops.findById(SHOP)).thenReturn(Optional.of(shop));
            Merchant m = new Merchant();
            m.setId(MERCHANT);
            m.setTenantId(TENANT);
            m.setCurrency("USD");
            when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(m);
            when(users.findByPhone(TENANT, PHONE)).thenReturn(Optional.of(customer()));
        }

        private ShopCheckoutService.TillResult checkout() {
            return service.tillCheckout(TENANT, SHOP, PHONE, new BigDecimal("7.00"), new BigDecimal("5.00"),
                    null, null, RECEIPT);
        }

        private void assertRefusedAndNothingRan() {
            assertThatThrownBy(this::checkout)
                    .isInstanceOfSatisfying(LoyaltyException.class, e -> {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                        assertThat(e.getCode()).isEqualTo("DUPLICATE_REFERENCE");
                    });
            verify(redemptionService, never()).redeemPoints(any(), any(), any(), anyBoolean());
            verify(transactionService, never()).post(any(), any(), any(), any(), any());
        }

        @Test
        void aRedeemRowTheCustomerSeeded_isNotAReplayOfTheTillsCheckout() {
            // POST /loyalty/redeem as themselves, reference "<receipt>:redeem".
            when(transactions.findMerchantReference(MERCHANT, burnRef))
                    .thenReturn(Optional.of(row(TransactionType.REDEMPTION, CUSTOMER_UUID, burnRef)));

            asPosKey(KEY);
            assertRefusedAndNothingRan();
        }

        @Test
        void aRetryUnderAnotherKeyOfTheSameShop_replays_andMovesNothing() {
            LoyaltyTransaction earn = row(TransactionType.PURCHASE, OTHER_KEY, RECEIPT, SHOP, EarnChannel.TYPED_PHONE);
            LoyaltyTransaction burn = row(TransactionType.REDEMPTION, OTHER_KEY, burnRef, SHOP, null);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(earn));
            when(transactions.findMerchantReference(MERCHANT, burnRef)).thenReturn(Optional.of(burn));

            asPosKey(KEY);
            ShopCheckoutService.TillResult t = checkout();

            assertThat(t.replayed()).isTrue();
            assertThat(t.result().redemptionTransactionId()).isEqualTo(burn.getId());
            verify(redemptionService, never()).redeemPoints(any(), any(), any(), anyBoolean());
            verify(transactionService, never()).post(any(), any(), any(), any(), any());
        }

        @Test
        void aQrEarnTheCustomerScannedAtThisShop_isNotACheckoutsEarn() {
            // A QR earn carries the shop that ISSUED the QR, and before this fix
            // the scanning customer chose its reference. Same shop, a PURCHASE
            // type: still not the till's earn.
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(
                    row(TransactionType.PURCHASE, CUSTOMER_UUID, RECEIPT, SHOP, EarnChannel.QR_PRESENCE)));

            asPosKey(KEY);
            assertRefusedAndNothingRan();
        }

        @Test
        void aQrEarnUnderTheReceipt_isNotACheckoutsEarn_evenFromTheSamePoster() {
            when(transactions.findMerchantReference(MERCHANT, RECEIPT))
                    .thenReturn(Optional.of(row(TransactionType.QR_PAY, KEY, RECEIPT)));

            asPosKey(KEY);
            assertRefusedAndNothingRan();
        }

        @Test
        void aCheckoutAtAnotherShopOfTheMerchant_isA409() {
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(
                    row(TransactionType.PURCHASE, OTHER_KEY, RECEIPT, OTHER_SHOP, EarnChannel.TYPED_PHONE)));
            when(transactions.findMerchantReference(MERCHANT, burnRef))
                    .thenReturn(Optional.of(row(TransactionType.REDEMPTION, OTHER_KEY, burnRef, OTHER_SHOP, null)));

            asPosKey(KEY);
            assertRefusedAndNothingRan();
        }

        @Test
        void aShoplessTokensRetry_replaysOnTheShopInTheUrl_andMovesNothing() {
            // Another merchant admin (or a rotated merchant-wide key) retries the
            // checkout another one rang up at this shop: the token has no shop,
            // so the URL's decides, and both legs carry it.
            UUID firstAdmin = UUID.randomUUID();
            LoyaltyTransaction earn = row(TransactionType.PURCHASE, firstAdmin, RECEIPT, SHOP,
                    EarnChannel.TYPED_PHONE, Boolean.TRUE);
            LoyaltyTransaction burn = row(TransactionType.REDEMPTION, firstAdmin, burnRef, SHOP, null, Boolean.TRUE);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(earn));
            when(transactions.findMerchantReference(MERCHANT, burnRef)).thenReturn(Optional.of(burn));

            asMerchantAdmin(UUID.randomUUID());
            ShopCheckoutService.TillResult t = checkout();

            assertThat(t.replayed()).isTrue();
            assertThat(t.result().purchaseTransactionId()).isEqualTo(earn.getId());
            assertThat(t.result().redemptionTransactionId()).isEqualTo(burn.getId());
            verify(redemptionService, never()).redeemPoints(any(), any(), any(), anyBoolean());
            verify(transactionService, never()).post(any(), any(), any(), any(), any());
        }

        @Test
        void aShoplessTokensCheckout_isA409WhenTheReferenceWasRungUpAtAnotherShop() {
            // Staff-written at the merchant's other shop: the marker alone is not
            // enough at a checkout, whose shop is in the URL.
            UUID firstAdmin = UUID.randomUUID();
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(row(
                    TransactionType.PURCHASE, firstAdmin, RECEIPT, OTHER_SHOP, EarnChannel.TYPED_PHONE, Boolean.TRUE)));
            when(transactions.findMerchantReference(MERCHANT, burnRef)).thenReturn(Optional.of(
                    row(TransactionType.REDEMPTION, firstAdmin, burnRef, OTHER_SHOP, null, Boolean.TRUE)));

            asMerchantKey(KEY);
            assertRefusedAndNothingRan();
        }

        @Test
        void aShoplessToken_stillGets409ForARedeemRowTheCustomerSeeded() {
            when(transactions.findMerchantReference(MERCHANT, burnRef)).thenReturn(Optional.of(
                    row(TransactionType.REDEMPTION, CUSTOMER_UUID, burnRef, null, null, Boolean.FALSE)));

            asMerchantAdmin(UUID.randomUUID());
            assertRefusedAndNothingRan();
        }

        @Test
        void theTillsOwnCheckoutRetry_stillReplays_andMovesNothing() {
            LoyaltyTransaction earn = row(TransactionType.PURCHASE, KEY, RECEIPT);
            LoyaltyTransaction burn = row(TransactionType.REDEMPTION, KEY, burnRef);
            when(transactions.findMerchantReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(earn));
            when(transactions.findMerchantReference(MERCHANT, burnRef)).thenReturn(Optional.of(burn));

            asPosKey(KEY);
            ShopCheckoutService.TillResult t = checkout();

            assertThat(t.replayed()).isTrue();
            assertThat(t.result().purchaseTransactionId()).isEqualTo(earn.getId());
            assertThat(t.result().redemptionTransactionId()).isEqualTo(burn.getId());
            verify(redemptionService, never()).redeemPoints(any(), any(), any(), anyBoolean());
            verify(transactionService, never()).post(any(), any(), any(), any(), any());
        }
    }

    // =====================================================================
    // POST /loyalty/transactions (the till's earn)
    // =====================================================================

    @Nested
    class TheEarn {

        // Real default method over the repository, so the service's lookup is
        // filtered exactly as findMerchantReference filters it; the any-type
        // finder answers with the customer's transfer note.
        private final LoyaltyTransactionRepository transactions =
                mock(LoyaltyTransactionRepository.class, CALLS_REAL_METHODS);
        private final UserService users = mock(UserService.class);
        private final MerchantService merchants = mock(MerchantService.class);
        private final RulesEngine rulesEngine = mock(RulesEngine.class);
        private final TransactionService service = new TransactionService(transactions, users, merchants,
                mock(WalletService.class), rulesEngine, mock(LoyaltyMetrics.class), mock(MemberActivityNotifier.class),
                new LoyaltyProperties(null, null, null, null, null, null, null), mock(FraudService.class),
                mock(StaffRegistry.class), new SupportedCurrencies("USD", "USD"), usdOnlyFx(),
                mock(MerchantAuthz.class));

        @Test
        void aTransferNoteUnderTheTillsReceipt_noLongerRefusesSomeoneElsesEarn() {
            Merchant m = new Merchant();
            m.setId(MERCHANT);
            m.setTenantId(TENANT);
            m.setCurrency("USD");
            m.setStatus(Merchant.Status.ACTIVE);
            when(merchants.requireMerchant(TENANT, MERCHANT)).thenReturn(m);
            LoyaltyUser other = new LoyaltyUser();
            other.setId(UUID.randomUUID());
            other.setPhoneNumber("+263771230002");
            when(users.findOrCreatePending(TENANT, "+263771230002", MERCHANT)).thenReturn(other);
            // Customer A's P2P transfer, reason = the till's next receipt number.
            LoyaltyTransaction note = row(TransactionType.TRANSFER, CUSTOMER_UUID, RECEIPT);
            when(transactions.findFirstByMerchantIdAndReference(MERCHANT, RECEIPT)).thenReturn(Optional.of(note));
            when(rulesEngine.evaluate(any(), any(), any(), any()))
                    .thenReturn(new RulesEngine.Evaluation(BigDecimal.ZERO, null, null, null));

            asPosKey(KEY);
            Dtos.TransactionResponse posted = service.post(TENANT, MERCHANT,
                    new Dtos.TransactionRequest(MERCHANT, null, "+263771230002", TransactionType.PURCHASE,
                            new BigDecimal("10.00"), "USD", RECEIPT),
                    SHOP, EarnChannel.TYPED_PHONE);

            assertThat(posted.reference()).isEqualTo(RECEIPT);
            verify(transactions).findFirstByMerchantIdAndReferenceAndTypeNotIn(MERCHANT, RECEIPT,
                    LoyaltyTransactionRepository.OUTSIDE_MERCHANT_REFERENCES);
            verify(transactions).saveAndFlush(any());
        }
    }

    // =====================================================================
    // POST /loyalty/qr/consume
    // =====================================================================

    @Nested
    class TheQrScan {

        private final QrTokenRepository qrs = mock(QrTokenRepository.class);
        private final TransactionService transactionService = mock(TransactionService.class);
        private final UserService userService = mock(UserService.class);
        private final MerchantRepository merchantRepo = mock(MerchantRepository.class);
        private final QrService qrService = new QrService(qrs, transactionService, mock(TransferService.class),
                mock(FraudService.class), userService,
                new MerchantAuthz(merchantRepo, mock(ShopRepository.class)), mock(StaffRegistry.class),
                new LoyaltyProperties(null, new LoyaltyProperties.Qr(
                        "unit-test-qr-secret-unit-test-qr-secret-unit-test", 300), null, null, null, null, null),
                new SupportedCurrencies("USD", "USD"));

        @Test
        void theScannersReference_isKeptInTheScannersOwnNamespace_neverTheMerchants() {
            Merchant m = new Merchant();
            m.setId(MERCHANT);
            m.setTenantId(TENANT);
            when(merchantRepo.findById(MERCHANT)).thenReturn(Optional.of(m));
            when(qrs.save(any(QrToken.class))).thenAnswer(inv -> inv.getArgument(0));
            LoyaltyUser scanner = customer();
            when(userService.require(TENANT, CUSTOMER_ID)).thenReturn(scanner);
            when(transactionService.postForShop(any(), any(), any(), any(), any()))
                    .thenReturn(new Dtos.TransactionResponse(UUID.randomUUID(), TransactionType.PURCHASE,
                            new BigDecimal("10.00"), BigDecimal.TEN, BigDecimal.TEN, null, null, SHOP, null,
                            EarnChannel.QR_PRESENCE, "x", Instant.now(), null, "USD", new BigDecimal("10.00")));

            // The till's supervisor shows a QR for a 10.00 sale...
            var admin = new UsernamePasswordAuthenticationToken("admin@test.local", null,
                    List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
            admin.setDetails(new CallerDetails(MERCHANT, SHOP, "+263770000101", UUID.randomUUID()));
            SecurityContextHolder.getContext().setAuthentication(admin);
            qrService.issue(TENANT, new Dtos.QrIssueRequest(QrToken.SourceType.MERCHANT, MERCHANT,
                    TransactionType.PURCHASE, new BigDecimal("10.00"), "USD", null));
            ArgumentCaptor<QrToken> issued = ArgumentCaptor.forClass(QrToken.class);
            verify(qrs).save(issued.capture());
            QrToken q = issued.getValue();
            when(qrs.lockByToken(q.getToken())).thenReturn(Optional.of(q));

            // ...and the customer scans it naming the till's next receipt number.
            asCustomer(CUSTOMER_UUID);
            qrService.consume(TENANT, new Dtos.QrConsumeRequest(q.getToken(), q.getSignature(), CUSTOMER_ID, RECEIPT));

            ArgumentCaptor<Dtos.TransactionRequest> earn = ArgumentCaptor.forClass(Dtos.TransactionRequest.class);
            verify(transactionService).postForShop(eq(TENANT), eq(MERCHANT), earn.capture(), eq(SHOP),
                    eq(EarnChannel.QR_PRESENCE));
            assertThat(earn.getValue().reference()).isEqualTo("C:" + CUSTOMER_ID + ":" + RECEIPT);
        }
    }
}

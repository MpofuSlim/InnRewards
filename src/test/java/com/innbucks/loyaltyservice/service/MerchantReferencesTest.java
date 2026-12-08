package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two FC-78 rules in isolation: a customer's own string is kept in their own
 * namespace, deterministically and inside the column; and a replay answers only
 * the poster that wrote the row.
 */
class MerchantReferencesTest {

    private static final UUID CUSTOMER = UUID.fromString("11111111-2222-3333-4444-555555555555");

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ---- customerScoped ----

    @Test
    void aShortValue_staysReadable_behindTheCustomersOwnPrefix() {
        assertThat(MerchantReferences.customerScoped(CUSTOMER, "ORDER-4471"))
                .isEqualTo("C:11111111-2222-3333-4444-555555555555:ORDER-4471");
    }

    @Test
    void null_staysNull() {
        assertThat(MerchantReferences.customerScoped(CUSTOMER, null)).isNull();
    }

    @Test
    void theLongestReadableValue_fillsTheColumnExactly_andOneMoreCharacterIsHashed() {
        String prefix = "C:" + CUSTOMER + ":";
        String fits = "x".repeat(MerchantReferences.COLUMN_WIDTH - prefix.length());
        assertThat(MerchantReferences.customerScoped(CUSTOMER, fits))
                .isEqualTo(prefix + fits)
                .hasSize(MerchantReferences.COLUMN_WIDTH);

        String tooLong = fits + "x";
        String hashed = MerchantReferences.customerScoped(CUSTOMER, tooLong);
        assertThat(hashed).startsWith(prefix + "#").doesNotContain(tooLong)
                .hasSizeLessThanOrEqualTo(MerchantReferences.COLUMN_WIDTH);
    }

    @Test
    void aTillLengthValue_isHashed_insideTheColumn_andTheSameEveryTime() {
        // 96 characters is the longest reference a till may send (FC-66).
        String receipt = "R".repeat(96);
        String first = MerchantReferences.customerScoped(CUSTOMER, receipt);
        assertThat(first).hasSizeLessThanOrEqualTo(MerchantReferences.COLUMN_WIDTH)
                .isEqualTo(MerchantReferences.customerScoped(CUSTOMER, receipt))
                .isNotEqualTo(MerchantReferences.customerScoped(CUSTOMER, "R".repeat(95) + "S"));
    }

    @Test
    void twoCustomers_neverShareAValue_andNeitherEverEqualsWhatTheTillSent() {
        UUID other = UUID.randomUUID();
        String receipt = "TILL-1-20261208-0043";
        assertThat(MerchantReferences.customerScoped(CUSTOMER, receipt))
                .isNotEqualTo(MerchantReferences.customerScoped(other, receipt))
                .isNotEqualTo(receipt);
    }

    // ---- postedByCaller ----

    @Test
    void theSamePoster_isTheCaller() {
        UUID key = UUID.randomUUID();
        authenticate(key);
        assertThat(MerchantReferences.postedByCaller(postedBy(key))).isTrue();
    }

    @Test
    void anotherPoster_isNot_andNeitherIsAnUnattributedRow() {
        authenticate(UUID.randomUUID());
        assertThat(MerchantReferences.postedByCaller(postedBy(UUID.randomUUID()))).isFalse();
        assertThat(MerchantReferences.postedByCaller(postedBy(null))).isFalse();
    }

    @Test
    void anS2sCall_isThePosterOfAnS2sRow_only() {
        // No token at all: the service-to-service paths (ticketing, payment-service).
        assertThat(MerchantReferences.postedByCaller(postedBy(null))).isTrue();
        assertThat(MerchantReferences.postedByCaller(postedBy(UUID.randomUUID()))).isFalse();
    }

    // ---- atCallersShop / replayableByCaller ----

    @Test
    void aRowAtTheTokensShop_isTheCallersShop_whoeverPostedIt() {
        UUID shop = UUID.randomUUID();
        authenticate(UUID.randomUUID(), shop);
        LoyaltyTransaction row = postedBy(UUID.randomUUID());
        row.setShopId(shop);
        assertThat(MerchantReferences.atCallersShop(row)).isTrue();
        assertThat(MerchantReferences.replayableByCaller(row)).isTrue();
    }

    @Test
    void aRowWithNoShop_orAnotherShop_isNeverTheCallersShop() {
        authenticate(UUID.randomUUID(), UUID.randomUUID());
        LoyaltyTransaction noShop = postedBy(UUID.randomUUID());
        LoyaltyTransaction otherShop = postedBy(UUID.randomUUID());
        otherShop.setShopId(UUID.randomUUID());
        assertThat(MerchantReferences.atCallersShop(noShop)).isFalse();
        assertThat(MerchantReferences.atCallersShop(otherShop)).isFalse();
        assertThat(MerchantReferences.replayableByCaller(noShop)).isFalse();
        assertThat(MerchantReferences.replayableByCaller(otherShop)).isFalse();
    }

    @Test
    void aTokenWithNoShop_hasNoShopToMatch_evenARowWithNone() {
        authenticate(UUID.randomUUID(), null);
        assertThat(MerchantReferences.atCallersShop(postedBy(UUID.randomUUID()))).isFalse();
        SecurityContextHolder.clearContext();
        assertThat(MerchantReferences.atCallersShop(postedBy(null))).isFalse();
    }

    private static LoyaltyTransaction postedBy(UUID poster) {
        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setPostedBy(poster);
        return t;
    }

    private static void authenticate(UUID userId) {
        authenticate(userId, UUID.randomUUID());
    }

    private static void authenticate(UUID userId, UUID shop) {
        var auth = new UsernamePasswordAuthenticationToken("pos-key:" + userId, null,
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(UUID.randomUUID(), shop, null, userId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.security.CallerDetails;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/**
 * Who may write, and who may replay, a merchant's {@code reference} (FC-78).
 *
 * <p>{@code (merchant_id, reference)} is the till's idempotency key: unique
 * across the earn and burn types ({@code uq_txn_merchant_reference}, V16), and a
 * same-reference retry is answered from the row already there. Two rules keep
 * that key the till's own:
 *
 * <ol>
 *   <li><b>A replay answers only the till that wrote the row</b>
 *       ({@link #replayableByCaller}): the same poster ({@code posted_by} is the
 *       caller's {@code userUuid}: a POS key's id, a cashier's account, NULL for
 *       the service-to-service paths), OR the same shop (the row's non-null
 *       {@code shop_id} is the shop on the caller's token), OR, for a caller
 *       whose token names no shop, a row a business or staff token wrote
 *       ({@code posted_by_staff} TRUE, V74). The shop and staff halves keep a
 *       retry working when it goes out under another key (POS guide v2.4 §2.4:
 *       during a rotation "both work in between"), another cashier's login at
 *       the shop, or another merchant admin: a 409 there would tell the till
 *       "nothing was debited" for a burn that was, and it would burn again. A
 *       customer's row never carries a shop (their token has none) and is never
 *       staff-written ({@code posted_by_staff} FALSE, or NULL before V74), so it
 *       never replays for a till. Anything else under the same reference is the
 *       409 a reference collision always was.</li>
 *   <li><b>A customer's own string never enters the merchant's namespace</b>
 *       ({@link #customerScoped}). A plain customer's redeem {@code reference}
 *       (or its {@code reason}, stored in its place when no reference is sent)
 *       and a QR scanner's {@code reference} are stored as
 *       {@code C:<their loyalty user id>:<value>}. A till never sends that, so a
 *       customer can no longer claim the till's next receipt number, and the
 *       customer's own retry still finds its own row.</li>
 * </ol>
 *
 * A transfer's note and an operator's adjustment reason are outside the
 * namespace by type: {@code LoyaltyTransactionRepository.findMerchantReference}
 * never reads them.
 */
public final class MerchantReferences {

    /** Width of {@code loyalty_transactions.reference} (VARCHAR(100)). */
    static final int COLUMN_WIDTH = 100;

    /** Marks a value as a customer's own, never a till's. */
    static final String CUSTOMER_PREFIX = "C:";

    /** Marks the hashed form of a value too long to keep readable. */
    static final String HASHED_MARKER = "#";

    private MerchantReferences() {}

    /**
     * True when the current caller may have this burn replayed to it:
     * {@link #postedByCaller}, {@link #atCallersShop} or
     * {@link #staffWrittenForShoplessCaller}.
     */
    public static boolean replayableByCaller(LoyaltyTransaction row) {
        return postedByCaller(row) || atCallersShop(row) || staffWrittenForShoplessCaller(row);
    }

    /**
     * The same rule for a voucher use (FC-91, V75): may the current caller have
     * this use replayed for its retry under the same reference? The three
     * halves of {@link #replayableByCaller(LoyaltyTransaction)}, read from
     * {@code redeemed_by}, {@code shop_id} and {@code posted_by_staff}: the same
     * poster, the use's shop is the token's, or, for a business or staff token
     * that names no shop, a business or staff token made the use. The redeem has
     * already refused a staff caller that does not administer or work for the
     * merchant ({@code VoucherService.requireMayRedeemAt}).
     *
     * <p><b>Stricter than the burn on a use with no marker:</b> a use made before
     * V75, or with no token behind it, replays only for a caller that has no
     * token either (an in-process call), never for a till. Such a row has no
     * shop and no poster to tell a till's use from a customer's, so the poster
     * half would come down to NULL = NULL, which a token without a
     * {@code userUuid} would match. A partner's use never reaches this. A
     * customer is never asked this: their reference is in their own namespace
     * ({@link #customerScoped}), which binds the replay to them.
     */
    public static boolean replayableByCaller(VoucherRedemption use) {
        if (use.getPostedByStaff() == null) {
            return use.getRedeemedBy() == null && CallerDetails.currentPosterIsStaff() == null;
        }
        UUID shop = CallerDetails.currentShopId();
        return Objects.equals(use.getRedeemedBy(), CallerDetails.currentUserId())
                || (shop != null && shop.equals(use.getShopId()))
                || (shop == null && Boolean.TRUE.equals(CallerDetails.currentPosterIsStaff())
                        && use.getPostedByStaff());
    }

    /**
     * True when the caller is a business or staff token that names no shop (a
     * merchant-wide POS key that named none, a merchant admin, SUPER_ADMIN) and
     * a business or staff token wrote the row ({@code posted_by_staff} TRUE).
     * Such a till has no shop to compare, so this is how its retry under a
     * rotated key, or another admin's, finds its own burn. Callers on the burn
     * have already been refused unless they administer or work for the row's
     * merchant, so the row is one of that merchant's own.
     *
     * <p>Never true for a row a customer wrote ({@code FALSE}), for a row with
     * no token behind it, or for one written before V74 ({@code NULL}): those
     * keep the poster and shop rules, so a burn a customer planted before the
     * fix never replays. Never true for a caller with a shop on its token, who
     * keeps the shop rule.
     */
    public static boolean staffWrittenForShoplessCaller(LoyaltyTransaction row) {
        return CallerDetails.currentShopId() == null
                && Boolean.TRUE.equals(CallerDetails.currentPosterIsStaff())
                && Boolean.TRUE.equals(row.getPostedByStaff());
    }

    /**
     * True when the current caller is the poster this row recorded: the same
     * {@code userUuid}, or both without one (a service-to-service call). A
     * POS key's tokens all carry the key's id, so its retry is always its own.
     */
    public static boolean postedByCaller(LoyaltyTransaction row) {
        return Objects.equals(row.getPostedBy(), CallerDetails.currentUserId());
    }

    /**
     * True when the row was written at the shop on the caller's token: a shop
     * key, a merchant key's token that names a shop, a cashier's or a
     * supervisor's login. Never true for a token with no shop (a merchant key
     * that named none, a merchant admin, SUPER_ADMIN, a customer, no token), nor
     * for a row with no shop.
     */
    public static boolean atCallersShop(LoyaltyTransaction row) {
        return atShop(row, CallerDetails.currentShopId());
    }

    /** True when {@code shop} is non-null and is the row's shop. */
    public static boolean atShop(LoyaltyTransaction row, UUID shop) {
        return shop != null && shop.equals(row.getShopId());
    }

    /**
     * {@code value} kept in the customer's own namespace:
     * {@code C:<userId>:<value>}, readable whenever that fits the column (a
     * value of up to 61 characters), else {@code C:<userId>:#<SHA-256 of the
     * value, base64url>} (83 characters). Deterministic, so the customer's retry
     * with the same value finds the same row. Null stays null.
     */
    public static String customerScoped(UUID userId, String value) {
        if (value == null) {
            return null;
        }
        String prefix = CUSTOMER_PREFIX + userId + ":";
        if (prefix.length() + value.length() <= COLUMN_WIDTH) {
            return prefix + value;
        }
        return prefix + HASHED_MARKER + sha256(value);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}

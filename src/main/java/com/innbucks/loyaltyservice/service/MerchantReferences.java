package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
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
 *       {@code shop_id} is the shop on the caller's token). The shop half keeps a
 *       retry working when it goes out under another key of that shop (POS guide
 *       v2.4 §2.4: during a rotation "both work in between") or another cashier's
 *       login at it: a 409 there would tell the till "nothing was debited" for a
 *       burn that was, and it would burn again. A customer's row never carries a
 *       shop (their token has none), so it never replays for a till. Anything
 *       else under the same reference is the 409 a reference collision always
 *       was.</li>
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
     * True when the current caller may have this row replayed to it:
     * {@link #postedByCaller} or {@link #atCallersShop}.
     */
    public static boolean replayableByCaller(LoyaltyTransaction row) {
        return postedByCaller(row) || atCallersShop(row);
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
        UUID shop = CallerDetails.currentShopId();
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

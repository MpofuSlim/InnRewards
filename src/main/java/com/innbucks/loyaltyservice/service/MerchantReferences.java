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
 *   <li><b>A replay answers only the poster that wrote the row</b>
 *       ({@link #postedByCaller}). {@code posted_by} is the caller's
 *       {@code userUuid}: a POS key's id, a cashier's account, NULL for the
 *       service-to-service paths (no token). A till only ever retries its own
 *       call, so its retry still replays; anyone else's row under the same
 *       reference is the 409 a reference collision always was.</li>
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
     * True when the current caller is the poster this row recorded: the same
     * {@code userUuid}, or both without one (a service-to-service call). A
     * POS key's tokens all carry the key's id, so its retry is always its own.
     */
    public static boolean postedByCaller(LoyaltyTransaction row) {
        return Objects.equals(row.getPostedBy(), CallerDetails.currentUserId());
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

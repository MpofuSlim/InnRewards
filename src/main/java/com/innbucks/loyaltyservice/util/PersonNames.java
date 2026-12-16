package com.innbucks.loyaltyservice.util;

import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The one rule for a person's name that goes out in a customer message: a
 * voucher's recipient ({@code assigneeName}) and sender ({@code senderName}),
 * on every way a voucher is made (issue, purchase order, voucher list, the
 * partner API).
 *
 * <p>A name is printed in front of a stranger, from InnBucks' own WhatsApp
 * business number and SMS sender ("Hi {name}, {sender} sent you a voucher").
 * Before FC-82 only the partner API checked it; the staff paths only stripped
 * HTML, so a merchant's staff could put "Your InnBucks account is blocked,
 * verify at evil.example" into a message that arrives from InnBucks. The rule:
 *
 * <ul>
 *   <li>HTML is stripped, and control, invisible-format (bidi, zero-width) and
 *       line/paragraph-separator characters become spaces, then runs of spaces
 *       collapse: harmless to fix silently, and no name needs them;</li>
 *   <li><b>no link or web address</b>: no real name has one, so it is always
 *       refused, never rewritten (a rewritten link may still read as one);</li>
 *   <li>at most {@link #MAX_LENGTH} characters after cleaning, which bounds how
 *       much text anyone can put into a message through a name.</li>
 * </ul>
 *
 * <p>The partner API keeps its own published answers ({@code 400 BAD_NAME} for a
 * link, a longer name cut at the cap); every staff path refuses with the
 * standard {@code 400 "Validation failed"} naming the field, through
 * {@link #check()}.
 */
public final class PersonNames {

    /** The longest name a customer message carries (the partner API's cap since V62). */
    public static final int MAX_LENGTH = 40;

    /** What reads as a link: a scheme, {@code www.}, or a domain under a TLD people click. */
    private static final Pattern LINK_LIKE = Pattern.compile(
            "(?i)(https?:|www\\.|\\b[a-z0-9-]+\\.(com|net|org|info|biz|io|co|zw|me|ly|link|xyz)\\b)");

    /** Control, format (bidi, zero-width) and line/paragraph separators. */
    private static final Pattern UNSENDABLE = Pattern.compile("[\\p{Cc}\\p{Cf}\\u2028\\u2029]");

    static final String LINK_MESSAGE = "can't contain a link or a web address";
    static final String LENGTH_MESSAGE = "can be at most " + MAX_LENGTH + " characters";

    private PersonNames() {
    }

    /**
     * HTML stripped, unsendable characters turned into spaces, spaces collapsed
     * and trimmed. Null for null or a name that is empty once cleaned. Never
     * refuses: safe on a path that must not fail (a paid order's issue).
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = HtmlSanitizer.stripAll(raw);
        s = UNSENDABLE.matcher(s).replaceAll(" ").replaceAll("\\s+", " ").strip();
        return s.isEmpty() ? null : s;
    }

    /** Whether the text reads as (or contains) a link. */
    public static boolean containsLink(String s) {
        return s != null && LINK_LIKE.matcher(s).find();
    }

    /** The problem with an already-normalized name, or null when it may be sent. */
    public static String problem(String normalized) {
        if (normalized == null) {
            return null;
        }
        if (containsLink(normalized)) {
            return LINK_MESSAGE;
        }
        if (normalized.length() > MAX_LENGTH) {
            return LENGTH_MESSAGE;
        }
        return null;
    }

    /**
     * A business name (a merchant's or a shop's) printed in customer messages
     * (2026-12-16): refused with the standard {@code 400 "Validation failed"},
     * {@code {field: "can't contain a link or a web address"}}, when it reads as a
     * link. Only the link rule: a business name keeps its own length limit (200),
     * and a long one is shortened in the message instead ({@code MessageNames}).
     */
    public static void refuseLink(String field, String name) {
        if (containsLink(normalize(name))) {
            throw new LoyaltyDataException(HttpStatus.BAD_REQUEST, "400 BAD_REQUEST", "Validation failed",
                    new LinkedHashMap<>(Map.of(field, LINK_MESSAGE)));
        }
    }

    /** A fresh check for one request's names. */
    public static Check check() {
        return new Check();
    }

    /**
     * Collects every bad name of one request so the caller is told about all of
     * them at once, in the shape bean validation uses.
     */
    public static final class Check {

        private final Map<String, String> errors = new LinkedHashMap<>();

        private Check() {
        }

        /** The cleaned name, or null; a bad one is recorded under {@code field}. */
        public String clean(String field, String raw) {
            String name = normalize(raw);
            String problem = problem(name);
            if (problem != null) {
                errors.putIfAbsent(field, problem);
            }
            return name;
        }

        /** Throws {@code 400 "Validation failed"} with {@code {field: message}} when any name was bad. */
        public void throwIfInvalid() {
            if (!errors.isEmpty()) {
                throw new LoyaltyDataException(HttpStatus.BAD_REQUEST, "400 BAD_REQUEST", "Validation failed",
                        new LinkedHashMap<>(errors));
            }
        }
    }
}

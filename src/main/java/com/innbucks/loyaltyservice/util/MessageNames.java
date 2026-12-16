package com.innbucks.loyaltyservice.util;

/**
 * A merchant's, shop's or brand's name as it may be PRINTED in a customer
 * message (2026-12-16). The stored name is never changed; only the copy that
 * goes into the text.
 *
 * <p>Merchant and shop names were printed verbatim ("your InnBucks voucher for
 * {name} is ready", "Thanks for shopping at {name}"), up to 200 characters,
 * from InnBucks' own WhatsApp number and SMS sender. A name that reads as a link
 * turned the platform's message into the sender's advert or a phishing lure.
 * New names are refused at create and update ({@link PersonNames#refuseLink});
 * this covers the rows written before that, and bounds the length:
 *
 * <ul>
 *   <li>cleaned like a person's name ({@link PersonNames#normalize});</li>
 *   <li>a name that reads as a link is DROPPED (null): every template already
 *       reads without a name ("Show this code at checkout", "our shop"), which is
 *       the neutral wording;</li>
 *   <li>longer than {@link #MAX_LENGTH} is cut at the last space before it (or
 *       hard at it when there is none).</li>
 * </ul>
 */
public final class MessageNames {

    /** The longest business name a message carries (the person-name cap). */
    public static final int MAX_LENGTH = PersonNames.MAX_LENGTH;

    private MessageNames() {
    }

    /** The name to print, or null when none should be (blank, or a link). */
    public static String forMessage(String raw) {
        String name = PersonNames.normalize(raw);
        if (name == null || PersonNames.containsLink(name)) {
            return null;
        }
        if (name.codePointCount(0, name.length()) <= MAX_LENGTH) {
            return name;
        }
        String cut = name.substring(0, name.offsetByCodePoints(0, MAX_LENGTH));
        int space = cut.lastIndexOf(' ');
        if (space >= MAX_LENGTH / 2) {
            cut = cut.substring(0, space);
        }
        return cut.strip();
    }
}

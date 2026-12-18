package com.innbucks.loyaltyservice.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Who made a request, for the access log line (2026-12-18, "See who did it" in
 * CLAUDE.md): a caller KIND, a stable id that is never a secret, and the shop
 * and merchant the token names. Read only from what was verified — the
 * {@link Authentication} {@link JwtFilter} built (it stashes it on the request
 * under {@link #AUTHENTICATION_ATTRIBUTE}, because the access log runs outside
 * the security chain, whose context is cleared before the log line is written),
 * or the {@link PartnerRequest} {@code VoucherPartnerAuthFilter} verified.
 *
 * <p>Never a token, never an email, never a whole phone: a customer with no
 * {@code userUuid} is named by their masked phone
 * ({@link CallerDetails#maskedPhoneForLog()}), a
 * person with neither by {@code sub#} and the first 12 hex of the SHA-256 of
 * their subject.
 */
public record CallerSummary(Kind kind, String id, UUID shopId, UUID merchantId) {

    /** The verified authentication, stashed by {@link JwtFilter} for the access log. */
    public static final String AUTHENTICATION_ATTRIBUTE = CallerSummary.class.getName() + ".authentication";

    public static final CallerSummary ANONYMOUS = new CallerSummary(Kind.ANONYMOUS, null, null, null);

    /** What kind of caller; the {@code caller=} value of the access line. */
    public enum Kind {
        /** A plain customer token ({@link CallerDetails#isPlainCustomer()}). */
        CUSTOMER("customer"),
        /** A POS API key's till token ({@link CallerDetails#isPosApiKey()}). */
        POS_KEY("pos_key"),
        /** A support agent: holds {@code loyalty-support:read} and is not SUPER_ADMIN. */
        SUPPORT("support"),
        /** Every other signed-in token: Foundry portal people, cashiers, InnBucks staff. */
        STAFF("staff"),
        /** The partner voucher API, by its verified signed request (V62). */
        PARTNER("partner"),
        /** No verified caller (public paths, S2S internal paths, a refused token). */
        ANONYMOUS("anonymous");

        private final String tag;

        Kind(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    /** The caller of {@code request}: the partner's, else the stashed authentication's. */
    public static CallerSummary of(HttpServletRequest request) {
        if (request == null) {
            return ANONYMOUS;
        }
        Object partner = request.getAttribute(PartnerRequest.ATTRIBUTE);
        if (partner instanceof PartnerRequest p && p.partner() != null) {
            return new CallerSummary(Kind.PARTNER, String.valueOf(p.partner().getId()), null, null);
        }
        Object auth = request.getAttribute(AUTHENTICATION_ATTRIBUTE);
        return auth instanceof Authentication a ? of(a) : ANONYMOUS;
    }

    /** The caller an authentication describes. */
    public static CallerSummary of(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return ANONYMOUS;
        }
        CallerDetails cd = auth.getDetails() instanceof CallerDetails d ? d : null;
        UUID userId = cd == null ? null : cd.userId();
        UUID shopId = cd == null ? null : cd.shopId();
        UUID merchantId = cd == null ? null : cd.merchantId();
        Kind kind = kindOf(auth, userId);
        String id;
        if (userId != null) {
            id = userId.toString();
        } else if (kind == Kind.CUSTOMER && cd != null && cd.maskedPhoneForLog() != null) {
            id = cd.maskedPhoneForLog();
        } else {
            id = subjectRef(auth.getName());
        }
        return new CallerSummary(kind, id, shopId, merchantId);
    }

    private static Kind kindOf(Authentication auth, UUID userId) {
        if (CallerDetails.isPlainCustomer(auth)) {
            return Kind.CUSTOMER;
        }
        boolean shopUser = false;
        boolean superAdmin = false;
        boolean support = false;
        for (GrantedAuthority a : auth.getAuthorities()) {
            String name = a.getAuthority();
            if ("ROLE_SHOP_USER".equals(name)) shopUser = true;
            if ("ROLE_SUPER_ADMIN".equals(name)) superAdmin = true;
            if (SupportPermissions.READ.equals(name)) support = true;
        }
        // CallerDetails.isPosApiKey's three-part rule, on an explicit authentication.
        if (shopUser && userId != null
                && (CallerDetails.POS_KEY_SUBJECT_PREFIX + userId).equals(auth.getName())) {
            return Kind.POS_KEY;
        }
        if (support && !superAdmin) {
            return Kind.SUPPORT;
        }
        return Kind.STAFF;
    }

    /** {@code sub#} and 12 hex of the subject's SHA-256, or null when there is none. */
    static String subjectRef(String subject) {
        if (subject == null || subject.isBlank()) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(subject.strip().getBytes(StandardCharsets.UTF_8));
            return "sub#" + HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

package com.innbucks.loyaltyservice.security;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.time.Instant;

/**
 * What {@code POST /loyalty/session/exchange} needs to know about the
 * phone-scoped bearer that called it, beyond the phone (FC-83): which token it
 * is ({@code jti}), when it was minted ({@code iat}), and whether it was minted
 * from a refresh chain already.
 *
 * <p>{@link JwtFilter} puts it on the request, only for a phone-scoped session
 * token, after the token has been verified. The exchange reads it with
 * {@link #current()}; a request without one is refused (fail closed), so the
 * exchange can never be reached by a token whose freshness nobody checked.
 *
 * @param tokenId       the bearer's {@code jti}; null when it has none
 * @param issuedAt      the bearer's {@code iat}; null when it has none
 * @param fromChain     the bearer carries {@link JwtUtil#SESSION_CHAIN_CLAIM}:
 *                      it was handed out by an exchange or a refresh
 */
public record PhoneProof(String tokenId, Instant issuedAt, boolean fromChain) {

    /** The request attribute {@link JwtFilter} stores it under. */
    public static final String REQUEST_ATTRIBUTE = PhoneProof.class.getName();

    /** The current request's proof, or null when there is none. */
    public static PhoneProof current() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return null;
        }
        Object proof = attributes.getAttribute(REQUEST_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return proof instanceof PhoneProof p ? p : null;
    }
}

package com.innbucks.loyaltyservice.security;

import io.micrometer.core.instrument.Counter;

/**
 * Checks a voucher's stored signature: under the configured secret, or, while
 * legacy signatures are accepted, under the old placeholder secret every
 * voucher was signed with until 2026-12-16 (when {@code loyalty.voucher.*}
 * started to bind). Constant-time ({@link CryptoSigner#verify}).
 */
public final class VoucherSignatureCheck {

    private final CryptoSigner current;
    private final CryptoSigner legacy;
    private final Counter legacyAccepted;

    /**
     * @param legacySecret the placeholder secret, or null to accept no legacy
     *                     signature; ignored when it equals {@code secret}
     */
    public VoucherSignatureCheck(String secret, String legacySecret, Counter legacyAccepted) {
        this.current = new CryptoSigner(secret);
        this.legacy = legacySecret == null || legacySecret.equals(secret) ? null : new CryptoSigner(legacySecret);
        this.legacyAccepted = legacyAccepted;
    }

    public boolean valid(String payload, String signature) {
        if (current.verify(payload, signature)) {
            return true;
        }
        if (legacy != null && legacy.verify(payload, signature)) {
            if (legacyAccepted != null) legacyAccepted.increment();
            return true;
        }
        return false;
    }

    /** Whether a signature from the placeholder secret is still accepted. */
    public boolean acceptsLegacy() {
        return legacy != null;
    }
}

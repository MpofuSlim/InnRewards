package com.innbucks.loyaltyservice.security;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Component
public class JwtUtil {

    @Value("${jwt.secret}")
    private String secret;

    // OWASP A02 stage-1 RS256/JWKS migration (dual-verify). Optional RSA public
    // key: when set, this service verifies BOTH HS256 and RS256 tokens (selected
    // by the token's own `alg` header). When unset it behaves exactly as before
    // (HS256 only). This is a verifier — it never mints, so no private key here.
    @Value("${jwt.public-key:}")
    private String publicKeyPem;

    private PublicKey rsaPublicKey;
    private Locator<Key> keyLocator;
    private volatile boolean keysReady;

    // @PostConstruct validates config at boot under Spring; ensureKeyMaterial()
    // also runs lazily on first use so plain unit tests that `new JwtUtil()` +
    // set fields via reflection (no Spring lifecycle) still work. Idempotent.
    @PostConstruct
    void initKeyMaterial() {
        ensureKeyMaterial();
    }

    private void ensureKeyMaterial() {
        if (keysReady) {
            return;
        }
        synchronized (this) {
            if (keysReady) {
                return;
            }
            SecretKey hmacKey = getSigningKey();
            if (publicKeyPem != null && !publicKeyPem.isBlank()) {
                this.rsaPublicKey = parseRsaPublicKey(publicKeyPem);
            }
            this.keyLocator = (Header header) -> {
                if (header instanceof ProtectedHeader ph) {
                    String alg = ph.getAlgorithm();
                    if ("RS256".equals(alg) || "RS384".equals(alg) || "RS512".equals(alg)) {
                        if (rsaPublicKey == null) {
                            throw new io.jsonwebtoken.security.SignatureException(
                                    "RS-signed token presented but no jwt.public-key is configured");
                        }
                        return rsaPublicKey;
                    }
                }
                return hmacKey;
            };
            this.keysReady = true;
        }
    }

    private static PublicKey parseRsaPublicKey(String pem) {
        try {
            // A PEM kept on one line in an env file or a k8s Secret carries its line
            // breaks as literal two-character "\n" escapes. A backslash is not Base64, so
            // left in, it failed the boot; drop the escapes before the armour and whitespace.
            byte[] der = Base64.getDecoder().decode(
                    pem.replace("\\n", "").replace("\\r", "")
                            .replaceAll("-----BEGIN [^-]+-----", "")
                            .replaceAll("-----END [^-]+-----", "")
                            .replaceAll("\\s", ""));
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalStateException("Invalid jwt.public-key (expected PKCS#8/X.509 PEM)", e);
        }
    }

    /** Fixed JWT issuer (iss) required on every token this service verifies.
     *  Minted by user-service; a token lacking it (or with a different value)
     *  is rejected even when the shared HS256 signature checks out. */
    public static final String TOKEN_ISSUER = "innbucks-ticketing";

    /** Fixed JWT audience (aud) required on every token this service verifies. */
    public static final String TOKEN_AUDIENCE = "innbucks-app";

    private SecretKey getSigningKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Mints a roles-empty, phone-scoped customer session — the ONLY token this
     * service ever creates. Everything else here verifies.
     *
     * <h2>Why loyalty mints at all</h2>
     * The partner registration endpoint proves a phone from the caller's own
     * InnBucks session. Having proved it, the natural thing to hand back is a
     * session for the endpoints that proof unlocks. Routing that through
     * user-service would mean a new internal endpoint, a network hop on the
     * registration path, and a failure mode where the phone is registered but
     * the token mint fails — for a token this service is the only consumer of.
     *
     * <h2>Why that is not a new power</h2>
     * loyalty already holds the shared HS256 {@code jwt.secret} (it must, to
     * verify), so this adds a use, not a capability. What bounds it is the
     * SHAPE: an empty roles list and a single scope marker. Every other service
     * in the fleet gates customer endpoints on {@code hasRole('CUSTOMER')},
     * which a roles-empty token fails, so this is inert everywhere but here.
     *
     * <p><b>The empty roles list is the safety property.</b> Minting with
     * {@code roles: [CUSTOMER]} would turn a phone-ownership proof into a
     * fleet-wide passwordless login — booking, payment, event and seat would all
     * accept it. Never add roles here.
     *
     * <p>Claims are deliberately minimal and mirror user-service's
     * {@code generateScopedPhoneToken} exactly, because {@code JwtFilter} must
     * treat both mints identically: no tier, no verified, and above all no
     * {@code userId} — an ownership proof of a phone is not an identity in
     * anyone's user table, and loyalty's checks compare the phone.
     *
     * @param phoneNumber the E.164 phone just PROVED — never one a caller
     *                    merely supplied alongside the proof.
     * @param scope       the {@code services} marker {@code JwtFilter} accepts.
     */
    public String generateLoyaltySessionToken(String phoneNumber, String scope, long ttlMillis) {
        return generateLoyaltySessionToken(phoneNumber, scope, ttlMillis, false);
    }

    /**
     * The claim on an access token minted FROM a refresh chain (an exchange or
     * a refresh, FC-83). Such a token already belongs to a chain, so
     * {@code POST /loyalty/session/exchange} refuses it: otherwise one captured
     * access token would open a second, independent chain that renews forever.
     * Read with {@link #extractSessionChain}.
     */
    public static final String SESSION_CHAIN_CLAIM = "sessionChain";

    /**
     * As {@link #generateLoyaltySessionToken(String, String, long)}, marking the
     * token {@link #SESSION_CHAIN_CLAIM} when {@code fromChain}. The marker
     * grants nothing; it only stops the token being exchanged for a chain.
     */
    public String generateLoyaltySessionToken(String phoneNumber, String scope, long ttlMillis,
                                              boolean fromChain) {
        var builder = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(phoneNumber)
                .claim("roles", List.of())
                .claim("services", List.of(scope))
                .claim("phoneNumber", phoneNumber);
        if (fromChain) {
            builder.claim(SESSION_CHAIN_CLAIM, true);
        }
        return builder
                .issuer(TOKEN_ISSUER)
                .audience().add(TOKEN_AUDIENCE).and()
                .issuedAt(new java.util.Date())
                .expiration(new java.util.Date(System.currentTimeMillis() + ttlMillis))
                .signWith(getSigningKey())
                .compact();
    }

    public String extractEmail(String token) {
        return getClaims(token).getSubject();
    }

    @SuppressWarnings("unchecked")
    public List<String> extractRoles(String token) {
        Object raw = getClaims(token).get("roles");
        if (raw instanceof Collection<?> c) {
            return c.stream().map(Object::toString).toList();
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    public List<String> extractServices(String token) {
        Object raw = getClaims(token).get("services");
        if (raw instanceof Collection<?> c) {
            return c.stream().map(Object::toString).toList();
        }
        return List.of();
    }

    /**
     * The raw {@code perms} claim: the permission codes user-service resolved
     * for the caller's roles at mint time (its {@code PermissionResolver}).
     * Returns only the claim's STRING entries, unvalidated — {@link JwtFilter}
     * decides which of them become authorities. A missing claim, a claim that is
     * not an array, or an array of non-strings is an empty list: fail closed.
     */
    public List<String> extractPermissions(String token) {
        Object raw = getClaims(token).get("perms");
        if (raw instanceof Collection<?> c) {
            return c.stream().filter(String.class::isInstance).map(String.class::cast).toList();
        }
        return List.of();
    }

    public Integer extractTier(String token) {
        return getClaims(token).get("tier", Integer.class);
    }

    public Boolean extractVerified(String token) {
        return getClaims(token).get("verified", Boolean.class);
    }

    public String extractPhoneNumber(String token) {
        return getClaims(token).get("phoneNumber", String.class);
    }

    public UUID extractMerchantId(String token) {
        return extractUuidClaim(token, "merchantId");
    }

    public UUID extractShopId(String token) {
        return extractUuidClaim(token, "shopId");
    }

    /**
     * The organization the session acts for (user-service V39), or null when
     * the session has chosen none — a customer, platform staff, a phone-proof
     * session, or someone in several organizations who has not picked one yet.
     */
    public UUID extractOrganizationId(String token) {
        return extractUuidClaim(token, "orgId");
    }

    /** The caller's role in {@link #extractOrganizationId}: OWNER, ADMIN or STAFF; null without one. */
    public String extractOrganizationRole(String token) {
        return getClaims(token).get("orgRole", String.class);
    }

    /** The organization's ACTIVE products, lowercase ("loyalty", "marketplace", "ticketing"). */
    public List<String> extractProducts(String token) {
        Object raw = getClaims(token).get("products");
        if (raw instanceof Collection<?> c) {
            return c.stream().map(Object::toString).toList();
        }
        return List.of();
    }

    /**
     * Stable cross-service UUID of the caller, read from the {@code userUuid}
     * claim that user-service already mints on every access token. This is the
     * key tenant membership is checked against (see {@code TenantContext}).
     * Returns null for tokens minted before the claim landed — those callers
     * fall back to the email check.
     */
    public UUID extractUserId(String token) {
        return extractUuidClaim(token, "userUuid");
    }

    /**
     * Per-user session epoch from the {@code tokenVersion} claim (OWASP A07 /
     * CWE-613). {@link JwtFilter} compares it against the fleet-current value
     * published to shared Redis ({@code auth:tokenver:<userUuid>}) to reject
     * tokens superseded by a newer login / password change. Returns
     * {@code null} when the claim is absent or unparseable — a legacy token
     * without the claim carries no version to enforce, so the filter fails
     * open rather than 401ing it.
     */
    public Long extractTokenVersion(String token) {
        try {
            Object raw = getClaims(token).get("tokenVersion");
            if (raw instanceof Number n) return n.longValue();
            if (raw == null) return null;
            return Long.parseLong(raw.toString());
        } catch (Exception e) {
            return null;
        }
    }

    private UUID extractUuidClaim(String token, String claim) {
        String raw = getClaims(token).get(claim, String.class);
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** The token's {@code jti}, or null when it has none. */
    public String extractTokenId(String token) {
        try {
            String id = getClaims(token).getId();
            return id == null || id.isBlank() ? null : id;
        } catch (Exception e) {
            return null;
        }
    }

    /** The token's {@code iat}, or null when it has none. */
    public java.time.Instant extractIssuedAt(String token) {
        try {
            java.util.Date iat = getClaims(token).getIssuedAt();
            return iat == null ? null : iat.toInstant();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * user-service's {@code JwtUtil.PHONE_PROOF_CLAIM} (FC-90): {@code true} only on
     * a session a phone proved (the Super app's {@code /auth/exchange}, kept across
     * refreshes, and the gate sign-in). Never set on a password sign-in.
     */
    public static final String PHONE_PROOF_CLAIM = "phoneProof";

    /**
     * True only when the token carries {@link #PHONE_PROOF_CLAIM} as a JSON
     * {@code true}. A string, a number or anything else is no proof.
     */
    public boolean extractPhoneProof(String token) {
        try {
            return Boolean.TRUE.equals(getClaims(token).get(PHONE_PROOF_CLAIM));
        } catch (Exception e) {
            return false;
        }
    }

    /** True when the token was minted from a refresh chain ({@link #SESSION_CHAIN_CLAIM}). */
    public boolean extractSessionChain(String token) {
        try {
            Object v = getClaims(token).get(SESSION_CHAIN_CLAIM);
            return Boolean.TRUE.equals(v) || "true".equals(String.valueOf(v));
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isTokenValid(String token) {
        try {
            getClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            // A null or empty token is jjwt's IllegalArgumentException, not a
            // JwtException: it is just as invalid (fleet-contracts/jwt-verification.json).
            return false;
        }
    }

    /**
     * True when the JWT carries the {@code mustChangePassword} claim. The
     * filter uses this to gate every authenticated request — a user who
     * hasn't rotated their temp password may not call any endpoint in this
     * service. Returns false for absent / unparseable claims.
     */
    public boolean extractMustChangePassword(String token) {
        try {
            Boolean v = getClaims(token).get("mustChangePassword", Boolean.class);
            return Boolean.TRUE.equals(v);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * At most this many characters (fleet-contracts/jwt-verification.json,
     * version 2). The fleet's largest token, a SUPER_ADMIN's with every
     * permission spelled out and an RS256 signature, is a few kilobytes.
     */
    static final int MAX_TOKEN_LENGTH = 8192;
    private static final java.util.regex.Pattern COMPACT_JWS =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");
    private static final String BASE64URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    /**
     * One token, one spelling (2026-12-17, fleet-contracts/jwt-verification.json
     * version 2): exactly three base64url segments, at most
     * {@value #MAX_TOKEN_LENGTH} characters, each segment canonical (the unused
     * low bits of its last character zero, and never a length jjwt would have
     * to guess at). jjwt accepted a token with {@code ~}, {@code =}, {@code +/}
     * appended or its last character spelled differently, so one token had any
     * number of spellings: a separate logout-denylist hash and a separate
     * limiter bucket for each. Checked before anything is parsed, and answered
     * as the same "invalid token" as any other malformed one.
     */
    static boolean hasOneSpelling(String token) {
        if (token == null || token.length() > MAX_TOKEN_LENGTH || !COMPACT_JWS.matcher(token).matches()) {
            return false;
        }
        int start = 0;
        while (true) {
            int dot = token.indexOf('.', start);
            int end = dot < 0 ? token.length() : dot;
            if (!canonicalSegment(token, start, end)) return false;
            if (dot < 0) return true;
            start = dot + 1;
        }
    }

    private static boolean canonicalSegment(String token, int from, int to) {
        int length = to - from;
        if (length == 0) return true; // only the third: an unsigned token, which the parser refuses
        switch (length % 4) {
            case 0:
                return true;
            case 1:
                return false; // no whole byte in the last character: not base64url at all
            case 2:
                return (BASE64URL.indexOf(token.charAt(to - 1)) & 0x0F) == 0;
            default:
                return (BASE64URL.indexOf(token.charAt(to - 1)) & 0x03) == 0;
        }
    }

    /**
     * Extract the {@code homeCountry} claim (ISO 3166-1 alpha-2, e.g.
     * {@code ZW}) — the customer's MSISDN-derived routing key set by
     * user-service's JwtUtil at mint time. Returns null on any failure or
     * when the claim is absent (legacy tokens, staff tokens without an
     * MSISDN, customers whose phone prefix isn't a known InnBucks market).
     * JwtFilter pushes it into MDC for the request's lifetime.
     */
    public String extractHomeCountry(String token) {
        try {
            String home = getClaims(token).get("homeCountry", String.class);
            return (home == null || home.isBlank()) ? null : home;
        } catch (Exception e) {
            return null;
        }
    }

    private Claims getClaims(String token) {
        if (token != null && !token.isEmpty() && !hasOneSpelling(token)) {
            throw new io.jsonwebtoken.MalformedJwtException("not a compact JWS in its one spelling");
        }
        ensureKeyMaterial();
        return Jwts.parser()
                .keyLocator(keyLocator)
                .requireIssuer(TOKEN_ISSUER)
                .requireAudience(TOKEN_AUDIENCE)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}

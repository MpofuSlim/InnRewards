package com.innbucks.loyaltyservice.security;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins loyalty's half of the fleet's RS256 migration, stage 1 (dual verify),
 * the same contract as ticketing's {@code JwtUtilRs256Test} (security hardening
 * batch, 2026-12-09):
 * <ul>
 *   <li>with no {@code jwt.public-key}, HS256 only, exactly as before: an RS256
 *       token is refused, not silently accepted;</li>
 *   <li>with one, BOTH algorithms verify, picked by the token's own {@code alg};</li>
 *   <li>an RS256 token signed by any other key, an unsigned ({@code alg: none})
 *       token, and an HS256 token signed with another secret are refused;</li>
 *   <li>loyalty's OWN session tokens stay HS256 whatever is configured, since
 *       loyalty is their only consumer.</li>
 * </ul>
 * The verifier code already shipped (it was there before this batch); these
 * cases are what was missing.
 */
class JwtUtilRs256Test {

    private static final String SECRET = "test-test-test-test-test-test-test-test";
    private static KeyPair fleetKeys;
    private static KeyPair otherKeys;
    private static String fleetPublicPem;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        fleetKeys = gen.generateKeyPair();
        otherKeys = gen.generateKeyPair();
        fleetPublicPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(fleetKeys.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
    }

    private static JwtUtil hsOnly() {
        JwtUtil u = new JwtUtil();
        ReflectionTestUtils.setField(u, "secret", SECRET);
        return u;
    }

    private static JwtUtil dualVerify() {
        JwtUtil u = hsOnly();
        ReflectionTestUtils.setField(u, "publicKeyPem", fleetPublicPem);
        return u;
    }

    private static String rs256(KeyPair keys, String subject) {
        return Jwts.builder()
                .subject(subject)
                .claim("roles", List.of("CUSTOMER"))
                .claim("phoneNumber", "+263771234567")
                .issuer(JwtUtil.TOKEN_ISSUER)
                .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(keys.getPrivate(), Jwts.SIG.RS256)
                .compact();
    }

    private static String hs256(String secret, String subject) {
        return Jwts.builder()
                .subject(subject)
                .issuer(JwtUtil.TOKEN_ISSUER)
                .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)))
                .compact();
    }

    private static String algOf(String jwt) {
        String header = new String(Base64.getUrlDecoder().decode(jwt.substring(0, jwt.indexOf('.'))),
                StandardCharsets.UTF_8);
        int i = header.indexOf("\"alg\"");
        int q1 = header.indexOf('"', header.indexOf(':', i));
        return header.substring(q1 + 1, header.indexOf('"', q1 + 1));
    }

    @Test
    void withoutAPublicKey_hs256VerifiesAsBefore() {
        JwtUtil u = hsOnly();
        String token = hs256(SECRET, "hs@example.com");
        assertTrue(u.isTokenValid(token));
        assertEquals("hs@example.com", u.extractEmail(token));
    }

    @Test
    void withoutAPublicKey_anRs256TokenIsRefused() {
        assertFalse(hsOnly().isTokenValid(rs256(fleetKeys, "rs@example.com")),
                "a cell not yet given JWT_PUBLIC_KEY must refuse RS256, never accept it unchecked");
    }

    @Test
    void withAPublicKey_bothAlgorithmsVerify() {
        JwtUtil u = dualVerify();
        String hs = hs256(SECRET, "hs@example.com");
        String rs = rs256(fleetKeys, "rs@example.com");
        assertTrue(u.isTokenValid(hs));
        assertTrue(u.isTokenValid(rs));
        assertEquals("hs@example.com", u.extractEmail(hs));
        assertEquals("rs@example.com", u.extractEmail(rs));
        assertEquals(List.of("CUSTOMER"), u.extractRoles(rs));
        assertEquals("+263771234567", u.extractPhoneNumber(rs));
    }

    @Test
    void anRs256TokenSignedByAnotherKey_isRefused() {
        assertFalse(dualVerify().isTokenValid(rs256(otherKeys, "forged@example.com")));
    }

    @Test
    void anHs256TokenSignedWithAnotherSecret_isRefused() {
        assertFalse(dualVerify().isTokenValid(hs256("another-secret-another-secret-another-1", "x@example.com")));
    }

    @Test
    void anUnsignedToken_isRefused_withOrWithoutAPublicKey() {
        String unsigned = Jwts.builder()
                .subject("none@example.com")
                .claim("roles", List.of("SUPER_ADMIN"))
                .issuer(JwtUtil.TOKEN_ISSUER)
                .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .compact();
        assertEquals("none", algOf(unsigned));
        assertFalse(hsOnly().isTokenValid(unsigned));
        assertFalse(dualVerify().isTokenValid(unsigned));
    }

    @Test
    void anRs256HeaderOverAnHmacSignature_isRefused() {
        // Algorithm confusion: an HS256-signed token whose header is rewritten to
        // RS256 is verified against the RSA key, which an HMAC signature never matches.
        String hs = hs256(SECRET, "confused@example.com");
        String rsHeader = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8));
        String confused = rsHeader + hs.substring(hs.indexOf('.'));
        assertFalse(dualVerify().isTokenValid(confused));
        assertFalse(hsOnly().isTokenValid(confused));
    }

    @Test
    void loyaltysOwnSessionTokens_stayHs256_evenWithAPublicKey() {
        JwtUtil u = dualVerify();
        String session = u.generateLoyaltySessionToken("+263771234567",
                LoyaltySessionIssuer.LOYALTY_SESSION_SCOPE, 60_000);
        assertEquals("HS256", algOf(session));
        assertTrue(u.isTokenValid(session));
        assertTrue(hsOnly().isTokenValid(session), "a cell without the public key still reads its own sessions");
    }
}

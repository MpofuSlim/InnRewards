package com.innbucks.loyaltyservice.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the fleet contract {@code fleet-contracts/jwt-verification.json} against
 * THIS service's copy of {@link JwtUtil}. The same file, byte for byte, is
 * committed in ticketing-system and InnRewards, and every copy of the session
 * token verifier runs it. See CLAUDE.md, "Copied code is pinned by a shared
 * contract".
 *
 * <p>Only {@link #verifier}, {@link #boot} and {@link #accepts} are specific to
 * this service; the rest of this class is the same in every copy of the runner.
 */
class JwtFleetContractTest {

    /** SHA-256 of the contract (CR bytes removed). Equal in every repo that holds the contract. */
    static final String CONTRACT_SHA256 = "4ca2b447ebaf3065f7789ab660ebf8712a93fef2d04da80a8d824e7081047a4c";
    private static final String CONTRACT = "jwt-verification.json";

    // ---- this service's copy -------------------------------------------------

    private static JwtUtil verifier(String secret, String publicKeyPem) {
        JwtUtil u = new JwtUtil();
        ReflectionTestUtils.setField(u, "secret", secret);
        ReflectionTestUtils.setField(u, "publicKeyPem", publicKeyPem == null ? "" : publicKeyPem);
        return u;
    }

    private static void boot(JwtUtil u) {
        u.initKeyMaterial();
    }

    private static boolean accepts(JwtUtil u, String token) {
        return u.isTokenValid(token);
    }

    // ---- the runner (identical in every copy) --------------------------------

    private static JsonNode contract;
    private static byte[] contractBytes;
    private static KeyPair fleetRsa;
    private static KeyPair otherRsa;
    private static KeyPair ec;
    private static String fleetPem;

    @BeforeAll
    static void load() throws Exception {
        Path file = locate(CONTRACT);
        contractBytes = Files.readAllBytes(file);
        contract = new ObjectMapper().readTree(contractBytes);
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        fleetRsa = rsa.generateKeyPair();
        otherRsa = rsa.generateKeyPair();
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(256);
        ec = ecGen.generateKeyPair();
        fleetPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(fleetRsa.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    @Test
    void theContractIsTheVersionThisRepoPinned() throws Exception {
        assertEquals("jwt-verification", contract.path("family").asText());
        assertEquals(CONTRACT_SHA256, sha256WithoutCr(contractBytes),
                "fleet-contracts/" + CONTRACT + " changed. Make every copy pass it, then record the new hash here"
                        + " AND in the other repo, with the same file (CLAUDE.md: 'Copied code is pinned by a shared contract').");
        Set<String> ids = new HashSet<>();
        for (JsonNode c : contract.path("cases")) assertTrue(ids.add(c.path("id").asText()), "duplicate case id");
        for (JsonNode c : contract.path("pemCases")) assertTrue(ids.add(c.path("id").asText()), "duplicate case id");
    }

    @TestFactory
    List<DynamicTest> cases() {
        return stream(contract.path("cases")).map(c -> DynamicTest.dynamicTest(c.path("id").asText(), () -> {
            JsonNode v = merged(contract.path("verifierDefaults"), c.path("verifier"));
            JwtUtil u = verifier(constant("fleetSecret"), "fleet-rsa".equals(text(v, "publicKey")) ? fleetPem : null);
            boot(u);
            String token = token(c.path("token"));
            String outcome;
            try {
                outcome = accepts(u, token) ? "accept" : "refuse";
            } catch (Exception e) {
                outcome = "error " + e.getClass().getName();
            }
            assertEquals(c.path("expect").asText(), outcome, c.path("id").asText());
        })).toList();
    }

    @TestFactory
    List<DynamicTest> pemCases() {
        return stream(contract.path("pemCases")).map(c -> DynamicTest.dynamicTest(c.path("id").asText(), () -> {
            JwtUtil u = verifier(constant("fleetSecret"), pemShape(c.path("shape").asText()));
            String outcome;
            try {
                boot(u);
                outcome = accepts(u, token(new ObjectMapper().createObjectNode()
                        .put("alg", "RS256").put("key", "fleet-rsa"))) ? "boots-and-verifies" : "boots-but-refuses";
            } catch (IllegalStateException e) {
                outcome = "boot-fails";
            } catch (Exception e) {
                outcome = "error " + e.getClass().getName();
            }
            assertEquals(c.path("expect").asText(), outcome, c.path("id").asText());
        })).toList();
    }

    private static String token(JsonNode spec) throws Exception {
        JsonNode t = merged(contract.path("tokenDefaults"), spec);
        if (t.has("raw")) return t.path("raw").asText();
        String token = build(t, constant("subject"));
        if ("payload".equals(text(t, "tamper"))) {
            String[] signed = token.split("\\.", -1);
            String[] other = build(t, "attacker@example.com").split("\\.", -1);
            token = signed[0] + "." + other[1] + "." + signed[2];
        }
        if ("noncanonical-last-char".equals(text(t, "signatureTail"))) {
            token = token.substring(0, token.length() - 1) + otherSpellingOfLastChar(token);
        }
        if (t.has("prepend")) token = t.path("prepend").asText() + token;
        if (t.has("append")) token = token + t.path("append").asText();
        return token;
    }

    /**
     * The last character of a base64url segment whose length is not a multiple
     * of 4 carries unused low bits; flipping the lowest gives a different
     * spelling of the same bytes.
     */
    private static char otherSpellingOfLastChar(String token) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        String signature = token.substring(token.lastIndexOf('.') + 1);
        if (signature.length() % 4 == 0) throw new IllegalArgumentException("this signature has no unused bits");
        int index = alphabet.indexOf(signature.charAt(signature.length() - 1));
        return alphabet.charAt(index ^ 1);
    }

    private static String build(JsonNode t, String subject) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
        JwtBuilder b = Jwts.builder().subject(subject);
        String iss = t.has("iss") ? text(t, "iss") : constant("issuer");
        String aud = t.has("aud") ? text(t, "aud") : constant("audience");
        if (iss != null) b.issuer(iss);
        if (aud != null) b.audience().add(aud).and();
        if (!t.path("iatSeconds").isNull()) b.issuedAt(Date.from(now.plusSeconds(t.path("iatSeconds").asLong())));
        if (!t.path("expSeconds").isNull()) b.expiration(Date.from(now.plusSeconds(t.path("expSeconds").asLong())));
        if (t.has("nbfSeconds")) b.notBefore(Date.from(now.plusSeconds(t.path("nbfSeconds").asLong())));
        if (t.has("padClaimChars")) b.claim("pad", "x".repeat(t.path("padClaimChars").asInt()));
        String alg = text(t, "alg");
        if ("none".equals(alg)) return b.compact();
        Key key = switch (String.valueOf(text(t, "key"))) {
            case "fleet-secret" -> Keys.hmacShaKeyFor(constant("fleetSecret").getBytes(StandardCharsets.UTF_8));
            case "other-secret" -> Keys.hmacShaKeyFor(constant("otherSecret").getBytes(StandardCharsets.UTF_8));
            case "fleet-rsa" -> fleetRsa.getPrivate();
            case "other-rsa" -> otherRsa.getPrivate();
            case "ec" -> ec.getPrivate();
            case "fleet-rsa-public-pem-as-hmac-secret" -> Keys.hmacShaKeyFor(fleetPem.getBytes(StandardCharsets.UTF_8));
            default -> throw new IllegalArgumentException("unknown key in the contract: " + text(t, "key"));
        };
        switch (alg) {
            case "HS256" -> b.signWith((javax.crypto.SecretKey) key, Jwts.SIG.HS256);
            case "RS256" -> b.signWith((java.security.PrivateKey) key, Jwts.SIG.RS256);
            case "RS384" -> b.signWith((java.security.PrivateKey) key, Jwts.SIG.RS384);
            case "RS512" -> b.signWith((java.security.PrivateKey) key, Jwts.SIG.RS512);
            case "PS256" -> b.signWith((java.security.PrivateKey) key, Jwts.SIG.PS256);
            case "ES256" -> b.signWith((java.security.PrivateKey) key, Jwts.SIG.ES256);
            default -> throw new IllegalArgumentException("unknown alg in the contract: " + alg);
        }
        return b.compact();
    }

    private static String pemShape(String shape) {
        String body = Base64.getEncoder().encodeToString(fleetRsa.getPublic().getEncoded());
        return switch (shape) {
            case "pem-lf" -> fleetPem;
            case "pem-crlf" -> fleetPem.replace("\n", "\r\n");
            case "escaped-lf" -> fleetPem.replace("\n", "\\n");
            case "escaped-crlf" -> fleetPem.replace("\n", "\\r\\n");
            case "armour-no-breaks" -> fleetPem.replace("\n", "");
            case "bare-base64" -> body;
            case "escaped-tab" -> fleetPem.replace("\n", "\\t");
            case "garbage" -> "not a key";
            default -> throw new IllegalArgumentException("unknown PEM shape in the contract: " + shape);
        };
    }

    private static String constant(String name) {
        return contract.path("constants").path(name).asText();
    }

    /** {@code overrides} on top of {@code defaults}; a null override is kept as an explicit null. */
    private static JsonNode merged(JsonNode defaults, JsonNode overrides) {
        com.fasterxml.jackson.databind.node.ObjectNode out = defaults.isObject()
                ? (com.fasterxml.jackson.databind.node.ObjectNode) defaults.deepCopy()
                : new ObjectMapper().createObjectNode();
        if (overrides != null && overrides.isObject()) out.setAll((com.fasterxml.jackson.databind.node.ObjectNode) overrides);
        return out;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    private static java.util.stream.Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    static String sha256WithoutCr(byte[] bytes) throws Exception {
        java.io.ByteArrayOutputStream lf = new java.io.ByteArrayOutputStream(bytes.length);
        for (byte b : bytes) if (b != '\r') lf.write(b);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(lf.toByteArray()));
    }

    /** The contract lives in {@code fleet-contracts/} at the repository root, above the module. */
    static Path locate(String name) {
        for (Path dir = Paths.get("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path p = dir.resolve("fleet-contracts").resolve(name);
            if (Files.isRegularFile(p)) return p;
        }
        throw new IllegalStateException("fleet-contracts/" + name + " not found above " + Paths.get("").toAbsolutePath());
    }
}

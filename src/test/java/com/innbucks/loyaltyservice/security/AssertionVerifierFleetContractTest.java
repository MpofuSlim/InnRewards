package com.innbucks.loyaltyservice.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the fleet contract {@code fleet-contracts/assertion-verifier.json}
 * against THIS repo's verifiers of a partner-signed assertion. The same file,
 * byte for byte, is committed in ticketing-system (where it runs against user-service's
 * {@code FederationAssertionVerifier} and {@code SupportPortalAssertionVerifier})
 * and InnRewards. See CLAUDE.md, "Copied code is
 * pinned by a shared contract".
 *
 * <p>Only {@link #COPIES} is specific to this repo; the rest of this class is
 * the same in every copy of the runner.
 */
class AssertionVerifierFleetContractTest {

    /** SHA-256 of the contract (CR bytes removed). Equal in every repo that holds the contract. */
    static final String CONTRACT_SHA256 = "42a46951a341619bf677dfd355e96054b0a5c2b705c7f294e2992e3e521e150a";
    private static final String CONTRACT = "assertion-verifier.json";

    // ---- this repo's copies --------------------------------------------------

    /** A verifier built for one profile: boot it, then verify; {@code refusal} is its opaque refusal. */
    interface Copy {
        void boot();

        void verify(String compact);
    }

    interface CopyFactory {
        Copy build(String currentPem, String previousPem, JsonNode profile);
    }

    private static final Map<String, CopyFactory> COPIES = Map.of(
            "registration", (current, previous, p) -> {
                RegistrationAssertionVerifier v = new RegistrationAssertionVerifier(current, previous,
                        p.path("issuer").asText(), p.path("audience").asText(), p.path("maxTtlSeconds").asLong());
                return new Copy() {
                    public void boot() { v.parseKeys(); }

                    public void verify(String compact) {
                        try {
                            v.verify(compact);
                        } catch (RegistrationAssertionVerifier.AssertionInvalidException e) {
                            throw new Refused();
                        }
                    }
                };
            });

    // ---- the runner (identical in every copy) --------------------------------

    /** Thrown by a {@link Copy} when the verifier refused with its own opaque exception. */
    static final class Refused extends RuntimeException {
    }

    private static JsonNode contract;
    private static byte[] contractBytes;
    private static final Map<String, KeyPair> RSA = new java.util.HashMap<>();
    private static KeyPair ec;

    @BeforeAll
    static void load() throws Exception {
        contractBytes = Files.readAllBytes(locate(CONTRACT));
        contract = new ObjectMapper().readTree(contractBytes);
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        for (String name : List.of("current-rsa", "previous-rsa", "other-rsa")) RSA.put(name, rsa.generateKeyPair());
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(256);
        ec = ecGen.generateKeyPair();
    }

    @Test
    void theContractIsTheVersionThisRepoPinned() throws Exception {
        assertEquals("assertion-verifier", contract.path("family").asText());
        assertEquals(CONTRACT_SHA256, sha256WithoutCr(contractBytes),
                "fleet-contracts/" + CONTRACT + " changed. Make every copy pass it, then record the new hash here"
                        + " AND in the other repo, with the same file (CLAUDE.md: 'Copied code is pinned by a shared contract').");
        Set<String> ids = new HashSet<>();
        for (JsonNode c : contract.path("cases")) assertTrue(ids.add(c.path("id").asText()), "duplicate case id");
        for (JsonNode c : contract.path("pemCases")) assertTrue(ids.add(c.path("id").asText()), "duplicate case id");
        for (String profile : COPIES.keySet()) {
            assertTrue(contract.path("profiles").has(profile), "no profile '" + profile + "' in the contract");
        }
    }

    @TestFactory
    Stream<DynamicNode> cases() {
        return COPIES.entrySet().stream().sorted(Map.Entry.comparingByKey()).map(copy -> {
            JsonNode profile = contract.path("profiles").path(copy.getKey());
            Stream<DynamicNode> tests = stream(contract.path("cases")).map(c -> DynamicTest.dynamicTest(c.path("id").asText(), () -> {
                JsonNode v = merged(contract.path("verifierDefaults"), c.path("verifier"));
                Copy verifier = copy.getValue().build(pem(text(v, "current")), pem(text(v, "previous")), profile);
                verifier.boot();
                String compact = token(c.path("token"), profile);
                assertEquals(c.path("expect").asText(), outcome(verifier, compact), copy.getKey() + " " + c.path("id").asText());
            }));
            Stream<DynamicNode> pems = stream(contract.path("pemCases")).map(c -> DynamicTest.dynamicTest(c.path("id").asText(), () -> {
                Copy verifier = copy.getValue().build(pemShape(c.path("shape").asText()), null, profile);
                String result;
                try {
                    verifier.boot();
                    String o = outcome(verifier, token(new ObjectMapper().createObjectNode(), profile));
                    result = "accept".equals(o) ? "boots-and-verifies" : "boots-but-" + o;
                } catch (IllegalStateException e) {
                    result = "boot-fails";
                }
                assertEquals(c.path("expect").asText(), result, copy.getKey() + " " + c.path("id").asText());
            }));
            return (DynamicNode) DynamicContainer.dynamicContainer(copy.getKey(), Stream.concat(tests, pems));
        });
    }

    private static String outcome(Copy verifier, String compact) {
        try {
            verifier.verify(compact);
            return "accept";
        } catch (Refused e) {
            return "refuse";
        } catch (Exception e) {
            return "error " + e.getClass().getName();
        }
    }

    private static String token(JsonNode spec, JsonNode profile) {
        JsonNode t = merged(contract.path("tokenDefaults"), spec);
        if (t.has("raw")) return t.path("raw").asText();
        String jti = UUID.randomUUID().toString();
        String token = build(t, profile, profile.path("subject").asText(), jti);
        if ("payload".equals(text(t, "tamper"))) {
            String[] signed = token.split("\\.", -1);
            String[] other = build(t, profile, "+263770000000", jti).split("\\.", -1);
            token = signed[0] + "." + other[1] + "." + signed[2];
        }
        return token;
    }

    private static String build(JsonNode t, JsonNode profile, String subject, String jti) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
        Set<String> omit = new HashSet<>();
        t.path("omit").forEach(o -> omit.add(o.asText()));
        long max = profile.path("maxTtlSeconds").asLong();
        String life = t.path("lifetimeSeconds").asText();
        long lifetime = "max".equals(life) ? max : "max+1".equals(life) ? max + 1 : t.path("lifetimeSeconds").asLong();
        Instant iat = now.plusSeconds(t.path("iatSeconds").asLong());
        JwtBuilder b = Jwts.builder();
        if (!omit.contains("sub")) b.subject(subject);
        if (!omit.contains("jti")) b.id(jti);
        if (!omit.contains("iss")) b.issuer(t.has("iss") ? text(t, "iss") : profile.path("issuer").asText());
        if (!omit.contains("aud")) b.audience().add(t.has("aud") ? text(t, "aud") : profile.path("audience").asText()).and();
        if (!omit.contains("iat")) b.issuedAt(Date.from(iat));
        if (!omit.contains("exp")) b.expiration(Date.from(iat.plusSeconds(lifetime)));
        if (t.has("nbfSeconds")) b.notBefore(Date.from(now.plusSeconds(t.path("nbfSeconds").asLong())));
        for (Iterator<Map.Entry<String, JsonNode>> it = profile.path("claims").fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> claim = it.next();
            b.claim(claim.getKey(), claim.getValue().asText());
        }
        String alg = text(t, "alg");
        if ("none".equals(alg)) return b.compact();
        String keyName = String.valueOf(text(t, "key"));
        Key key;
        if (RSA.containsKey(keyName)) {
            key = RSA.get(keyName).getPrivate();
        } else if ("ec".equals(keyName)) {
            key = ec.getPrivate();
        } else if ("current-rsa-public-pem-as-hmac-secret".equals(keyName)) {
            key = Keys.hmacShaKeyFor(pem("current-rsa").getBytes(StandardCharsets.UTF_8));
        } else {
            throw new IllegalArgumentException("unknown key in the contract: " + keyName);
        }
        switch (alg) {
            case "HS256" -> b.signWith((javax.crypto.SecretKey) key, Jwts.SIG.HS256);
            case "RS256" -> b.signWith((PrivateKey) key, Jwts.SIG.RS256);
            case "RS384" -> b.signWith((PrivateKey) key, Jwts.SIG.RS384);
            case "RS512" -> b.signWith((PrivateKey) key, Jwts.SIG.RS512);
            case "PS256" -> b.signWith((PrivateKey) key, Jwts.SIG.PS256);
            case "ES256" -> b.signWith((PrivateKey) key, Jwts.SIG.ES256);
            default -> throw new IllegalArgumentException("unknown alg in the contract: " + alg);
        }
        return b.compact();
    }

    /** The PEM of a named RSA key's public half; null for no key. */
    private static String pem(String keyName) {
        if (keyName == null) return null;
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(RSA.get(keyName).getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    private static String pemShape(String shape) {
        String pem = pem("current-rsa");
        return switch (shape) {
            case "pem-lf" -> pem;
            case "pem-crlf" -> pem.replace("\n", "\r\n");
            case "escaped-lf" -> pem.replace("\n", "\\n");
            case "escaped-crlf" -> pem.replace("\n", "\\r\\n");
            case "armour-no-breaks" -> pem.replace("\n", "");
            case "bare-base64" -> Base64.getEncoder().encodeToString(RSA.get("current-rsa").getPublic().getEncoded());
            case "escaped-tab" -> pem.replace("\n", "\\t");
            case "garbage" -> "not a key";
            default -> throw new IllegalArgumentException("unknown PEM shape in the contract: " + shape);
        };
    }

    /** {@code overrides} on top of {@code defaults}; a null override is kept as an explicit null. */
    private static JsonNode merged(JsonNode defaults, JsonNode overrides) {
        ObjectNode out = defaults.isObject() ? ((ObjectNode) defaults).deepCopy() : new ObjectMapper().createObjectNode();
        if (overrides != null && overrides.isObject()) out.setAll((ObjectNode) overrides);
        return out;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    private static Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    static String sha256WithoutCr(byte[] bytes) throws Exception {
        ByteArrayOutputStream lf = new ByteArrayOutputStream(bytes.length);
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

package com.innbucks.loyaltyservice.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the fleet contract {@code fleet-contracts/sms-text-sanitizer.json}
 * against THIS service's copy of {@link SmsTextSanitizer}. The same file, byte
 * for byte, is committed in ticketing-system and InnRewards, and every copy of
 * the sanitizer runs it (the alert-notifier's Python twin included). See
 * CLAUDE.md, "Copied code is pinned by a shared contract".
 */
class SmsTextSanitizerFleetContractTest {

    /** SHA-256 of the contract (CR bytes removed). Equal in every repo that holds the contract. */
    static final String CONTRACT_SHA256 = "14f01b4b7265ed8292655135a082cb7d782bb6f40313cd74a893785659a1644f";
    private static final String CONTRACT = "sms-text-sanitizer.json";

    private static JsonNode contract;
    private static byte[] contractBytes;

    @BeforeAll
    static void load() throws Exception {
        contractBytes = Files.readAllBytes(locate(CONTRACT));
        contract = new ObjectMapper().readTree(contractBytes);
    }

    @Test
    void theContractIsTheVersionThisRepoPinned() throws Exception {
        assertEquals("sms-text-sanitizer", contract.path("family").asText());
        assertEquals(CONTRACT_SHA256, sha256WithoutCr(contractBytes),
                "fleet-contracts/" + CONTRACT + " changed. Make every copy pass it, then record the new hash here"
                        + " AND in the other repo, with the same file (CLAUDE.md: 'Copied code is pinned by a shared contract').");
        Set<String> ids = new HashSet<>();
        for (JsonNode c : contract.path("cases")) assertTrue(ids.add(c.path("id").asText()), "duplicate case id");
    }

    @TestFactory
    Stream<DynamicTest> cases() {
        return StreamSupport.stream(contract.path("cases").spliterator(), false)
                .map(c -> DynamicTest.dynamicTest(c.path("id").asText(), () -> assertEquals(
                        c.path("expect").isNull() ? null : c.path("expect").asText(),
                        SmsTextSanitizer.toGsmSafe(c.path("input").isNull() ? null : c.path("input").asText()),
                        c.path("id").asText())));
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

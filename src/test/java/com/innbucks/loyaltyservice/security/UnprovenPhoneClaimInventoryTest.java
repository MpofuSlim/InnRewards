package com.innbucks.loyaltyservice.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-77: every main-source read of the token's RAW phone claim, listed, so a new
 * one cannot appear without someone deciding it is safe.
 *
 * <p>The raw claim is not proof the caller holds that phone: user-service puts
 * a phone on staff and business accounts that nobody proved. So a decision that
 * something is the caller's OWN — a wallet, a voucher, a QR, a {@code /me} list —
 * reads {@link CallerDetails#currentProvenPhone()}, which only a plain customer's
 * token answers. The raw {@link CallerDetails#currentUnprovenPhoneClaim()} is
 * allowed in exactly two kinds of place:
 * <ul>
 *   <li>a guard that REFUSES when the caller's phone matches (SELF_EARN,
 *       STAFF_RECIPIENT, SELF_CONFIRM): an unproven phone can only make it
 *       refuse more, and a staff member's typed phone is the one they would
 *       credit themselves on;</li>
 *   <li>stamping who issued or confirmed something (issuer columns).</li>
 * </ul>
 *
 * <p>A failure here means a file started (or stopped) reading the raw claim. If
 * the new read is an ownership decision, use {@code currentProvenPhone()}
 * instead. If it really is a refusing guard or a stamp, add it below with the
 * reason, in the same PR.
 */
class UnprovenPhoneClaimInventoryTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final String PKG = "com/innbucks/loyaltyservice/";

    /** File → number of raw-claim reads, each one a refusing guard or a stamp. */
    private static final Map<String, Integer> ALLOWED_RAW_READS = new TreeMap<>(Map.of(
            // SELF_EARN on a typed-phone earn: refuses when the caller's phone is the recipient's.
            PKG + "service/TransactionService.java", 1,
            // issuer_phone stamp on every voucher; STAFF_RECIPIENT on a staff-acting transfer.
            PKG + "service/VoucherService.java", 2,
            // issuer_phone stamp on the order; SELF_CONFIRM; who confirmed cash/card (stamp).
            PKG + "service/VoucherPurchaseService.java", 3,
            // created_by_phone stamp on a voucher list.
            PKG + "service/VoucherListService.java", 1));

    private static final Pattern RAW_READ = Pattern.compile("\\bcurrentUnprovenPhoneClaim\\s*\\(");
    /** The pre-FC-77 accessor. It read the raw claim under an innocent name. */
    private static final Pattern OLD_ACCESSOR = Pattern.compile("\\bcurrentPhoneNumber\\s*\\(");
    /** Reading the record component directly would bypass both accessors. */
    private static final Pattern COMPONENT_READ = Pattern.compile("\\.phoneClaim\\s*\\(\\s*\\)");

    @Test
    void theRawPhoneClaim_isReadOnlyWhereItCanOnlyRefuseOrStamp() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        for (Path file : javaSources()) {
            String rel = rel(file);
            if (rel.equals(PKG + "security/CallerDetails.java")) {
                continue; // defines it
            }
            int n = count(RAW_READ, read(file));
            if (n > 0) {
                found.put(rel, n);
            }
        }
        assertThat(found)
                .as("Raw phone-claim reads by file. An ownership check must use "
                        + "CallerDetails.currentProvenPhone(); a new refusing guard or stamp goes in "
                        + "ALLOWED_RAW_READS with its reason (FC-77).")
                .isEqualTo(ALLOWED_RAW_READS);
    }

    @Test
    void theOldAccessor_isGone_andNobodyReadsTheClaimAroundTheAccessors() throws IOException {
        for (Path file : javaSources()) {
            String rel = rel(file);
            String src = read(file);
            assertThat(count(OLD_ACCESSOR, src))
                    .as(rel + " calls currentPhoneNumber(), which no longer exists; pick "
                            + "currentProvenPhone() (ownership) or currentUnprovenPhoneClaim() (FC-77)")
                    .isZero();
            if (!rel.equals(PKG + "security/CallerDetails.java")) {
                assertThat(count(COMPONENT_READ, src))
                        .as(rel + " reads CallerDetails.phoneClaim() directly; use an accessor (FC-77)")
                        .isZero();
            }
        }
    }

    @Test
    void onlyTheJwtFilterReadsThePhoneOffTheToken() throws IOException {
        // Anything else reading the claim from the token itself would skip
        // CallerDetails, and with it the proven/unproven split.
        for (Path file : javaSources()) {
            String rel = rel(file);
            if (rel.equals(PKG + "security/JwtFilter.java") || rel.equals(PKG + "security/JwtUtil.java")) {
                continue;
            }
            assertThat(read(file)).as(rel).doesNotContain("extractPhoneNumber(");
        }
    }

    private static Iterable<Path> javaSources() throws IOException {
        assertThat(MAIN).as("run from the module root").isDirectory();
        try (Stream<Path> walk = Files.walk(MAIN)) {
            return walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static String rel(Path file) {
        return MAIN.relativize(file).toString().replace('\\', '/');
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file);
    }

    private static int count(Pattern p, String s) {
        Matcher m = p.matcher(s);
        int n = 0;
        while (m.find()) n++;
        return n;
    }
}

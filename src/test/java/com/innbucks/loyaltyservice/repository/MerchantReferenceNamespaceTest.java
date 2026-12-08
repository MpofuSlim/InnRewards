package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.TransactionType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The merchant's reference namespace is exactly what {@code
 * uq_txn_merchant_reference} covers (FC-78). Every idempotency pre-check and
 * replay reads through {@link LoyaltyTransactionRepository#findMerchantReference},
 * so if its type filter and the index's predicate drifted apart, a pre-check
 * would either miss a row the index then refuses (a 409 dressed as a race), or
 * count a row the index ignores — a transfer note blocking a till's earn again.
 */
class MerchantReferenceNamespaceTest {

    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

    private static final Pattern INDEX = Pattern.compile(
            "CREATE\\s+UNIQUE\\s+INDEX\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?uq_txn_merchant_reference\\b(.*?);",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern NOT_IN = Pattern.compile(
            "type\\s+NOT\\s+IN\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);

    private static final Pattern QUOTED = Pattern.compile("'([A-Z_]+)'");

    private static final Pattern VERSION = Pattern.compile("^V(\\d+)__.*\\.sql$");

    @Test
    void theFilteredTypesAreExactlyTheTypesTheNewestIndexLeavesOut() throws IOException {
        Path newest;
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            newest = files
                    .filter(p -> VERSION.matcher(p.getFileName().toString()).matches())
                    .filter(p -> INDEX.matcher(read(p)).find())
                    .max(Comparator.comparingInt(MerchantReferenceNamespaceTest::version))
                    .orElseThrow(() -> new AssertionError("no migration defines uq_txn_merchant_reference"));
        }
        Matcher index = INDEX.matcher(read(newest));
        index.find();
        Matcher notIn = NOT_IN.matcher(index.group(1));
        assertThat(notIn.find())
                .as("%s: the newest uq_txn_merchant_reference has no 'type NOT IN (...)'", newest.getFileName())
                .isTrue();
        List<String> leftOut = QUOTED.matcher(notIn.group(1)).results().map(r -> r.group(1)).toList();

        assertThat(LoyaltyTransactionRepository.OUTSIDE_MERCHANT_REFERENCES)
                .as("%s defines the newest uq_txn_merchant_reference. findMerchantReference must "
                        + "leave out exactly the types the index leaves out.", newest.getFileName())
                .map(Enum::name)
                .containsExactlyInAnyOrderElementsOf(leftOut);
        assertThat(LoyaltyTransactionRepository.OUTSIDE_MERCHANT_REFERENCES)
                .containsExactlyInAnyOrder(TransactionType.TRANSFER, TransactionType.ADJUSTMENT);
    }

    @Test
    void findMerchantReference_asksForTheMerchantsNamespaceOnly_neverAnyType() {
        LoyaltyTransactionRepository repo = mock(LoyaltyTransactionRepository.class, CALLS_REAL_METHODS);
        UUID merchant = UUID.randomUUID();
        LoyaltyTransaction row = new LoyaltyTransaction();
        when(repo.findFirstByMerchantIdAndReferenceAndTypeNotIn(eq(merchant), eq("TILL-1-0043"),
                eq(LoyaltyTransactionRepository.OUTSIDE_MERCHANT_REFERENCES))).thenReturn(Optional.of(row));

        assertThat(repo.findMerchantReference(merchant, "TILL-1-0043")).containsSame(row);
        verify(repo, never()).findFirstByMerchantIdAndReference(any(), anyString());
    }

    @Test
    void theFilteredSetCannotBeChangedAtRuntime() {
        assertThat(LoyaltyTransactionRepository.OUTSIDE_MERCHANT_REFERENCES).isUnmodifiable();
    }

    private static int version(Path p) {
        Matcher m = VERSION.matcher(p.getFileName().toString());
        m.matches();
        return Integer.parseInt(m.group(1));
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new AssertionError("could not read " + p, e);
        }
    }
}

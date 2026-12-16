package com.innbucks.loyaltyservice.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Main code builds {@link CallerDetails} through the canonical constructor,
 * which says whether the token proved its phone (2026-12-16, the bot-abuse
 * review).
 *
 * <p>The two shorter constructors exist for tests and count the phone as
 * PROVEN. A main-code caller using one would turn a staff or business token's
 * typed phone into proof of ownership, the FC-77 hole again, with nothing to
 * show for it. So every {@code new CallerDetails(...)} under {@code src/main}
 * must pass all six arguments.
 */
class CallerDetailsConstructionTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final String NEW = "new CallerDetails(";

    @Test
    void mainCode_alwaysSaysWhetherThePhoneWasProven() throws IOException {
        assertThat(MAIN).as("run from the module root").isDirectory();
        List<String> offenders = new ArrayList<>();
        int calls = 0;
        try (Stream<Path> walk = Files.walk(MAIN)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String src = Files.readString(file);
                for (int at = src.indexOf(NEW); at >= 0; at = src.indexOf(NEW, at + 1)) {
                    calls++;
                    int args = topLevelArguments(src, at + NEW.length());
                    if (args != 6) {
                        offenders.add(MAIN.relativize(file) + " passes " + args + " argument(s)");
                    }
                }
            }
        }
        assertThat(calls).as("the JwtFilter and the staging test surface build one").isGreaterThanOrEqualTo(2);
        assertThat(offenders)
                .as("Main code must build CallerDetails with phoneProven stated; the shorter "
                        + "constructors are for tests and treat any phone as proven")
                .isEmpty();
    }

    @Test
    void theTestConstructors_countThePhoneAsProven_andTheCanonicalOneDoesWhatItIsTold() {
        UUID id = UUID.randomUUID();
        assertThat(new CallerDetails(null, null, "+263771234567", id).phoneProven()).isTrue();
        assertThat(new CallerDetails(null, null, "+263771234567", id, null).phoneProven()).isTrue();
        assertThat(new CallerDetails(null, null, "+263771234567", id, null, false).phoneProven()).isFalse();
    }

    /** Arguments of the call whose list starts at {@code from} (just after its "("). */
    private static int topLevelArguments(String src, int from) {
        int depth = 0;
        int commas = 0;
        boolean any = false;
        boolean inString = false;
        boolean inChar = false;
        for (int i = from; i < src.length(); i++) {
            char c = src.charAt(i);
            if (inString || inChar) {
                if (c == '\\') {
                    i++;
                } else if ((inString && c == '"') || (inChar && c == '\'')) {
                    inString = false;
                    inChar = false;
                }
                continue;
            }
            switch (c) {
                case '"' -> { inString = true; any = true; }
                case '\'' -> { inChar = true; any = true; }
                case '(', '{', '[' -> { depth++; any = true; }
                case ')', '}', ']' -> {
                    if (depth == 0) {
                        return any ? commas + 1 : 0;
                    }
                    depth--;
                }
                case ',' -> {
                    if (depth == 0) {
                        commas++;
                    }
                }
                default -> {
                    if (!Character.isWhitespace(c)) {
                        any = true;
                    }
                }
            }
        }
        throw new IllegalStateException("unterminated call at " + from);
    }
}

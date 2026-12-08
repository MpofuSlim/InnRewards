package com.innbucks.loyaltyservice.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No log statement in the service prints a raw request path or query (FC-79):
 * {@code /vouchers/codes/{code}/viewed}, the voucher detail by code and the
 * report's {@code ?q=} carry a spendable voucher code. A log call that names
 * {@code getRequestURI()} or {@code getQueryString()} must pass it through
 * {@link RequestPaths#forLog}. Reads the main sources, so a new log line is
 * caught the commit it is written.
 */
class RequestPathLoggingGuardTest {

    private static final Pattern LOG_CALL = Pattern.compile(
            "\\blog\\.(trace|debug|info|warn|error)\\((.*?)\\);", Pattern.DOTALL);

    private static final Pattern MASKED = Pattern.compile(
            "RequestPaths\\.forLog\\(\\s*request\\.get(RequestURI|QueryString)\\(\\)\\s*\\)");

    @Test
    void noLogCallPrintsARawRequestPath() throws IOException {
        List<String> offenders = new ArrayList<>();
        Path main = Path.of("src/main/java");
        try (Stream<Path> files = Files.walk(main)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                Matcher call = LOG_CALL.matcher(source);
                while (call.find()) {
                    String args = MASKED.matcher(call.group(2)).replaceAll("");
                    if (args.contains("getRequestURI()") || args.contains("getQueryString()")) {
                        offenders.add(main.relativize(file) + ": log." + call.group(1) + "(" + call.group(2) + ")");
                    }
                }
            }
        }
        assertThat(offenders).as("log calls printing a raw request path; use RequestPaths.forLog").isEmpty();
    }
}

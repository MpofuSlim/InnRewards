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
 * Every {@code BigDecimal.setScale} in main code names its rounding mode
 * (2026-12-17, Qodana). {@code setScale(n)} with none throws
 * {@code ArithmeticException} at run time the first time a value needs
 * rounding: on a money or points path, that is a 500 at the till. Name the mode
 * the money code around it uses ({@code HALF_UP}), or {@code UNNECESSARY} where
 * the value is exact and an inexact one must fail loudly.
 */
class SetScaleRoundingModeTest {

    /** {@code setScale(} followed by ONE argument and the closing parenthesis. */
    private static final Pattern NO_ROUNDING_MODE = Pattern.compile("\\.setScale\\(\\s*[^,()]+\\)");

    @Test
    void noSetScaleInMainCode_leavesItsRoundingModeOut() throws IOException {
        Path main = Path.of("src/main/java");
        assertThat(main).isDirectory();
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(main)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    Matcher m = NO_ROUNDING_MODE.matcher(lines.get(i));
                    if (m.find()) {
                        offenders.add(main.relativize(file) + ":" + (i + 1) + ": " + lines.get(i).strip());
                    }
                }
            }
        }
        assertThat(offenders).as("setScale without a rounding mode").isEmpty();
    }
}

package com.innbucks.loyaltyservice.service;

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
 * FC-78, V74: every transaction row records what kind of token wrote it
 * ({@code posted_by_staff}), and only from the verified token. FC-91, V75: so
 * does every voucher use ({@code voucher_redemptions}), with who made it and at
 * which shop.
 *
 * <p>A shopless till replays a burn only when a business or staff token wrote
 * it. A writer that forgot the marker would leave its rows NULL (they would
 * keep the old rule, so no customer gains anything, but the till's retry under
 * a rotated key would 409 again); a writer that set it from anything but the
 * token would let the caller choose it. So: as many stamps as rows built, in
 * every file that builds one, and every stamp is
 * {@code CallerDetails.currentPosterIsStaff()}.
 */
class PostedByStaffWriterSitesTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Pattern NEW_ROW = Pattern.compile("new\\s+(LoyaltyTransaction|VoucherRedemption)\\s*\\(");
    /** The REJECTED-use writer copies what the event read from the token when it was published. */
    private static final Path REJECTED_WRITER =
            MAIN.resolve("com/innbucks/loyaltyservice/integration/VoucherRedemptionAuditWriter.java");
    private static final Pattern STAMP = Pattern.compile("\\.setPostedByStaff\\(([^;]*)\\);");
    private static final Pattern FROM_TOKEN = Pattern.compile(
            "(com\\.innbucks\\.loyaltyservice\\.security\\.)?CallerDetails\\.currentPosterIsStaff\\(\\)");

    @Test
    void everyRowBuilt_isStampedFromTheToken_andNothingElseSetsTheMarker() throws IOException {
        List<String> problems = new ArrayList<>();
        int rows = 0;
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(file);
                int built = count(NEW_ROW.matcher(src));
                rows += built;
                int stamped = 0;
                Matcher m = STAMP.matcher(src);
                while (m.find()) {
                    stamped++;
                    boolean fromEvent = file.equals(REJECTED_WRITER) && m.group(1).trim().equals("e.postedByStaff()");
                    if (!FROM_TOKEN.matcher(m.group(1).trim()).matches() && !fromEvent) {
                        problems.add(file + " sets posted_by_staff from " + m.group(1).trim());
                    }
                }
                if (stamped != built) {
                    problems.add(file + " builds " + built + " row(s) and stamps " + stamped);
                }
            }
        }
        // The scan found the writers: transfer x2, burn, earn, reversal and
        // adjustment rows; a successful voucher use and a refused one.
        assertThat(rows).isGreaterThanOrEqualTo(8);
        assertThat(problems).isEmpty();
    }

    @Test
    void aRefusedVoucherUse_isAttributedFromTheToken_whenTheRefusalIsPublished() throws IOException {
        String service = Files.readString(MAIN.resolve("com/innbucks/loyaltyservice/service/VoucherService.java"));
        int at = service.indexOf("new com.innbucks.loyaltyservice.integration.VoucherRedemptionRejectedEvent(");
        assertThat(at).isPositive();
        String publish = service.substring(at, service.indexOf(";", at));
        assertThat(publish).contains("CallerDetails.currentUserId()", "CallerDetails.currentShopId()",
                "CallerDetails.currentPosterIsStaff()");
        String writer = Files.readString(REJECTED_WRITER);
        assertThat(writer).contains("r.setRedeemedBy(e.redeemedBy());", "r.setShopId(e.shopId());",
                "r.setPostedByStaff(e.postedByStaff());");
    }

    @Test
    void aSuccessfulVoucherUse_takesWhoAndWhereFromTheTokenToo() throws IOException {
        String service = Files.readString(MAIN.resolve("com/innbucks/loyaltyservice/service/VoucherService.java"));
        assertThat(service).contains("r.setRedeemedBy(CallerDetails.currentUserId());",
                "r.setShopId(CallerDetails.currentShopId());");
    }

    @Test
    void noNativeInsert_bypassesTheEntity() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            assertThat(files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try {
                    String src = Files.readString(p).toLowerCase();
                    return src.contains("insert into loyalty_transactions") || src.contains("insert into voucher_redemptions");
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }).toList()).isEmpty();
        }
    }

    private static int count(Matcher m) {
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }
}

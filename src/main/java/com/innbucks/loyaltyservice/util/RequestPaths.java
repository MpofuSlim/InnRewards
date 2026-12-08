package com.innbucks.loyaltyservice.util;

import java.util.regex.Pattern;

/**
 * A request's path and query as they may appear in a log line, a Sentry
 * breadcrumb or a trace span: every voucher code taken out (FC-79).
 *
 * <p>A voucher code is a bearer credential (whoever holds it can spend it), and
 * two endpoints carry one in the PATH: {@code POST /loyalty/vouchers/codes/{code}/viewed},
 * which the customer's app calls every time it shows a voucher, and
 * {@code GET /loyalty/reports/vouchers/detail/{idOrCode}}. The voucher report's
 * search box ({@code ?q=}) takes a code too. The access log printed all three
 * whole, and the log reaches stdout, the log store and Sentry's breadcrumbs.
 *
 * <p>Every place that writes the request path somewhere other than the
 * response goes through here: {@code HttpAccessLogFilter}, {@code JwtFilter},
 * {@code TenantContext} and the {@code http.url} tag of the server span
 * ({@code TracingConfig}). A new one must too. Never log a voucher code: log
 * the voucher id.
 */
public final class RequestPaths {

    /** What a code is replaced with: the fleet's mask (ticketing's {@code RequestPaths.forLog}). */
    public static final String MASK = "****";

    /** {@code .../vouchers/codes/<code>...}: the segment is always a code. */
    private static final Pattern CODE_SEGMENT = Pattern.compile("(/vouchers/codes/)[^/?#;]+");

    /** {@code .../reports/vouchers/detail/<id or code>...}: a code unless it is a UUID. */
    private static final Pattern DETAIL_SEGMENT = Pattern.compile("(/reports/vouchers/detail/)([^/?#;]+)");

    private static final Pattern UUID_SHAPE = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /**
     * Personal data in a query string, masked since before FC-79. Matched
     * anywhere in a parameter name (so {@code assigneePhone=} is caught by
     * {@code phone}), exactly as the access log always did.
     */
    private static final Pattern PERSONAL_PARAM = Pattern.compile(
            "(?i)(msisdn|phoneNumber|phone|identifier|nationalId|national_id|pin|password|otp|token)=[^&]*");

    /**
     * Parameters that can carry a voucher code: the report search box
     * ({@code q}) and a plain {@code code}. Matched as the WHOLE parameter name,
     * so {@code tenantCode} or {@code outletCode} stay readable.
     */
    private static final Pattern CODE_PARAM = Pattern.compile("(?i)(^|&)(q|code|voucherCode)=[^&]*");

    private RequestPaths() {
    }

    /** The path with every voucher code replaced by {@link #MASK}. Null stays null. */
    public static String forLog(String path) {
        if (path == null || path.isEmpty()) {
            return path;
        }
        String masked = CODE_SEGMENT.matcher(path).replaceAll("$1" + MASK);
        var detail = DETAIL_SEGMENT.matcher(masked);
        StringBuilder out = new StringBuilder();
        while (detail.find()) {
            String segment = detail.group(2);
            String replacement = UUID_SHAPE.matcher(segment).matches() ? segment : MASK;
            detail.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(detail.group(1) + replacement));
        }
        detail.appendTail(out);
        return out.toString();
    }

    /** The query string with personal data and any voucher code masked as {@code name=***}. */
    public static String queryForLog(String query) {
        if (query == null || query.isEmpty()) {
            return query;
        }
        String masked = PERSONAL_PARAM.matcher(query).replaceAll("$1=***");
        return CODE_PARAM.matcher(masked).replaceAll("$1$2=***");
    }

    /** {@code path?query}, both masked; just the path when there is no query. */
    public static String forLog(String path, String query) {
        String safePath = forLog(path);
        return query == null ? safePath : safePath + "?" + queryForLog(query);
    }
}

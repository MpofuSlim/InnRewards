package com.innbucks.loyaltyservice.util;

import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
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

    private static final Pattern UUID_SHAPE = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /**
     * Personal data in a query string, masked since before FC-79: a parameter
     * whose name ENDS with one of these, in any case (so {@code assigneePhone=}
     * is caught by {@code phone}), exactly as the access log always did.
     */
    private static final List<String> PERSONAL_PARAM_ENDINGS = List.of(
            "msisdn", "phonenumber", "phone", "identifier", "nationalid", "national_id", "pin", "password",
            "otp", "token");

    /**
     * Parameters that can carry a voucher code: the report search box
     * ({@code q}) and a plain {@code code}. Matched as the WHOLE parameter name,
     * so {@code tenantCode} or {@code outletCode} stay readable.
     */
    private static final List<String> CODE_PARAMS = List.of("q", "code", "voucherCode");

    private RequestPaths() {
    }

    /**
     * The path with every voucher code replaced by {@link #MASK}. Null stays null.
     *
     * <p>Segments are recognised by their DECODED text (FC-81), the way Spring
     * matches the request, so {@code /loyalty/vouchers/%63odes/<code>} is masked
     * like {@code /loyalty/vouchers/codes/<code>}; what is printed stays the raw
     * path, segment for segment.
     */
    public static String forLog(String path) {
        if (path == null || path.isEmpty()) {
            return path;
        }
        String[] raw = path.split("/", -1);
        String[] decoded = new String[raw.length];
        for (int i = 0; i < raw.length; i++) {
            decoded[i] = decodedSegment(raw[i]);
        }
        StringBuilder out = new StringBuilder(path.length());
        for (int i = 0; i < raw.length; i++) {
            if (i > 0) {
                out.append('/');
            }
            out.append(isCodeSegment(decoded, i) ? MASK : raw[i]);
        }
        return out.toString();
    }

    /** {@code .../vouchers/codes/<code>}: always a code; {@code .../reports/vouchers/detail/<x>}: unless a UUID. */
    private static boolean isCodeSegment(String[] decoded, int i) {
        if (decoded[i].isEmpty()) {
            return false;
        }
        if (i >= 2 && decoded[i - 2].equals("vouchers") && decoded[i - 1].equals("codes")) {
            return true;
        }
        return i >= 3 && decoded[i - 3].equals("reports") && decoded[i - 2].equals("vouchers")
                && decoded[i - 1].equals("detail") && !UUID_SHAPE.matcher(decoded[i]).matches();
    }

    /** A segment as Spring matches it: matrix parameters dropped, percent-decoded. */
    private static String decodedSegment(String segment) {
        int semicolon = segment.indexOf(';');
        String bare = semicolon >= 0 ? segment.substring(0, semicolon) : segment;
        return decode(bare);
    }

    private static String decode(String s) {
        if (s.indexOf('%') < 0) {
            return s;
        }
        try {
            return UriUtils.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return s;
        }
    }

    /**
     * The query string with personal data and any voucher code masked as
     * {@code name=***}. Parameter names are compared DECODED (FC-81), so
     * {@code %71=<code>} is the {@code q} it is to Spring.
     */
    public static String queryForLog(String query) {
        if (query == null || query.isEmpty()) {
            return query;
        }
        String[] pairs = query.split("&", -1);
        StringBuilder out = new StringBuilder(query.length());
        for (int i = 0; i < pairs.length; i++) {
            if (i > 0) {
                out.append('&');
            }
            String pair = pairs[i];
            int eq = pair.indexOf('=');
            if (eq < 0) {
                out.append(pair);
                continue;
            }
            String rawName = pair.substring(0, eq);
            String name = decode(rawName.replace('+', ' '));
            out.append(masksValue(name) ? rawName + "=***" : pair);
        }
        return out.toString();
    }

    private static boolean masksValue(String name) {
        for (String codeParam : CODE_PARAMS) {
            if (name.equalsIgnoreCase(codeParam)) {
                return true;
            }
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ending : PERSONAL_PARAM_ENDINGS) {
            if (lower.endsWith(ending)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The request's path as Spring matches it (FC-81): within the application,
     * percent-decoded, matrix parameters removed, repeated slashes collapsed.
     * Spring Security and Spring MVC both decide on this form, so a filter that
     * decides on a path must too: compared with {@code getRequestURI()} (raw),
     * {@code /loyalty/%70ublic/...} slipped past the public-surface gate while
     * Spring Security matched it as {@code /loyalty/public/...}.
     */
    public static String applicationPath(jakarta.servlet.http.HttpServletRequest request) {
        String path = org.springframework.web.util.UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return path == null ? "" : path;
    }

    /** {@code path?query}, both masked; just the path when there is no query. */
    public static String forLog(String path, String query) {
        String safePath = forLog(path);
        return query == null ? safePath : safePath + "?" + queryForLog(query);
    }
}

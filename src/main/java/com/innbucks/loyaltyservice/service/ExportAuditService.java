package com.innbucks.loyaltyservice.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.loyaltyservice.dto.ExportAuditDtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.dto.VoucherReportFilters;
import com.innbucks.loyaltyservice.entity.ExportAuditRecord;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.ExportAuditRepository;
import com.innbucks.loyaltyservice.repository.ExportAuditSearch;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.IpLiterals;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who exported what (V87, "Every export is on the record" in CLAUDE.md). Every
 * attempt at one of the three CSV exports becomes ONE {@code export_audit} row,
 * written when the attempt ends: the outcome and the row count are only known
 * then, and a single row needs no second "completion" row and no update of an
 * append-only table.
 *
 * <p><b>The write never touches the export.</b> It runs after the CSV's last
 * byte has been flushed to the client (or after a refusal was decided, before
 * its error is rendered), in its own short {@code REQUIRES_NEW} transaction, so
 * no connection is held while a client downloads. A write that fails is a WARN
 * and {@code loyalty.export.audit_write_failed}; it never throws into the
 * response. So a dead audit table costs the record, never the file.
 *
 * <p><b>What a row never holds:</b> a token, a whole customer phone (the
 * {@code phone} and free-text {@code q} filters are stored as their last four
 * behind asterisks, and a phone-shaped token subject the same way), a voucher
 * code. The client address is nginx's {@code X-Real-IP}, parsed as a literal and
 * never resolved ({@link IpLiterals}).
 *
 * <p>Counted on {@code loyalty.export.audited{kind, outcome}} (rows written)
 * and {@code loyalty.export.audit_write_failed} (rows lost), every series
 * registered at 0. Their sum is every export attempt that reached a controller.
 */
@Service
public class ExportAuditService {

    private static final Logger log = LoggerFactory.getLogger(ExportAuditService.class);

    public static final String KIND_TRANSACTIONS = "transactions";
    public static final String KIND_VOUCHERS = "vouchers";
    public static final String KIND_VOUCHERS_OPERATOR = "vouchers_operator";
    public static final List<String> KINDS = List.of(KIND_TRANSACTIONS, KIND_VOUCHERS, KIND_VOUCHERS_OPERATOR);

    public static final String COMPLETED = "completed";
    public static final String TRUNCATED = "truncated";
    /** An error after the first byte (the client's file is cut short), or a server error before it. */
    public static final String FAILED = "failed";
    /** Refused before the first byte for a reason of the request: a scope the caller does not own, a bad range. */
    public static final String REFUSED = "refused";
    /** {@code 429 EXPORT_BUSY}. */
    public static final String REFUSED_BUSY = "refused_busy";
    /** {@code 503 FEATURE_PAUSED}: the exports off-switch is pulled. */
    public static final String PAUSED = "paused";
    public static final List<String> OUTCOMES = List.of(COMPLETED, TRUNCATED, FAILED, REFUSED, REFUSED_BUSY, PAUSED);

    public static final String METRIC_AUDITED = "loyalty.export.audited";
    public static final String METRIC_WRITE_FAILED = "loyalty.export.audit_write_failed";
    public static final String METRIC_REFUSAL_SKIPPED = "loyalty.export.audit_refusal_skipped";
    /** The refusal outcomes, whose rows are budgeted per caller (a refusal costs the caller nothing). */
    public static final List<String> REFUSALS = List.of(REFUSED, REFUSED_BUSY, PAUSED);
    static final String REFUSAL_KEY_PREFIX = "loyalty:export:audit:refusal:";

    /** The most rows one read returns. */
    public static final int MAX_PAGE_SIZE = 100;
    static final int DEFAULT_PAGE_SIZE = 20;

    /** A string filter is stored at most this long (a free-text one masked first). */
    static final int MAX_FILTER_TEXT = 64;
    static final int MAX_FILTERS_JSON = 2000;
    static final int MAX_SUBJECT = 200;

    private final ExportAuditRepository records;
    private final ObjectMapper json;
    private final TransactionTemplate writeTx;
    private final MeterRegistry meters;
    private final Map<String, Counter> audited = new ConcurrentHashMap<>();
    private final Counter writeFailed;
    private final Map<String, Counter> refusalSkipped = new ConcurrentHashMap<>();

    // The per-caller refusal budget (Redis). Setter-injected: a service built by
    // hand records every refusal.
    private FixedWindowCounter refusalCounter;
    private int refusalsPerHour;

    /**
     * Refusal rows one caller writes per hour. A refused export costs the caller
     * nothing, so without a budget a script holding an export role could write a
     * row per request at the gateway's rate (50 a second, millions a day) while
     * one export runs or the switch is pulled. Completed, truncated and failed
     * exports are always recorded: each one is a file someone took. 0 = no
     * budget; Redis unavailable = recorded.
     */
    @Autowired(required = false)
    public void setRefusalBudget(FixedWindowCounter refusalCounter,
                                 @org.springframework.beans.factory.annotation.Value(
                                         "${loyalty.export-audit.refusals-per-hour:60}") int refusalsPerHour) {
        this.refusalCounter = refusalCounter;
        this.refusalsPerHour = Math.max(0, refusalsPerHour);
    }

    @Autowired
    public ExportAuditService(ExportAuditRepository records, ObjectMapper json,
                              PlatformTransactionManager transactionManager,
                              ObjectProvider<MeterRegistry> meters) {
        this(records, json, transactionManager, meters.getIfAvailable());
    }

    /** For hand wiring in tests: a null transaction manager writes with no transaction of its own. */
    public ExportAuditService(ExportAuditRepository records, ObjectMapper json,
                              PlatformTransactionManager transactionManager, MeterRegistry meters) {
        this.records = records;
        this.json = json == null ? new ObjectMapper() : json;
        if (transactionManager != null) {
            TransactionTemplate t = new TransactionTemplate(transactionManager);
            t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            t.setTimeout(5);
            this.writeTx = t;
        } else {
            this.writeTx = null;
        }
        this.meters = meters;
        if (meters != null) {
            for (String kind : KINDS) {
                for (String outcome : OUTCOMES) {
                    audited(kind, outcome);
                }
            }
            for (String outcome : REFUSALS) {
                skipped(outcome);
            }
            this.writeFailed = Counter.builder(METRIC_WRITE_FAILED)
                    .description("Export audit rows that could not be written (the export itself went on)")
                    .register(meters);
        } else {
            this.writeFailed = null;
        }
    }

    /** Records nothing: for a controller built by hand in a unit test. */
    public static ExportAuditService off() {
        return new ExportAuditService(null, null, null, (MeterRegistry) null);
    }

    // ------------------------------------------------------------------ attempts

    /**
     * Starts one attempt: the time, the caller (from the verified token, never a
     * request field) and the client address are taken now. Nothing is written
     * until {@link Attempt#close()}.
     */
    public Attempt begin(String kind, Map<String, Object> filters) {
        return new Attempt(kind, filters);
    }

    /** One export attempt. Ended exactly once by {@link #close()}; closing twice writes once. */
    public final class Attempt implements AutoCloseable {
        private final String kind;
        private final Map<String, Object> filters;
        private final Instant startedAt = now();
        private final String callerKind = callerKind();
        private final UUID callerUserId = CallerDetails.currentUserId();
        private final String callerSubject = callerSubject();
        private final String clientIp = clientIp();
        private String scopeLevel;
        private UUID tenantId;
        private UUID merchantId;
        private UUID shopId;
        private String outcome;
        private long rows;
        private boolean closed;

        private Attempt(String kind, Map<String, Object> filters) {
            this.kind = kind;
            this.filters = filters;
        }

        /** The scope the export covers, once the controller knows it. */
        public void scope(String level, UUID tenantId, UUID merchantId, UUID shopId) {
            this.scopeLevel = level;
            this.tenantId = tenantId;
            this.merchantId = merchantId;
            this.shopId = shopId;
        }

        /** Every row asked for was written ({@code truncated}: it stopped at the row cap). */
        public void completed(long rowsWritten, boolean truncated) {
            outcome = truncated ? TRUNCATED : COMPLETED;
            rows = rowsWritten;
        }

        /** The export failed after its first byte; {@code rowsWritten} reached the client before it. */
        public void failed(long rowsWritten) {
            outcome = FAILED;
            rows = rowsWritten;
        }

        /**
         * The attempt ended with {@code e}. An outcome already set (a failure
         * after the first byte) stands; otherwise nothing was written and the
         * exception says why.
         */
        public void thrown(Throwable e) {
            if (outcome != null) {
                return;
            }
            rows = 0;
            outcome = classify(e);
        }

        String outcome() {
            return outcome;
        }

        /** Writes the row. Never throws. */
        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (outcome == null) {
                // The body returned without saying how it ended: nothing should do
                // that, so it is recorded as a failure rather than lost.
                outcome = FAILED;
            }
            record(this);
        }
    }

    /** What an exception that ended an attempt before its first byte means. */
    static String classify(Throwable e) {
        if (e instanceof LoyaltyException le) {
            if (KillSwitches.FEATURE_PAUSED.equals(le.getCode())) {
                return PAUSED;
            }
            if (ExportGate.EXPORT_BUSY.equals(le.getCode())) {
                return REFUSED_BUSY;
            }
            return le.getStatus() != null && le.getStatus().is4xxClientError() ? REFUSED : FAILED;
        }
        if (e instanceof AccessDeniedException) {
            return REFUSED;
        }
        return FAILED;
    }

    private void record(Attempt a) {
        if (records == null) {
            return;
        }
        if (REFUSALS.contains(a.outcome) && !refusalWithinBudget()) {
            inc(skipped(a.outcome));
            return;
        }
        try {
            ExportAuditRecord r = new ExportAuditRecord();
            r.setExportKind(a.kind);
            r.setOutcome(a.outcome);
            r.setCallerKind(a.callerKind);
            r.setCallerUserId(a.callerUserId);
            r.setCallerSubject(a.callerSubject);
            r.setScopeLevel(a.scopeLevel);
            r.setTenantId(a.tenantId);
            r.setMerchantId(a.merchantId);
            r.setShopId(a.shopId);
            r.setFilters(filtersJson(a.filters));
            r.setClientIp(a.clientIp);
            r.setStartedAt(a.startedAt);
            r.setFinishedAt(now());
            r.setRowsWritten(a.rows);
            if (writeTx != null) {
                writeTx.executeWithoutResult(s -> records.save(r));
            } else {
                records.save(r);
            }
            inc(audited(a.kind, a.outcome));
        } catch (RuntimeException e) {
            // The export already went out (or its refusal is about to): losing its
            // record must never change what the client gets.
            inc(writeFailed);
            log.warn("Export audit row NOT written (export {} {}, caller {} {}): {}", a.kind, a.outcome,
                    a.callerKind, a.callerUserId, e.toString());
        }
    }

    /** True while the caller has written fewer refusal rows this hour than the budget, or it cannot tell. */
    private boolean refusalWithinBudget() {
        if (refusalsPerHour <= 0 || refusalCounter == null) {
            return true;
        }
        try {
            String id = RefusalEvidenceBudget.callerIdentity();
            if (id == null) {
                return true;
            }
            List<FixedWindowCounter.Window> counted = refusalCounter.count(
                    List.of(REFUSAL_KEY_PREFIX + FixedWindowCounter.ref(id)), List.of(java.time.Duration.ofHours(1)));
            return counted == null || counted.isEmpty() || counted.get(0).count() <= refusalsPerHour;
        } catch (RuntimeException e) {
            return true;
        }
    }

    // ------------------------------------------------------------------ the read

    /** The record, newest first, for SUPER_ADMIN. {@code to} is inclusive (a whole day). */
    @Transactional(readOnly = true)
    public PageResponse<ExportAuditDtos.ExportAuditView> search(LocalDate from, LocalDate to, UUID callerId,
                                                                String kind, UUID tenantId, String outcome,
                                                                int page, int size) {
        if (from != null && to != null && from.isAfter(to)) {
            throw LoyaltyException.badRequest("RANGE_INVERTED", "from must not be after to");
        }
        String k = oneOf(kind, KINDS, "UNKNOWN_EXPORT_KIND",
                "kind must be one of transactions, vouchers, vouchers_operator");
        String o = oneOf(outcome, OUTCOMES, "UNKNOWN_EXPORT_OUTCOME",
                "outcome must be one of completed, truncated, failed, refused, refused_busy, paused");
        int p = Math.max(page, 0);
        int s = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        ExportAuditSearch.Filter filter = new ExportAuditSearch.Filter(
                from == null ? null : from.atStartOfDay().toInstant(ZoneOffset.UTC),
                to == null ? null : to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC),
                callerId, k, tenantId, o);
        return PageResponse.from(records.search(filter, p, s).map(this::view));
    }

    private static String oneOf(String value, List<String> allowed, String code, String message) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.strip().toLowerCase(java.util.Locale.ROOT);
        if (!allowed.contains(v)) {
            throw LoyaltyException.badRequest(code, message);
        }
        return v;
    }

    ExportAuditDtos.ExportAuditView view(ExportAuditRecord r) {
        return new ExportAuditDtos.ExportAuditView(r.getId(), r.getExportKind(), r.getOutcome(),
                r.getCallerKind(), r.getCallerUserId(), r.getCallerSubject(),
                r.getScopeLevel(), r.getTenantId(), r.getMerchantId(), r.getShopId(),
                parse(r.getFilters()), r.getClientIp(), r.getStartedAt(), r.getFinishedAt(), r.getRowsWritten());
    }

    private Map<String, Object> parse(String filters) {
        if (filters == null || filters.isBlank()) {
            return Map.of();
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = json.readValue(filters, LinkedHashMap.class);
            return m;
        } catch (Exception e) {
            return Map.of("unreadable", true);
        }
    }

    // ------------------------------------------------------------------ filters

    /**
     * The transaction export's filters, as recorded. Nothing in them can be a
     * customer phone.
     */
    public static Map<String, Object> transactionFilters(LocalDate from, LocalDate to, UUID merchantId) {
        Map<String, Object> m = new LinkedHashMap<>();
        put(m, "from", from);
        put(m, "to", to);
        put(m, "merchantId", merchantId);
        return m;
    }

    /**
     * The voucher exports' filters, as recorded: every filter the caller set,
     * with {@code phone} and the free-text {@code q} masked to their last four
     * (a phone, a name or part of a voucher code can be typed there), and
     * {@code issuedBy} masked when it reads as a phone.
     */
    public static Map<String, Object> voucherFilters(Object status, LocalDate from, LocalDate to,
                                                     VoucherReportFilters f) {
        Map<String, Object> m = new LinkedHashMap<>();
        put(m, "status", status);
        put(m, "from", from);
        put(m, "to", to);
        if (f != null) {
            put(m, "merchantId", f.merchantId());
            put(m, "shopId", f.shopId());
            put(m, "currency", f.currency());
            put(m, "paymentMethod", f.paymentMethod());
            put(m, "issuedBy", f.issuedBy() == null || f.issuedBy().isBlank() ? null
                    : looksLikePhone(f.issuedBy()) ? MsisdnMasking.mask(digits(f.issuedBy())) : f.issuedBy().strip());
            put(m, "phone", f.phone() == null || f.phone().isBlank() ? null : MsisdnMasking.mask(f.phone().strip()));
            put(m, "q", f.q() == null || f.q().isBlank() ? null : MsisdnMasking.mask(f.q().strip()));
            put(m, "bulk", f.bulk());
            put(m, "batchId", f.batchId());
            put(m, "campaign", f.campaign());
            put(m, "expiresFrom", f.expiresFrom());
            put(m, "expiresTo", f.expiresTo());
            put(m, "redeemedFrom", f.redeemedFrom());
            put(m, "redeemedTo", f.redeemedTo());
            put(m, "minValue", f.minValue());
            put(m, "maxValue", f.maxValue());
        }
        return m;
    }

    private static void put(Map<String, Object> m, String key, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String s) {
            if (s.isBlank()) {
                return;
            }
            String t = s.strip();
            m.put(key, t.length() > MAX_FILTER_TEXT ? t.substring(0, MAX_FILTER_TEXT) : t);
        } else if (value instanceof Number || value instanceof Boolean) {
            m.put(key, value);
        } else if (value instanceof Enum<?> e) {
            m.put(key, e.name());
        } else {
            m.put(key, value.toString());
        }
    }

    /** At least five digits and nothing but digits and phone punctuation. */
    static boolean looksLikePhone(String s) {
        String t = s.strip();
        return t.matches("[+()\\-\\s\\d]+") && digits(t).length() >= 5;
    }

    private static String digits(String s) {
        return s.replaceAll("\\D", "");
    }

    private String filtersJson(Map<String, Object> filters) {
        if (filters == null || filters.isEmpty()) {
            return null;
        }
        try {
            String out = json.writeValueAsString(filters);
            return out.length() > MAX_FILTERS_JSON ? out.substring(0, MAX_FILTERS_JSON) : out;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the caller

    /** What the token was. SUPER_ADMIN first: its wildcard also puts the read permission in its token. */
    static String callerKind() {
        if (CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return "SUPER_ADMIN";
        }
        if (ReportsPermissions.holdsRead()) {
            return "REPORTS_READER";
        }
        if (CallerDetails.hasAnyRole("ROLE_MERCHANT_ADMIN")) {
            return "MERCHANT_ADMIN";
        }
        if (CallerDetails.hasAnyRole("ROLE_SHOP_ADMIN")) {
            return "SHOP_ADMIN";
        }
        return "OTHER";
    }

    /** The token's subject (a staff login), masked when it reads as a phone, capped. Never the token. */
    static String callerSubject() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String name = auth == null ? null : auth.getName();
        if (name == null || name.isBlank()) {
            return null;
        }
        String s = name.strip();
        if (looksLikePhone(s)) {
            return MsisdnMasking.mask(digits(s));
        }
        return s.length() > MAX_SUBJECT ? s.substring(0, MAX_SUBJECT) : s;
    }

    /** nginx's X-Real-IP as a literal, or null. Never resolved, never X-Forwarded-For. */
    static String clientIp() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes sra)) {
            return null;
        }
        HttpServletRequest request = sra.getRequest();
        return IpLiterals.realIp(request).map(java.net.InetAddress::getHostAddress).orElse(null);
    }

    // ------------------------------------------------------------------ metrics

    private Counter audited(String kind, String outcome) {
        if (meters == null || kind == null || outcome == null) {
            return null;
        }
        return audited.computeIfAbsent(kind + "|" + outcome, k -> Counter.builder(METRIC_AUDITED)
                .description("CSV export attempts recorded in export_audit, by export and outcome")
                .tag("kind", kind)
                .tag("outcome", outcome)
                .register(meters));
    }

    private Counter skipped(String outcome) {
        if (meters == null) {
            return null;
        }
        return refusalSkipped.computeIfAbsent(outcome, k -> Counter.builder(METRIC_REFUSAL_SKIPPED)
                .description("Export refusals not recorded: the caller wrote its hourly budget of refusal rows")
                .tag("outcome", outcome)
                .register(meters));
    }

    private static void inc(Counter c) {
        if (c != null) {
            c.increment();
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}

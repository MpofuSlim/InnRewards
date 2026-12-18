package com.innbucks.loyaltyservice.exception;

import com.innbucks.loyaltyservice.dto.ApiResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

/**
 * Every error response uses the fleet's standard {@link ApiResult} envelope
 * ({@code {code, message, data}}) — the SAME shape the six ticketing-system
 * services emit and the same shape this service's own Swagger {@code @ExampleObject}
 * bodies document, so the frontend has one render path for errors across the API.
 *
 * <p>Previously these handlers returned a raw {@code {timestamp, status, code,
 * message}} Map, which diverged from every other service (extra keys, missing
 * {@code data}, and a bare {@code code} like {@code NOT_FOUND} instead of the
 * fleet's {@code 404 NOT_FOUND}). Generic handlers now use
 * {@link ApiResult#error(HttpStatus, String)} (code = "{@code <value> <NAME>}");
 * {@link LoyaltyException} keeps its intentional domain code (e.g.
 * {@code MERCHANT_NAME_TAKEN}) since those are part of the documented contract.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    /**
     * The message of a 404 for a path that does not exist. The switched-off
     * {@code /loyalty/public/**} surface answers with the same words
     * ({@code PublicTestApiKeyFilter}), so it cannot be told apart from a path
     * that was never there.
     */
    public static final String NOT_FOUND_MESSAGE = "The requested resource was not found.";

    /**
     * Refusals counted and named on the access line (2026-12-18, "See who did
     * it" in CLAUDE.md). Setter-injected: a handler built with {@code new} in a
     * unit test counts nothing.
     */
    private RefusalMetrics refusals = RefusalMetrics.NONE;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRefusalMetrics(RefusalMetrics refusals) {
        this.refusals = refusals == null ? RefusalMetrics.NONE : refusals;
    }

    // Method-level @PreAuthorize throws AuthorizationDeniedException (a subclass
    // of AccessDeniedException in Spring Security 6). Without this handler it
    // falls through to the generic Exception handler below and returns 500
    // instead of 403, masking permission errors as server errors.
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResult<Void>> handle(AccessDeniedException ex) {
        refusals.refused(HttpStatus.FORBIDDEN, "403 FORBIDDEN");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResult.error(HttpStatus.FORBIDDEN, "You don't have permission to do that."));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResult<Void>> handle(AuthenticationException ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResult.error(HttpStatus.UNAUTHORIZED, "Please sign in to continue."));
    }

    /**
     * The voucher redeem lockout. More specific than the {@link LoyaltyException}
     * handler below, so Spring picks this one. {@code Retry-After} is the header
     * clients and proxies honour; {@code data.retryAfterSeconds} carries the same
     * number for a browser client whose CORS config does not expose the header.
     * {@code no-store} so no cache ever replays a lockout after it has ended.
     */
    @ExceptionHandler(VoucherAttemptsLockedException.class)
    public ResponseEntity<ApiResult<RetryAfterDetail>> handle(VoucherAttemptsLockedException ex) {
        refusals.refused(HttpStatus.TOO_MANY_REQUESTS, ex.getCode());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()))
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.<RetryAfterDetail>builder()
                        .code(ex.getCode())
                        .message(ex.getMessage())
                        .data(new RetryAfterDetail(ex.getRetryAfterSeconds()))
                        .build());
    }

    /**
     * The customer presence-code lockout (2026-12-09): the voucher lockout's
     * shape, its own code. More specific than the {@link LoyaltyException}
     * handler, so Spring picks this one and keeps the header and the data.
     */
    @ExceptionHandler(PresenceAttemptsLockedException.class)
    public ResponseEntity<ApiResult<RetryAfterDetail>> handle(PresenceAttemptsLockedException ex) {
        refusals.refused(HttpStatus.TOO_MANY_REQUESTS, ex.getCode());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()))
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.<RetryAfterDetail>builder()
                        .code(ex.getCode())
                        .message(ex.getMessage())
                        .data(new RetryAfterDetail(ex.getRetryAfterSeconds()))
                        .build());
    }

    /**
     * A per-caller limit (2026-12-17: customer lookups, live QR codes): the
     * lockout's shape, its own code. More specific than the
     * {@link LoyaltyException} handler, so Spring picks this one and keeps the
     * header and the data.
     */
    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ApiResult<RetryAfterDetail>> handle(TooManyRequestsException ex) {
        refusals.refused(HttpStatus.TOO_MANY_REQUESTS, ex.getCode());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()))
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.<RetryAfterDetail>builder()
                        .code(ex.getCode())
                        .message(ex.getMessage())
                        .data(new RetryAfterDetail(ex.getRetryAfterSeconds()))
                        .build());
    }

    /** {@code data} of a 429: how long until the caller may try again. */
    public record RetryAfterDetail(long retryAfterSeconds) {
    }

    /**
     * A domain refusal that carries data — a support-message rate limit (its
     * scope and window) or an undelivered support message (the record of the
     * attempt). More specific than the {@link LoyaltyException} handler below,
     * so Spring picks this one; that one would keep the status and code and
     * drop the data. {@code no-store} because every such answer describes a
     * moment: a cached copy of either would be wrong the next time it is read.
     */
    @ExceptionHandler(LoyaltyDataException.class)
    public ResponseEntity<ApiResult<Object>> handle(LoyaltyDataException ex) {
        refusals.refused(ex.getStatus(), ex.getCode());
        return ResponseEntity.status(ex.getStatus())
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.<Object>builder()
                        .code(ex.getCode())
                        .message(ex.getMessage())
                        .data(ex.getData())
                        .build());
    }

    @ExceptionHandler(LoyaltyException.class)
    public ResponseEntity<ApiResult<Void>> handle(LoyaltyException ex) {
        refusals.refused(ex.getStatus(), ex.getCode());
        // Preserve the intentional domain code (e.g. MERCHANT_NAME_TAKEN) — it's
        // part of the documented contract the FE switches on — in the standard
        // ApiResult envelope.
        return ResponseEntity.status(ex.getStatus()).body(
                ApiResult.<Void>builder()
                        .code(ex.getCode())
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    /**
     * @Valid bean-validation failures on @RequestBody. ApiResult with field-level
     * messages in {@code data} — same shape as the matching handler in
     * user-service / seat-service / booking-service / event-service /
     * payment-service so the frontend has one render path for validation errors.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handle(MethodArgumentNotValidException ex) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        for (var fe : ex.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(fe.getField(),
                    fe.getDefaultMessage() == null ? "Invalid value" : fe.getDefaultMessage());
        }
        log.warn("Validation failed fields={}", fields);
        return ResponseEntity.badRequest().body(
                ApiResult.<Map<String, String>>builder()
                        .code("400 BAD_REQUEST")
                        .message("Validation failed")
                        .data(fields)
                        .build());
    }

    /**
     * Spring's {@link ResponseStatusException} extends RuntimeException, so
     * without this handler it would be swallowed by the {@code Exception}
     * catch-all below and surface as a sanitised 500. Honour the embedded
     * status / reason instead. Prefer the typed {@link LoyaltyException}
     * factories at throw sites; this is a defence-in-depth net for Spring's
     * own / library code.
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResult<Void>> handle(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) status = HttpStatus.INTERNAL_SERVER_ERROR;
        String reason = ex.getReason() == null ? status.getReasonPhrase() : ex.getReason();
        log.warn("ResponseStatusException status={} reason={}", status.value(), reason);
        return ResponseEntity.status(status).body(ApiResult.error(status, reason));
    }

    /**
     * Malformed / unreadable request body — bad JSON, or a value that can't map
     * to the target type (e.g. a non-UUID string for a UUID field). A CLIENT
     * error, so 400 — not the 500 the Exception catch-all below would otherwise
     * produce. The raw Jackson cause can leak internal type details, so we log
     * it and return a clean generic message.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResult<Void>> handle(HttpMessageNotReadableException ex) {
        // FC-81: a body that went past the service's size bound while it was
        // read (no declared length) is the same 413 a declared one gets from
        // RequestBodyLimitFilter, never a "malformed" 400.
        RequestBodyTooLargeException tooLarge = RequestBodyTooLargeException.in(ex);
        if (tooLarge != null) {
            log.info("Request body refused: more than {} bytes", tooLarge.getLimit());
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                    .header(HttpHeaders.CONNECTION, "close")
                    .body(ApiResult.<Void>builder()
                            .code(com.innbucks.loyaltyservice.config.RequestBodyLimitFilter.CODE)
                            .message(com.innbucks.loyaltyservice.config.RequestBodyLimitFilter.message(
                                    tooLarge.getLimit()))
                            .data(null)
                            .build());
        }
        // FC-81: a number outside RequestNumberBounds is a field error, in the
        // bean-validation shape, refused before any arithmetic could run on it.
        Map<String, String> outOfRange = OutOfRangeNumbers.fieldErrors(ex);
        if (outOfRange != null) {
            log.warn("Number out of range in request body, fields={}", outOfRange.keySet());
            return ResponseEntity.badRequest().body(withData(ApiResult.<Map<String, String>>builder()
                    .code("400 BAD_REQUEST")
                    .message("Validation failed")
                    .data(outOfRange)
                    .build()));
        }
        log.warn("Malformed request body: {}", ex.getMostSpecificCause().getMessage());
        return ResponseEntity.badRequest()
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, "Malformed or unreadable request body."));
    }

    /** The same envelope, typed as the handler's other answers (only Jackson reads {@code data}). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ApiResult<Void> withData(ApiResult<?> body) {
        return (ApiResult) body;
    }

    /**
     * A sort property Spring Data could not resolve on the entity (FC-81). The
     * repositories refuse an unknown sort before the query
     * ({@code RepositorySortGuard}); this answers the same way for one that
     * reaches Spring Data by another route, instead of the catch-all's 500.
     */
    @ExceptionHandler(org.springframework.data.core.PropertyReferenceException.class)
    public ResponseEntity<ApiResult<Object>> handle(org.springframework.data.core.PropertyReferenceException ex) {
        log.warn("Unknown sort or property path refused: {}", ex.getPropertyName());
        LoyaltyDataException refused = com.innbucks.loyaltyservice.config.RepositorySortGuard.refused();
        return ResponseEntity.badRequest().body(ApiResult.<Object>builder()
                .code(refused.getCode())
                .message(refused.getMessage())
                .data(refused.getData())
                .build());
    }

    /**
     * A request parameter or path variable that could not be converted to the
     * handler's declared type — {@code ?status=FOO}, a non-UUID id in the path,
     * {@code ?page=abc}. Spring's own {@code DefaultHandlerExceptionResolver}
     * maps this to 400, but on this service it never gets the chance: the
     * {@code @ExceptionHandler} resolver is consulted FIRST, so the
     * {@code Exception} catch-all below shadowed it and every mistyped
     * parameter surfaced as an opaque 500 — "Something went wrong on our end.
     * Please try again.", which invites a retry that can never succeed and
     * reads as a service fault when the request was simply malformed. Same
     * reasoning as the two handlers above; this is the parameter-binding case.
     *
     * <p>The message names the parameter and, for an enum target, the values it
     * accepts — a client cannot correct a rejected value it is never told the
     * shape of. The rejected value itself is deliberately NOT echoed (it is
     * caller-controlled and would be reflected into the response body), and the
     * conversion cause, which can carry internal type detail, is logged rather
     * than returned. That is the narrow version of the
     * {@code IllegalArgumentException} handler the catch-all's note below
     * records as removed for leaking library messages: bound by type to
     * parameter binding, with a message we author.
     */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResult<Void>> handle(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex) {
        log.warn("Unconvertible request parameter name={} requiredType={}: {}", ex.getName(),
                ex.getRequiredType() == null ? "?" : ex.getRequiredType().getSimpleName(),
                ex.getMostSpecificCause().getMessage());
        return ResponseEntity.badRequest()
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, unconvertibleParameterMessage(ex)));
    }

    private static String unconvertibleParameterMessage(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex) {
        Class<?> required = ex.getRequiredType();
        if (required != null && required.isEnum()) {
            StringBuilder accepted = new StringBuilder();
            for (Object constant : required.getEnumConstants()) {
                if (!accepted.isEmpty()) accepted.append(", ");
                accepted.append(((Enum<?>) constant).name());
            }
            return "Invalid value for '" + ex.getName() + "'. Accepted values: " + accepted + ".";
        }
        return "Invalid value for '" + ex.getName() + "'.";
    }

    /**
     * A required request parameter that is absent — or, the case that actually
     * reaches us from a browser, PRESENT BUT BLANK. Both are 400s that the
     * {@code Exception} catch-all was answering with a 500, for the same
     * resolver-ordering reason as the handler above.
     *
     * <p>The blank case is the one worth knowing about, because it is not a
     * developer typo: an enum-typed parameter converts an empty string to
     * {@code null} (Spring's own converter factory does this, and so does the
     * fallback in {@code TypeConverterDelegate} when a custom converter
     * refuses), and {@code RequestParamMethodArgumentResolver} then rejects a
     * required parameter that "is present but converted to null". So a console
     * sending {@code ?status=} for an "All" tab — a natural thing for a filter
     * UI to do — got a 500. `VoucherStatusConverter` is NOT the cause; the
     * default binder produced the identical exception before it existed.
     *
     * <p>The two cases get different messages because they need different
     * fixes: send the parameter, versus stop sending it empty.
     */
    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResult<Void>> handle(
            org.springframework.web.bind.MissingServletRequestParameterException ex) {
        String message = ex.isMissingAfterConversion()
                ? "Parameter '" + ex.getParameterName() + "' was sent with no value. "
                        + "Give it a value, or omit the parameter entirely."
                : "Required parameter '" + ex.getParameterName() + "' is missing.";
        log.warn("Missing request parameter name={} afterConversion={}",
                ex.getParameterName(), ex.isMissingAfterConversion());
        return ResponseEntity.badRequest().body(ApiResult.error(HttpStatus.BAD_REQUEST, message));
    }

    /**
     * The rest of the request-binding family — a missing required header, cookie
     * or matrix variable. Spring maps every one of them to 400; the catch-all
     * was turning them into 500s. Nothing in {@code src/main} declares a
     * {@code @RequestHeader} today (the tenant headers are read by
     * {@code TenantContext}, which throws a typed {@link LoyaltyException}), so
     * this has no live caller — it is here so the next one added is correct by
     * default rather than by remembering. The message is generic because this
     * type exposes no accessor for what was missing; the specific case worth a
     * tailored message has its own handler above.
     */
    @ExceptionHandler(org.springframework.web.bind.ServletRequestBindingException.class)
    public ResponseEntity<ApiResult<Void>> handle(
            org.springframework.web.bind.ServletRequestBindingException ex) {
        log.warn("Request binding failed: {}", ex.getMessage());
        return ResponseEntity.badRequest().body(ApiResult.error(HttpStatus.BAD_REQUEST,
                "The request is missing something it requires. Check the required headers and parameters."));
    }

    /**
     * The path exists but not for that verb — a {@code POST} to a read-only
     * endpoint. The last member of the shadowed-by-the-catch-all family, and a
     * 500 for the same reason as the three above it.
     *
     * <p>The {@code Allow} header is the load-bearing half: a 405 without it
     * tells the caller only that they were wrong, never what would be right,
     * and it is what an HTTP client or a generated SDK actually reads. It is
     * set from OUR mapping, so nothing caller-supplied reaches the response —
     * the attempted method is a caller-controlled token and is deliberately
     * neither echoed in the body nor named in the message. An empty or absent
     * supported set emits no header rather than a blank one.
     */
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResult<Void>> handle(
            org.springframework.web.HttpRequestMethodNotSupportedException ex) {
        java.util.Set<org.springframework.http.HttpMethod> supported = ex.getSupportedHttpMethods();
        log.warn("Method not allowed: supported={}", supported);

        String message = supported == null || supported.isEmpty()
                ? "That HTTP method isn't supported on this path."
                : "That HTTP method isn't supported on this path. Allowed: "
                        + supported.stream().map(org.springframework.http.HttpMethod::name).sorted()
                                .collect(java.util.stream.Collectors.joining(", ")) + ".";

        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        if (supported != null && !supported.isEmpty()) {
            response.allow(supported.toArray(new org.springframework.http.HttpMethod[0]));
        }
        return response.body(ApiResult.error(HttpStatus.METHOD_NOT_ALLOWED, message));
    }

    /**
     * No route matched the request path (e.g. a removed or mistyped endpoint).
     * Spring raises NoResourceFoundException; without this it hits the Exception
     * catch-all and surfaces as a 500. A missing route is a client error → 404.
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResult<Void>> handle(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResult.error(HttpStatus.NOT_FOUND, NOT_FOUND_MESSAGE));
    }

    /**
     * An upload larger than the servlet's multipart limit (voucher lists, V73;
     * the shop CSV upload too). Spring raises it before any controller runs,
     * and without this the catch-all answered a 500 for a client's file.
     * Declared before {@link org.springframework.web.multipart.MultipartException},
     * its parent, so Spring picks this one.
     */
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResult<Void>> handle(org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
        log.warn("Upload refused: larger than the multipart limit ({})", ex.getMaxUploadSize());
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(ApiResult.error(HttpStatus.CONTENT_TOO_LARGE,
                        "The uploaded file is too large. Split it into smaller files."));
    }

    /**
     * A request to a file-upload endpoint that is not a readable
     * multipart/form-data body. A client error (400), never the catch-all's 500.
     */
    @ExceptionHandler(org.springframework.web.multipart.MultipartException.class)
    public ResponseEntity<ApiResult<Void>> handle(org.springframework.web.multipart.MultipartException ex) {
        log.warn("Unreadable multipart request: {}", ex.getMessage());
        return ResponseEntity.badRequest()
                .body(ApiResult.error(HttpStatus.BAD_REQUEST,
                        "Send the file as multipart/form-data, with the file in the `file` part."));
    }

    /**
     * A DB constraint tripped at commit — almost always a unique-index race that
     * the pre-check missed (e.g. two identical idempotency-keyed writes landing
     * together). That is a conflict, not a server fault: map it to 409 rather
     * than letting it fall to the catch-all as an opaque 500. The service layer
     * catches the ones it can name (RedemptionService / TransactionService turn a
     * duplicate reference into DUPLICATE_REFERENCE up front); this is the backstop
     * for anything that slips past the pre-check to the commit boundary.
     */
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ResponseEntity<ApiResult<Void>> handle(org.springframework.dao.DataIntegrityViolationException ex) {
        // FC-81: a value too large for its column (Postgres SQLSTATE class 22:
        // numeric overflow, a string too long) is not a conflict with anything,
        // and "the original may already have succeeded" would send a client
        // looking for a write that never happened. The request bounds refuse the
        // numbers a caller sends (RequestNumberBounds); this is what a derived
        // value that still overflows (an amount times a rate) answers.
        if (DataIntegrity.isValueOutOfRange(ex)) {
            log.warn("A value did not fit its column: {}", ex.getMostSpecificCause().getMessage());
            return ResponseEntity.badRequest()
                    .body(ApiResult.error(HttpStatus.BAD_REQUEST, DataIntegrity.VALUE_OUT_OF_RANGE_MESSAGE));
        }
        log.warn("Data integrity violation mapped to 409", ex);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResult.error(HttpStatus.CONFLICT,
                        "This request conflicts with an existing record and was not applied. "
                                + "If you are retrying, the original may already have succeeded."));
    }

    // ------------------------------------------------------------------
    // Lock waits (2026-12-17, "Outage risks are bounded" in CLAUDE.md)
    // ------------------------------------------------------------------

    /** Code of the 503 a lost lock wait answers. */
    public static final String TRY_AGAIN = "TRY_AGAIN";
    public static final String TRY_AGAIN_MESSAGE = "We're busy right now. Please try again in a moment.";
    /** {@code Retry-After} of {@link #TRY_AGAIN}: a lock wait is bounded at 5 s, so a short pause is enough. */
    public static final long TRY_AGAIN_RETRY_AFTER_SECONDS = 2;

    static final String LOCK_METRIC = "loyalty.db.lock_refused";
    static final String CAUSE_LOCK_TIMEOUT = "lock_timeout";
    static final String CAUSE_DEADLOCK = "deadlock";
    static final String CAUSE_SERIALIZATION = "serialization";
    static final String CAUSE_OTHER = "other";

    private final Map<String, io.micrometer.core.instrument.Counter> lockCounters =
            new java.util.concurrent.ConcurrentHashMap<>();
    private io.micrometer.core.instrument.MeterRegistry meters;

    /**
     * Setter-injected so the many tests that build this advice with {@code new}
     * need no change; they count nothing. Every series is registered at 0.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMeterRegistry(io.micrometer.core.instrument.MeterRegistry meters) {
        this.meters = meters;
        for (String cause : java.util.List.of(CAUSE_LOCK_TIMEOUT, CAUSE_DEADLOCK, CAUSE_SERIALIZATION, CAUSE_OTHER)) {
            lockCounter(cause);
        }
    }

    /**
     * A lock this request waited for was not granted: the connection's
     * {@code lock_timeout} passed (55P03), Postgres broke a deadlock (40P01) or a
     * serialization failure (40001). Nothing was written (the transaction rolled
     * back), so the same request can simply be sent again: {@code 503 TRY_AGAIN}
     * with {@code Retry-After}, never a 500. Through JPA, Hibernate and Spring
     * turn them into a {@link org.springframework.dao.PessimisticLockingFailureException}
     * ({@code CannotAcquireLockException} is one). Through {@code JdbcTemplate}
     * a 55P03 arrives UNTRANSLATED (an {@code UncategorizedSQLException},
     * measured on Postgres 16), so the generic handler's SQLState walk
     * ({@link #lockSqlState}) is load-bearing, not a backstop.
     */
    @ExceptionHandler(org.springframework.dao.PessimisticLockingFailureException.class)
    public ResponseEntity<ApiResult<RetryAfterDetail>> handle(
            org.springframework.dao.PessimisticLockingFailureException ex) {
        return tryAgain(ex);
    }

    /** The JPA spellings of the same, when one escapes Spring's translation. */
    @ExceptionHandler({jakarta.persistence.PessimisticLockException.class,
            jakarta.persistence.LockTimeoutException.class})
    public ResponseEntity<ApiResult<RetryAfterDetail>> handleJpaLock(jakarta.persistence.PersistenceException ex) {
        return tryAgain(ex);
    }

    private ResponseEntity<ApiResult<RetryAfterDetail>> tryAgain(Throwable ex) {
        String cause = lockCause(ex);
        io.micrometer.core.instrument.Counter c = lockCounter(cause);
        if (c != null) {
            c.increment();
        }
        Throwable root = ex;
        for (int i = 0; root.getCause() != null && root.getCause() != root && i < 32; i++) {
            root = root.getCause();
        }
        log.warn("A lock wait was refused ({}): answered 503 TRY_AGAIN: {}", cause, root.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(TRY_AGAIN_RETRY_AFTER_SECONDS))
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.<RetryAfterDetail>builder()
                        .code(TRY_AGAIN)
                        .message(TRY_AGAIN_MESSAGE)
                        .data(new RetryAfterDetail(TRY_AGAIN_RETRY_AFTER_SECONDS))
                        .build());
    }

    /**
     * The SQLSTATE of the first {@link java.sql.SQLException} in the cause chain
     * that names a lock wait, or null: 55P03 (lock_not_available), 40P01
     * (deadlock_detected), 40001 (serialization_failure).
     */
    static String lockSqlState(Throwable ex) {
        int depth = 0;
        for (Throwable t = ex; t != null && depth < 32; t = t.getCause(), depth++) {
            if (t instanceof java.sql.SQLException sql) {
                String state = sql.getSQLState();
                if ("55P03".equals(state) || "40P01".equals(state) || "40001".equals(state)) {
                    return state;
                }
            }
        }
        return null;
    }

    static String lockCause(Throwable ex) {
        String state = lockSqlState(ex);
        if ("55P03".equals(state)) return CAUSE_LOCK_TIMEOUT;
        if ("40P01".equals(state)) return CAUSE_DEADLOCK;
        if ("40001".equals(state)) return CAUSE_SERIALIZATION;
        if (ex instanceof jakarta.persistence.LockTimeoutException
                || ex instanceof org.springframework.dao.CannotAcquireLockException) {
            return CAUSE_LOCK_TIMEOUT;
        }
        return CAUSE_OTHER;
    }

    private io.micrometer.core.instrument.Counter lockCounter(String cause) {
        if (meters == null) {
            return null;
        }
        return lockCounters.computeIfAbsent(cause, k -> io.micrometer.core.instrument.Counter.builder(LOCK_METRIC)
                .description("Requests answered 503 TRY_AGAIN because a lock wait was refused "
                        + "(lock_timeout, deadlock or serialization failure)")
                .tag("cause", k)
                .register(meters));
    }

    @ExceptionHandler(Exception.class)
    @SuppressWarnings({"unchecked", "rawtypes"})
    public ResponseEntity<ApiResult<Void>> handle(Exception ex) {
        // A lock wait refused deep inside a wrapper (a TransactionSystemException,
        // a JpaSystemException) is still a "try again", never a 500. The body
        // carries data.retryAfterSeconds; the declared type is kept for callers.
        if (lockSqlState(ex) != null) {
            return (ResponseEntity) tryAgain(ex);
        }
        // Don't swallow the cause: a 500 with an opaque body is hard enough to
        // diagnose in prod without the stack trace also being missing from the
        // logs. The response stays generic so we don't leak internals; the log
        // is where on-call goes to find the real problem.
        //
        // Note: this used to be preceded by an @ExceptionHandler(IllegalArgumentException)
        // that returned 400 with the raw exception message. The 400-mapped
        // path was unused — every deliberate 4xx in loyalty-service goes
        // through LoyaltyException.{notFound,badRequest,conflict,forbidden} —
        // so the handler only fired on accidental IAEs from the JDK / libraries,
        // and leaked their (often-internal) messages to the client as a 400.
        // Removed: an accidental IAE now falls through to here and produces
        // the same sanitised 500 a NullPointerException would.
        log.error("Unhandled exception bubbled to GlobalExceptionHandler", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResult.error(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Something went wrong on our end. Please try again."));
    }
}

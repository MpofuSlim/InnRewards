package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.VoucherListDtos;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.VoucherListCsv;
import com.innbucks.loyaltyservice.service.VoucherListService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Voucher lists (V73, FC-64): issue one voucher to each person on an uploaded
 * CSV, then follow each message to its holder. Same authority, fees, exchange
 * rate freeze, expiry and signing as {@code POST /loyalty/vouchers/issue};
 * {@code /issue} and {@code /issue-bulk} are unchanged.
 */
@RestController
@RequestMapping("/loyalty/vouchers/lists")
@Tag(name = "Voucher lists",
        description = "Issue vouchers to a list of named people from a CSV (phone, amount, optional name): "
                + "one voucher per line, assigned to that person and messaged to them (WhatsApp first, SMS "
                + "fallback) by a paced, retrying queue whose outcome is kept on every line. Requires "
                + "X-Tenant-Id (except the template).")
public class VoucherListController {

    private static final String ROLES = "hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')";

    private final VoucherListService lists;
    private final TenantContext tenantContext;

    public VoucherListController(VoucherListService lists, TenantContext tenantContext) {
        this.lists = lists;
        this.tenantContext = tenantContext;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Issue vouchers to a list of named people",
            description = "multipart/form-data: the CSV in `file` (columns `phone`, `amount`, optional `name`; "
                    + "header on line 1; UTF-8), plus form fields: `reference` (required, at most 100 "
                    + "characters: the upload's idempotency key), `merchantId` (as /issue: required for "
                    + "MERCHANT_ADMIN and SUPER_ADMIN, taken from the token for SHOP_ADMIN), `currency` "
                    + "(optional, defaults to the merchant's; allowlist-checked, and a non-USD currency needs "
                    + "an exchange rate in force), `senderName` and `senderPhone` (optional; the message then "
                    + "reads \"<senderName> sent you an InnBucks voucher\"; no sender copy is sent).\n\n"
                    + "ALL OR NOTHING: every line is checked first (phone a MOBILE number of this country: "
                    + "a valid number that is not reads \"Vouchers can only be sent to a local mobile number.\" "
                    + "(2026-12-16), amount above "
                    + "0 with at most 2 decimals, name at most 40 characters with no link or web address, each "
                    + "phone once). Any bad line "
                    + "refuses the whole list with `400 LIST_INVALID`, listing every problem by line number "
                    + "and column in `data.errors`; nothing is issued. At most "
                    + "`loyalty.voucher.list-max-rows` lines (default 200, never more than 1000).\n\n"
                    + "IDEMPOTENT by `reference`: uploading again with a reference this merchant already used "
                    + "returns that first list (`200`, `replayed: true`) and issues nothing, whatever the file "
                    + "holds. A new list needs a new reference.\n\n"
                    + "Messages are QUEUED, not sent in the request: follow them with GET "
                    + "/loyalty/vouchers/lists/{listId}. The response never carries a voucher code.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "List issued; its messages are queued.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "List issued", value = ISSUED_EXAMPLE))),
            @ApiResponse(responseCode = "200",
                    description = "The reference was already used by this merchant: the first list, nothing new issued.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Same reference again", value = REPLAYED_EXAMPLE))),
            @ApiResponse(responseCode = "400",
                    description = "Nothing was issued. A bad line (`LIST_INVALID`, every problem in "
                            + "`data.errors`), or a problem with the upload itself: no reference, no file, an "
                            + "unreadable file, a bad header, no lines, too many lines, an unsupported "
                            + "currency or one with no exchange rate in force, or a sender name that is too long "
                            + "or carries a link (FC-82; a line's name the same, as a `LIST_INVALID` line error).",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Bad lines", value = """
                                            {
                                              "code": "LIST_INVALID",
                                              "message": "Nothing was issued: 3 lines have a problem. Fix every line listed and upload the list again.",
                                              "data": {
                                                "lineCount": 4,
                                                "errors": [
                                                  { "line": 2, "field": "phone", "message": "The same phone number is also on line 5. Each person can be on a list once." },
                                                  { "line": 3, "field": "amount", "message": "Amount can have at most 2 decimal places." },
                                                  { "line": 5, "field": "line", "message": "This line has a value in a column with no header. Name the column (phone, amount or name) or remove the value." },
                                                  { "line": 5, "field": "phone", "message": "The same phone number is also on line 2. Each person can be on a list once." }
                                                ]
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "A phone that is not a local mobile", value = """
                                            {
                                              "code": "LIST_INVALID",
                                              "message": "Nothing was issued: 1 line has a problem. Fix every line listed and upload the list again.",
                                              "data": {
                                                "lineCount": 2,
                                                "errors": [
                                                  { "line": 3, "field": "phone", "message": "Vouchers can only be sent to a local mobile number." }
                                                ]
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "No reference", value = """
                                            {
                                              "code": "LIST_REFERENCE_REQUIRED",
                                              "message": "Give the list a reference. Uploading again with the same reference returns this list instead of issuing it twice.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Reference too long or on two lines", value = """
                                            {
                                              "code": "LIST_REFERENCE_INVALID",
                                              "message": "The reference must be at most 100 characters, on one line.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "No merchant", value = """
                                            {
                                              "code": "MERCHANT_REQUIRED",
                                              "message": "merchantId must be supplied in the request body when the caller's JWT carries no merchant scope",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Sender name too long", value = """
                                            {
                                              "code": "LIST_SENDER_NAME_TOO_LONG",
                                              "message": "The sender name can be at most 40 characters.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "A link in the sender name", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "senderName": "can't contain a link or a web address" }
                                            }
                                            """),
                                    @ExampleObject(name = "Sender phone too long", value = """
                                            {
                                              "code": "LIST_SENDER_PHONE_INVALID",
                                              "message": "The sender phone must be at most 32 characters, on one line.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "No file", value = """
                                            {
                                              "code": "LIST_FILE_REQUIRED",
                                              "message": "Attach the list as a CSV file in the `file` part.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Empty file", value = """
                                            {
                                              "code": "LIST_FILE_REQUIRED",
                                              "message": "The file is empty. Use GET /loyalty/vouchers/lists/template for the expected layout.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Not UTF-8", value = """
                                            {
                                              "code": "LIST_FILE_UNREADABLE",
                                              "message": "The file is not UTF-8 text. Save it as \\"CSV UTF-8\\" and upload it again.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Unclosed quote", value = """
                                            {
                                              "code": "LIST_FILE_UNREADABLE",
                                              "message": "A quoted value opened on line 4 is never closed.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Header but no people", value = """
                                            {
                                              "code": "LIST_EMPTY",
                                              "message": "The list has a header but no people on it. Add one line per person.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Too many lines", value = """
                                            {
                                              "code": "LIST_TOO_MANY_ROWS",
                                              "message": "A list can have at most 200 people; this one has 250. Split it into lists of 200 or fewer, each with its own reference.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Bad header", value = """
                                            {
                                              "code": "LIST_HEADER_INVALID",
                                              "message": "The first line must be the header, with the columns phone and amount, and optionally name.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Unknown column", value = """
                                            {
                                              "code": "LIST_HEADER_INVALID",
                                              "message": "Unknown column \\"nmae\\". The columns are phone, amount and (optional) name.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Unsupported currency", value = """
                                            {
                                              "code": "UNSUPPORTED_CURRENCY",
                                              "message": "Currency GBP is not supported on this cell. Supported: USD, ZAR, ZWG.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "No exchange rate", value = """
                                            {
                                              "code": "NO_FX_RATE",
                                              "message": "No exchange rate is configured for ZWG. A platform administrator must set USD→ZWG before this currency can be priced.",
                                              "data": null
                                            }
                                            """)
                            })),
            @ApiResponse(responseCode = "403", description = "The caller does not administer the merchant.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not merchant owner", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """))),
            @ApiResponse(responseCode = "404", description = "Merchant not found in this tenant.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "merchant not found",
                                      "data": null
                                    }
                                    """))),
            @ApiResponse(responseCode = "413", description = "The file is over the server's upload limit. Nothing was issued.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "File too large", value = """
                                    {
                                      "code": "413 CONTENT_TOO_LARGE",
                                      "message": "The uploaded file is too large. Split it into smaller files.",
                                      "data": null
                                    }
                                    """))),
            @ApiResponse(responseCode = "409", description = "The merchant's vouchers are created only through its partner.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Escrow merchant", value = """
                                    {
                                      "code": "ESCROW_MERCHANT",
                                      "message": "This merchant's vouchers are created only through its partner, once paid for.",
                                      "data": null
                                    }
                                    """)))
    })
    @PreAuthorize(ROLES)
    public ResponseEntity<ApiResult<VoucherListDtos.VoucherListResponse>> create(
            @Parameter(description = "The CSV: columns phone, amount and optional name.")
            @RequestParam(value = "file", required = false) MultipartFile file,
            @Parameter(description = "Required. The upload's idempotency key, unique per merchant, at most 100 characters.")
            @RequestParam(value = "reference", required = false) String reference,
            @Parameter(description = "Optional for SHOP_ADMIN (taken from the token); the issuing merchant otherwise.")
            @RequestParam(value = "merchantId", required = false) UUID merchantId,
            @Parameter(description = "Optional. Defaults to the merchant's currency.")
            @RequestParam(value = "currency", required = false) String currency,
            @Parameter(description = "Optional. Who the vouchers are from, as the message shows it.")
            @RequestParam(value = "senderName", required = false) String senderName,
            @Parameter(description = "Optional. Stored on each voucher as its sender; no copy is sent to it.")
            @RequestParam(value = "senderPhone", required = false) String senderPhone) {
        UUID tenantId = tenantContext.requireTenantId();
        // The bytes are read by the service, only once the caller's authority,
        // the reference replay and the money terms have passed.
        VoucherListService.Created created = lists.create(tenantId,
                new VoucherListDtos.ListTermsRequest(merchantId, reference, currency, senderName, senderPhone),
                file == null ? null : file::getBytes);
        if (created.replayed()) {
            return ResponseEntity.ok(ApiResult.ok(
                    "This reference was already used: returning that list. Nothing new was issued.",
                    created.list()));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResult.created(
                "Vouchers issued. Their messages are queued.", created.list()));
    }

    @GetMapping(value = "/template", produces = "text/csv")
    @Operation(summary = "Download the CSV layout of a voucher list",
            description = "The header line and one example line. Keep the phone column as text in a "
                    + "spreadsheet, or it may drop the leading 0 or shorten the number. No X-Tenant-Id needed.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The template CSV.",
                    content = @Content(mediaType = "text/csv",
                            examples = @ExampleObject(name = "Template", value = VoucherListCsv.TEMPLATE)))
    })
    @PreAuthorize(ROLES)
    @NoResourceCheck("Static CSV template: carries no data.")
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"voucher-list-template.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(VoucherListCsv.TEMPLATE.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/{listId}")
    @Operation(summary = "Get a voucher list and each line's message status",
            description = "Every line with its voucher id and its message: QUEUED (waiting, or waiting to "
                    + "retry after a failed attempt; `failureReason` then holds the last error), SENT (with "
                    + "the channel that took it) or FAILED (`failureCode` DELIVERY_FAILED after every attempt "
                    + "failed, which resend can retry; VOUCHER_NOT_LIVE or VOUCHER_MOVED when the voucher was "
                    + "revoked, used up, expired or transferred before its message went out). Never carries "
                    + "a voucher code.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The list.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "List", value = LIST_EXAMPLE))),
            @ApiResponse(responseCode = "403", description = "The caller does not administer the list's merchant.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not merchant owner", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """))),
            @ApiResponse(responseCode = "404", description = "No such list in this tenant.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "voucher list not found",
                                      "data": null
                                    }
                                    """)))
    })
    @PreAuthorize(ROLES)
    public ResponseEntity<ApiResult<VoucherListDtos.VoucherListResponse>> get(@PathVariable UUID listId) {
        return ResponseEntity.ok(ApiResult.ok("Voucher list retrieved",
                lists.get(tenantContext.requireTenantId(), listId)));
    }

    @PostMapping("/{listId}/resend")
    @Operation(summary = "Queue again the lines whose message failed",
            description = "Every FAILED line with `failureCode` DELIVERY_FAILED goes back to QUEUED with a fresh "
                    + "set of attempts. Lines whose voucher was revoked, used up, expired or transferred stay "
                    + "FAILED. Safe to call again: a line already queued or sent is not touched.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The failed lines are queued again.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Resent", value = RESENT_EXAMPLE))),
            @ApiResponse(responseCode = "403", description = "The caller does not administer the list's merchant.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not merchant owner", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """))),
            @ApiResponse(responseCode = "404", description = "No such list in this tenant.",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "voucher list not found",
                                      "data": null
                                    }
                                    """)))
    })
    @PreAuthorize(ROLES)
    public ResponseEntity<ApiResult<VoucherListDtos.ResendResponse>> resend(@PathVariable UUID listId) {
        VoucherListDtos.ResendResponse data = lists.resend(tenantContext.requireTenantId(), listId);
        return ResponseEntity.ok(ApiResult.ok(data.requeued() + " line(s) queued again", data));
    }

    static final String ISSUED_EXAMPLE = """
            {
              "code": "201 CREATED",
              "message": "Vouchers issued. Their messages are queued.",
              "data": {
                "id": "6f1c2a90-3b4d-4e5f-8a9b-0c1d2e3f4a5b",
                "reference": "staff-bonus-2026-12",
                "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                "currency": "USD",
                "senderName": "Pizza Inn Head Office",
                "senderPhone": "+263782608767",
                "rowCount": 2,
                "totalValue": 45.00,
                "createdAt": "2026-12-08T09:15:00Z",
                "replayed": false,
                "counts": { "queued": 2, "sent": 0, "failed": 0 },
                "rows": [
                  {
                    "line": 2, "phone": "+263771234567", "name": "Tendai Moyo", "amount": 25.00,
                    "voucherId": "c1b7e9f0-9012-3456-0123-456789012345", "status": "QUEUED", "channel": null,
                    "attempts": 0, "nextAttemptAt": "2026-12-08T09:15:00Z", "sentAt": null,
                    "failureCode": null, "failureReason": null, "resendable": false
                  },
                  {
                    "line": 3, "phone": "+263772345678", "name": "Rudo Chikwanha", "amount": 20.00,
                    "voucherId": "d2c8f0a1-0123-4567-1234-567890123456", "status": "QUEUED", "channel": null,
                    "attempts": 0, "nextAttemptAt": "2026-12-08T09:15:00Z", "sentAt": null,
                    "failureCode": null, "failureReason": null, "resendable": false
                  }
                ]
              }
            }
            """;

    static final String REPLAYED_EXAMPLE = """
            {
              "code": "200 OK",
              "message": "This reference was already used: returning that list. Nothing new was issued.",
              "data": {
                "id": "6f1c2a90-3b4d-4e5f-8a9b-0c1d2e3f4a5b",
                "reference": "staff-bonus-2026-12",
                "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                "currency": "USD",
                "senderName": "Pizza Inn Head Office",
                "senderPhone": "+263782608767",
                "rowCount": 2,
                "totalValue": 45.00,
                "createdAt": "2026-12-08T09:15:00Z",
                "replayed": true,
                "counts": { "queued": 0, "sent": 2, "failed": 0 },
                "rows": [
                  {
                    "line": 2, "phone": "+263771234567", "name": "Tendai Moyo", "amount": 25.00,
                    "voucherId": "c1b7e9f0-9012-3456-0123-456789012345", "status": "SENT", "channel": "WHATSAPP",
                    "attempts": 1, "nextAttemptAt": null, "sentAt": "2026-12-08T09:15:20Z",
                    "failureCode": null, "failureReason": null, "resendable": false
                  },
                  {
                    "line": 3, "phone": "+263772345678", "name": "Rudo Chikwanha", "amount": 20.00,
                    "voucherId": "d2c8f0a1-0123-4567-1234-567890123456", "status": "SENT", "channel": "SMS",
                    "attempts": 1, "nextAttemptAt": null, "sentAt": "2026-12-08T09:15:21Z",
                    "failureCode": null, "failureReason": null, "resendable": false
                  }
                ]
              }
            }
            """;

    static final String LIST_EXAMPLE = """
            {
              "code": "200 OK",
              "message": "Voucher list retrieved",
              "data": {
                "id": "6f1c2a90-3b4d-4e5f-8a9b-0c1d2e3f4a5b",
                "reference": "staff-bonus-2026-12",
                "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                "currency": "USD",
                "senderName": "Pizza Inn Head Office",
                "senderPhone": "+263782608767",
                "rowCount": 2,
                "totalValue": 45.00,
                "createdAt": "2026-12-08T09:15:00Z",
                "replayed": false,
                "counts": { "queued": 0, "sent": 1, "failed": 1 },
                "rows": [
                  {
                    "line": 2, "phone": "+263771234567", "name": "Tendai Moyo", "amount": 25.00,
                    "voucherId": "c1b7e9f0-9012-3456-0123-456789012345", "status": "SENT", "channel": "WHATSAPP",
                    "attempts": 1, "nextAttemptAt": null, "sentAt": "2026-12-08T09:15:20Z",
                    "failureCode": null, "failureReason": null, "resendable": false
                  },
                  {
                    "line": 3, "phone": "+263772345678", "name": "Rudo Chikwanha", "amount": 20.00,
                    "voucherId": "d2c8f0a1-0123-4567-1234-567890123456", "status": "FAILED", "channel": null,
                    "attempts": 5, "nextAttemptAt": null, "sentAt": null,
                    "failureCode": "DELIVERY_FAILED",
                    "failureReason": "Not delivered after 5 attempts. Last error: WhatsApp: WhatsApp gateway rejected the message: HTTP 429; SMS: Notification API rejected SMS: HTTP 503",
                    "resendable": true
                  }
                ]
              }
            }
            """;

    static final String RESENT_EXAMPLE = """
            {
              "code": "200 OK",
              "message": "1 line(s) queued again",
              "data": {
                "requeued": 1,
                "list": {
                  "id": "6f1c2a90-3b4d-4e5f-8a9b-0c1d2e3f4a5b",
                  "reference": "staff-bonus-2026-12",
                  "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                  "currency": "USD",
                  "senderName": "Pizza Inn Head Office",
                  "senderPhone": "+263782608767",
                  "rowCount": 2,
                  "totalValue": 45.00,
                  "createdAt": "2026-12-08T09:15:00Z",
                  "replayed": false,
                  "counts": { "queued": 1, "sent": 1, "failed": 0 },
                  "rows": [
                    {
                      "line": 2, "phone": "+263771234567", "name": "Tendai Moyo", "amount": 25.00,
                      "voucherId": "c1b7e9f0-9012-3456-0123-456789012345", "status": "SENT", "channel": "WHATSAPP",
                      "attempts": 1, "nextAttemptAt": null, "sentAt": "2026-12-08T09:15:20Z",
                      "failureCode": null, "failureReason": null, "resendable": false
                    },
                    {
                      "line": 3, "phone": "+263772345678", "name": "Rudo Chikwanha", "amount": 20.00,
                      "voucherId": "d2c8f0a1-0123-4567-1234-567890123456", "status": "QUEUED", "channel": null,
                      "attempts": 0, "nextAttemptAt": "2026-12-08T10:02:00Z", "sentAt": null,
                      "failureCode": null, "failureReason": null, "resendable": false
                    }
                  ]
                }
              }
            }
            """;
}

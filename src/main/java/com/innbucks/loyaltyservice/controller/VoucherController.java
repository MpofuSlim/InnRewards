package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.PartnerVoucherCodes;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.VoucherGuessGuard;
import com.innbucks.loyaltyservice.service.VoucherService;
import com.innbucks.loyaltyservice.util.VoucherCodes;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@Slf4j
@RequestMapping("/loyalty/vouchers")
@Tag(name = "Vouchers",
     description = "Voucher lifecycle — issued directly with a money value " +
                   "and a currency; templates are retired (V45). Expiry comes from the tenant/merchant " +
                   "loyalty rules (voucherValidityDays). Each voucher carries an HMAC-SHA256 " +
                   "signature over its code (signed with `loyalty.voucher.secret`) so redemption can be " +
                   "verified offline if needed. Anti-fraud (duplicate, wrong-merchant, blocked-user, " +
                   "blocked-device, velocity) is enforced on every `/redeem`. Requires X-Tenant-Id.")
public class VoucherController {

    private final VoucherService voucherService;
    private final TenantContext tenantContext;
    private final VoucherGuessGuard guessGuard;
    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz;
    private final com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral;
    private final com.innbucks.loyaltyservice.security.VoucherCodeVisibility codeVisibility;

    // Per-caller lookup budget (2026-12-17). Setter-injected so a controller built
    // by hand in a unit test keeps working with no budget.
    private com.innbucks.loyaltyservice.service.LookupBudget lookupBudget =
            com.innbucks.loyaltyservice.service.LookupBudget.off();

    @org.springframework.beans.factory.annotation.Autowired
    public void setLookupBudget(com.innbucks.loyaltyservice.service.LookupBudget lookupBudget) {
        this.lookupBudget = lookupBudget;
    }

    public VoucherController(VoucherService voucherService,
                             TenantContext tenantContext,
                             VoucherGuessGuard guessGuard,
                             com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz,
                             com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral,
                             com.innbucks.loyaltyservice.security.VoucherCodeVisibility codeVisibility) {
        this.eligibilityDeferral = eligibilityDeferral;
        this.codeVisibility = codeVisibility;
        this.voucherService = voucherService;
        this.tenantContext = tenantContext;
        this.guessGuard = guessGuard;
        this.merchantAuthz = merchantAuthz;
    }

    @PostMapping("/issue")
    @Operation(summary = "Issue a single voucher",
            description = "Mints one voucher directly — templates are retired (V45). The body carries the " +
                          "type (SINGLE_USE — the only issuable one), the money face value " +
                          "and an optional currency (defaults to the merchant's; allowlist-validated, fail " +
                          "closed, and a non-USD currency needs an in-force exchange rate). Expiry is NOT a " +
                          "request field: it resolves from the loyalty rules — the merchant's own rule's " +
                          "voucherValidityDays, else the tenant's global rule, else the platform default. " +
                          "The caller must administer the issuing merchant (SUPER_ADMIN exempt; SHOP_ADMIN " +
                          "is pinned to the merchant in their JWT). Optionally assign it to a known " +
                          "LoyaltyUser (`assignedUserId`) or to an arbitrary phone (`assigneePhone`). " +
                          "Optionally name the SENDER (`senderName` + `senderPhone`, V46): the recipient's " +
                          "message then reads as a personal gift (\"Tawanda Mpofu sent you an InnBucks " +
                          "voucher\") and the sender's phone gets its own WhatsApp/SMS confirmation copy — " +
                          "`senderPhone` has NO default: omit it and the voucher simply has no sender and " +
                          "no confirmation copy is sent. It is never taken from the caller's own token, so " +
                          "at a till the cashier must type the CUSTOMER's number as the sender; the " +
                          "cashier is recorded separately as the issuer. " +
                          "Returns the signed voucher code the customer presents at redemption. " +
                          "DELIVERY IS ALWAYS WhatsApp first with an SMS fallback, to the voucher's " +
                          "holder — `deliveryChannel` is legacy and selects nothing (it never did); omit " +
                          "it. Send `NONE` only to suppress the send entirely.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Voucher issued",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Voucher issued", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Voucher issued successfully",
                                      "data": {
                                        "id": "c1b7e9f0-9012-3456-0123-456789012345",
                                        "code": "4829137605128368",
                                        "status": "ISSUED",
                                        "voucherType": "SINGLE_USE",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "shopId": null,
                                        "batchId": null,
                                        "campaignSource": null,
                                        "assignedUserId": "d2c8f0a1-0123-4567-1234-567890123456",
                                        "assigneePhone": "+263771234567",
                                        "assigneeName": "Sedrick Nyanyiwa",
                                        "senderName": "Tawanda Mpofu",
                                        "senderPhone": "+263782608767",
                                        "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                        "issuerPhone": "+263772000111",
                                        "issuerEmail": "shopadmin@westgate.co.zw",
                                        "usesRemaining": 1,
                                        "value": 5.0000,
                                        "currency": "USD",
                                        "baseValue": 5.0000,
                                        "issuedAt": "2026-09-17T10:30:00Z",
                                        "deliveredAt": "2026-09-17T10:30:05Z",
                                        "viewedAt": null,
                                        "redeemedAt": null,
                                        "transferredAt": null,
                                        "expiresAt": "2026-10-17T10:30:00Z",
                                        "transferredFromUserId": null,
                                        "transferredFromPhone": null,
                                        "remainingBalance": 5.0000,
                                        "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "redeemScope": "MERCHANT"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation error — missing/non-positive value, an unsupported currency, "
                            + "a currency with no in-force exchange rate, a `usageLimit` other than 1, "
                            + "`voucherType: MULTI_USE`, which is retired (`MULTI_USE_RETIRED`), or a name "
                            + "(`assigneeName`, `senderName`) with a link or web address or longer than 40 "
                            + "characters (FC-82: the names go out in a message from InnBucks' own sender), "
                            + "or an `assigneePhone` that is not a mobile number of this cell's country "
                            + "(`RECIPIENT_NOT_LOCAL_MOBILE`, 2026-12-16: the code is texted to it)",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Recipient not a local mobile", value = """
                                            {
                                              "code": "RECIPIENT_NOT_LOCAL_MOBILE",
                                              "message": "Vouchers can only be sent to a local mobile number.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Missing value", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "value": "must not be null" }
                                            }
                                            """),
                                    @ExampleObject(name = "Unsupported currency", value = """
                                            {
                                              "code": "UNSUPPORTED_CURRENCY",
                                              "message": "Currency GBP is not supported on this cell. Supported: USD, ZAR, ZWG.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "MULTI_USE is retired", value = """
                                            {
                                              "code": "MULTI_USE_RETIRED",
                                              "message": "Multi-use vouchers are no longer issued — a voucher holds its face value as a balance that can be spent across several uses. Issue it as SINGLE_USE, or issue several vouchers.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "A link in a name", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "senderName": "can't contain a link or a web address" }
                                            }
                                            """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Caller does not administer the issuing merchant "
                            + "(`NOT_MERCHANT_OWNER`), or the named `assignedUserId` belongs to "
                            + "another tenant (`CROSS_TENANT`). Branch on `code` — a "
                            + "LoyaltyException keeps its domain code in the envelope.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not merchant owner", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Merchant not found in this tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "merchant not found",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Dtos.VoucherResponse>> issue(@Valid @RequestBody Dtos.IssueVoucherRequest req) {
        Dtos.VoucherResponse data = voucherService.issue(tenantContext.requireTenantId(), req);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Voucher issued successfully", data));
    }

    @PostMapping("/issue-bulk")
    @Operation(summary = "Bulk-issue vouchers",
            description = "Mints `quantity` independent unassigned vouchers in one call — same direct shape " +
                          "as /issue (type + money value + currency; expiry from the loyalty rules), applied " +
                          "to every voucher in the batch. Each gets its own unique signed code. The caller " +
                          "must administer the issuing merchant. `quantity` is capped per request " +
                          "(`loyalty.voucher.bulk-max-quantity`, default 1000); more is a 400 " +
                          "`BULK_QUANTITY_TOO_LARGE` — split the batch into several requests.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201",
                    description = "Bulk vouchers issued",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Bulk issued", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Vouchers issued successfully",
                                      "data": [
                                        {
                                          "id": "c1b7e9f0-9012-3456-0123-456789012345",
                                          "code": "4829137605128368",
                                          "status": "ISSUED",
                                          "voucherType": "SINGLE_USE",
                                          "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "shopId": null,
                                          "batchId": "9f9f9f9f-0000-1111-2222-333333333333",
                                          "campaignSource": "spring-2026",
                                          "assignedUserId": null,
                                          "assigneePhone": null,
                                          "assigneeName": null,
                                          "senderName": null,
                                          "senderPhone": null,
                                          "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                          "issuerPhone": "+263772000111",
                                          "issuerEmail": "shopadmin@westgate.co.zw",
                                          "usesRemaining": 1,
                                          "value": 5.0000,
                                          "currency": "USD",
                                          "baseValue": 5.0000,
                                          "issuedAt": "2026-05-04T10:30:00Z",
                                          "deliveredAt": null,
                                          "viewedAt": null,
                                          "redeemedAt": null,
                                          "transferredAt": null,
                                          "expiresAt": "2026-06-03T10:30:00Z",
                                          "transferredFromUserId": null,
                                          "transferredFromPhone": null,
                                          "remainingBalance": 5.0000,
                                          "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "redeemScope": "MERCHANT"
                                        },
                                        {
                                          "id": "d2c8f0a1-0123-4567-1234-567890123456",
                                          "code": "7183502649174053",
                                          "status": "ISSUED",
                                          "voucherType": "SINGLE_USE",
                                          "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                          "shopId": null,
                                          "batchId": "9f9f9f9f-0000-1111-2222-333333333333",
                                          "campaignSource": "spring-2026",
                                          "assignedUserId": null,
                                          "assigneePhone": null,
                                          "assigneeName": null,
                                          "senderName": null,
                                          "senderPhone": null,
                                          "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                          "issuerPhone": "+263772000111",
                                          "issuerEmail": "shopadmin@westgate.co.zw",
                                          "usesRemaining": 1,
                                          "value": 5.0000,
                                          "currency": "USD",
                                          "baseValue": 5.0000,
                                          "issuedAt": "2026-05-04T10:30:00Z",
                                          "deliveredAt": null,
                                          "viewedAt": null,
                                          "redeemedAt": null,
                                          "transferredAt": null,
                                          "expiresAt": "2026-06-03T10:30:00Z",
                                          "transferredFromUserId": null,
                                          "transferredFromPhone": null,
                                          "remainingBalance": 5.0000,
                                          "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                          "redeemScope": "MERCHANT"
                                        }
                                      ]
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation error, or a quantity over the per-request cap",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Validation error", value = """
                                    {
                                      "code": "400 BAD_REQUEST",
                                      "message": "Validation failed",
                                      "data": { "quantity": "must be greater than or equal to 1" }
                                    }
                                    """),
                                    @ExampleObject(name = "Quantity over the cap", value = """
                                    {
                                      "code": "BULK_QUANTITY_TOO_LARGE",
                                      "message": "A bulk issue can create at most 1000 vouchers. Split the batch into requests of 1000 or fewer.",
                                      "data": null
                                    }
                                    """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Merchant not found in this tenant",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "merchant not found",
                                      "data": null
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<List<Dtos.VoucherResponse>>> issueBulk(@Valid @RequestBody Dtos.BulkIssueRequest req) {
        List<Dtos.VoucherResponse> data = voucherService.issueBulk(tenantContext.requireTenantId(), req);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResult.created("Vouchers issued successfully", data));
    }

    @PostMapping("/redeem")
    @Operation(summary = "Redeem a voucher at a merchant — all of it, or part of its balance",
            description = "Validates the code's signature, expiry, status, and merchant scope; checks the " +
                          "device fingerprint / IP against velocity limits; and spends the voucher's balance.\n\n" +
                          "**A till must send `amount`, `currency` and `reference`** (owner decision, " +
                          "2026-12-09) — a POS key, shop staff or a merchant admin. Any of the three missing " +
                          "or blank is 400 `Validation failed` naming the fields, before the code is looked " +
                          "at, so it never costs a guessing-lockout attempt. They stay optional for a " +
                          "CUSTOMER redeeming their own voucher in the app, which has no bill, no receipt " +
                          "number and nothing to name a currency from. Each closes a hole found in " +
                          "integration testing: no `reference` makes a timed-out retry a second use; no " +
                          "`amount` spent a USD 50 voucher on a USD 20 bill; no `currency` spent a ZWG " +
                          "voucher against a USD bill.\n\n" +
                          "**Every voucher holds a BALANCE.** Send `amount` to pay part of a bill with it: the " +
                          "voucher comes back `PARTIALLY_USED` with the rest in `remainingBalance`, and can be " +
                          "used again until that reaches zero. An `amount` at or above what is left spends " +
                          "everything that is left. An `amount` bigger than " +
                          "the balance is never refused: what is left is applied, the voucher becomes `REDEEMED`, " +
                          "and `value` says how much was actually taken off the bill — read it, never assume the " +
                          "amount you sent. `amount` is in the VOUCHER's currency (`currency` in the response): " +
                          "send the bill's `currency` with it and a voucher in another currency is refused " +
                          "(400 `CURRENCY_MISMATCH`) instead of spent. After every successful use the holder " +
                          "gets a WhatsApp (SMS fallback) saying what was used and what is left; it never " +
                          "contains the code.\n\n" +
                          "**Retries:** send a `reference` (e.g. the receipt number, unique per merchant). The " +
                          "same reference for the same voucher, from the till that made the use, returns the " +
                          "ORIGINAL result with `replayed: true` and spends nothing — even after that use " +
                          "emptied the voucher. The till that made it is the same API key or login, any key or " +
                          "login of the same shop, or, for a token that names no shop (a merchant-wide key that " +
                          "named none, a merchant admin), any till or staff member of the merchant. The same " +
                          "reference for a different voucher, or for a use a customer or another shop made, is " +
                          "409 `DUPLICATE_REFERENCE`: nothing is spent; use a new reference. Without a " +
                          "reference every call is a new use — which is why a till must send one.\n\n" +
                          "**A CUSTOMER's `reference` is their own.** It is stored as `C:<their loyalty account " +
                          "id>:<reference>` (a value over 61 characters as `C:<id>:#` and its SHA-256), so it " +
                          "never claims a till's receipt number. Their own retry still replays, and the response " +
                          "echoes the reference they sent.\n\n" +
                          "Failed attempts are recorded in `fraud_attempts`. A customer whose own session " +
                          "presents 5 unknown codes, or vouchers held by someone else, within the fraud window " +
                          "has THEIR OWN account in this program auto-blocked (only support or a SUPER_ADMIN " +
                          "lifts it) — never the `userId` sent in the body, which is recorded as a claim only. " +
                          "Refusals of the customer's own voucher (expired, revoked, spent, wrong shop, " +
                          "partial use, a blocked holder) are recorded and never count toward that block " +
                          "(2026-12-14). A staff-operated or service-to-service call blocks nobody: at a till " +
                          "the token is the shop's while the person presenting codes is a customer.\n\n" +
                          "**Guessing lockout:** 5 unknown codes (404), or codes held by someone else " +
                          "(answered to a customer with the same 404), within one minute lock the caller out of voucher " +
                          "redemption for 30 minutes (429 `VOUCHER_ATTEMPTS_LOCKED`). Keyed on the " +
                          "caller's own token — a customer's phone, a staff member's account — so one " +
                          "cashier's lock never blocks another till. Attempts still in flight use the " +
                          "same budget, so a burst of parallel requests cannot outrun it. A code the " +
                          "check digit shows was mistyped (400 `VOUCHER_CODE_MISTYPED`), or an expired, " +
                          "revoked or spent voucher, or one at the wrong shop — presented by its holder " +
                          "or by staff — never counts, and neither does a replay or a " +
                          "`DUPLICATE_REFERENCE`. A successful redemption does not reset the count.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Voucher used. `value` is what came off this bill; `remainingBalance` "
                            + "what the voucher has left. `replayed: true` means this is the stored result of an "
                            + "earlier call with the same `reference` — nothing was spent this time.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Partial use", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Voucher redeemed successfully",
                                              "data": {
                                                "redemptionId": "e3d9a1b2-1234-5678-2345-678901234567",
                                                "voucherId": "c1b7e9f0-9012-3456-0123-456789012345",
                                                "status": "PARTIALLY_USED",
                                                "usesRemaining": 1,
                                                "value": 20.0000,
                                                "redeemedAt": "2026-05-04T14:00:00Z",
                                                "remainingBalance": 30.0000,
                                                "currency": "USD",
                                                "reference": "TILL3-RCPT-88412",
                                                "replayed": false
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Balance spent (bill bigger than the balance)", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Voucher redeemed successfully",
                                              "data": {
                                                "redemptionId": "f4e0b2c3-2345-6789-3456-789012345678",
                                                "voucherId": "c1b7e9f0-9012-3456-0123-456789012345",
                                                "status": "REDEEMED",
                                                "usesRemaining": 0,
                                                "value": 30.0000,
                                                "redeemedAt": "2026-05-06T09:12:00Z",
                                                "remainingBalance": 0.0000,
                                                "currency": "USD",
                                                "reference": "TILL3-RCPT-88530",
                                                "replayed": false
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Replayed retry", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Voucher redeemed successfully",
                                              "data": {
                                                "redemptionId": "e3d9a1b2-1234-5678-2345-678901234567",
                                                "voucherId": "c1b7e9f0-9012-3456-0123-456789012345",
                                                "status": "PARTIALLY_USED",
                                                "usesRemaining": 1,
                                                "value": 20.0000,
                                                "redeemedAt": "2026-05-04T14:00:00Z",
                                                "remainingBalance": 30.0000,
                                                "currency": "USD",
                                                "reference": "TILL3-RCPT-88412",
                                                "replayed": true
                                              }
                                            }
                                            """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation error; VOUCHER_CODE_MISTYPED — a 16-digit code whose check "
                            + "digit shows a wrong digit, two neighbours swapped, or a digit dropped or doubled "
                            + "(worked out from the code alone, so it says nothing about which vouchers exist, "
                            + "and it never counts toward the lockout: ask the customer to read it again; "
                            + "a legacy 12-character code has no check digit, so its typos come back as a "
                            + "counted 404); AMOUNT_PRECISION — an `amount` with fractions of a cent; "
                            + "CURRENCY_MISMATCH — the `currency` sent is not the voucher's (`data.currency` "
                            + "names the voucher's; nothing was spent); MERCHANT_INACTIVE — the redeeming "
                            + "merchant has been switched off, or SHOP_INACTIVE — the till's own shop has "
                            + "(owner decision, 2026-12-14: a switched-off merchant or shop takes no voucher, "
                            + "as the Super app's \"where can I spend this?\" list shows; the same codes and "
                            + "words as the till checkout; nothing is spent, it never counts toward the "
                            + "lockout or the fraud block, and a retry of a use made before the switch-off "
                            + "still replays it); or "
                            + "EXPIRED — past the voucher's expiresAt (whatever balance it had expires with it). Bean "
                            + "validation always answers `Validation failed` with the offending fields "
                            + "in `data`; the field name is never in `message`. On EXPIRED the voucher "
                            + "is also moved to the EXPIRED status, and that lands BEFORE this response "
                            + "is written: the flip runs in a post-rollback listener inside the same "
                            + "server-side call, so a client that re-reads the voucher on receiving this "
                            + "error already sees EXPIRED. The flip is also idempotent — it only ever "
                            + "moves a still-live voucher whose deadline has genuinely passed — so a "
                            + "concurrent redemption or revocation is never overwritten.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Validation error", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "code": "must not be blank" }
                                            }
                                            """),
                                    @ExampleObject(name = "A till left out amount, currency or reference", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": {
                                                "amount": "amount is required",
                                                "currency": "currency is required",
                                                "reference": "reference is required"
                                              }
                                            }
                                            """),
                                    @ExampleObject(name = "Amount with fractions of a cent", value = """
                                            {
                                              "code": "AMOUNT_PRECISION",
                                              "message": "A redemption amount cannot carry fractions of a cent.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Bill in another currency", value = """
                                            {
                                              "code": "CURRENCY_MISMATCH",
                                              "message": "This voucher is in ZWG, not USD.",
                                              "data": { "currency": "ZWG" }
                                            }
                                            """),
                                    @ExampleObject(name = "Merchant switched off", value = """
                                            {
                                              "code": "MERCHANT_INACTIVE",
                                              "message": "merchant is not active; no loyalty operations will run",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "The till's shop switched off", value = """
                                            {
                                              "code": "SHOP_INACTIVE",
                                              "message": "This shop isn't accepting purchases right now.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Mistyped code", value = """
                                            {
                                              "code": "VOUCHER_CODE_MISTYPED",
                                              "message": "That voucher code doesn't look right. Please check it and try again.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Expired", value = """
                                            {
                                              "code": "EXPIRED",
                                              "message": "This voucher has expired.",
                                              "data": null
                                            }
                                            """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "No voucher with this code in the tenant, or (to a customer) a voucher "
                            + "that is not theirs: one answer, so a customer cannot tell the two apart. "
                            + "Counts toward the guessing lockout.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "voucher not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = """
                            Rejected. Branch on `code`; `message` is customer-safe prose a cashier can \
                            read aloud.
                            * `BAD_SIGNATURE` — tampered code.
                            * `WRONG_MERCHANT` — not valid at this merchant.
                            * A customer bearer redeeming a voucher that is not theirs gets the \
                            unknown code's 404, word for word (2026-12-17; it was 403 \
                            `NOT_VOUCHER_OWNER`, which said the code exists). Never a staff caller's \
                            answer. Counts toward the guessing lockout, like an unknown code.
                            * `NOT_MERCHANT_OWNER` — the caller does not administer the merchant it \
                            named. Only reachable for a caller whose token carries no `merchantId` \
                            claim; a claim-pinned caller cannot name another merchant at all.
                            * `USER_BLOCKED` / `USER_PENDING` / `USER_INACTIVE` — the state of the \
                            voucher HOLDER's account, resolved from the voucher. Sending `userId` \
                            cannot relax these and omitting it cannot skip them.""",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Wrong merchant", value = """
                                    {
                                      "code": "WRONG_MERCHANT",
                                      "message": "This voucher can't be redeemed at this shop.",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "REVOKED (cancelled by an operator — checked FIRST, so a voucher revoked "
                            + "after its last use reports REVOKED rather than ALREADY_REDEEMED); "
                            + "ALREADY_REDEEMED (its balance is spent — a voucher is worth its face value once "
                            + "in total, across all its uses); or DUPLICATE_REFERENCE (the `reference` already "
                            + "names a successful use of a DIFFERENT voucher at this merchant, or a use of this "
                            + "voucher that a customer or another shop's till made: nothing is spent, use a new "
                            + "reference — a till's retry of its OWN use, under another key or login of the same "
                            + "shop included, is a 200 replay, never this); or PARTNER_VOUCHER (2026-12-14: "
                            + "the voucher's holder, on their own customer session, redeeming a voucher bought "
                            + "through a partner service, which is spent only there; not recorded as fraud "
                            + "evidence, not a counted guess. Anyone else presenting a partner voucher gets the "
                            + "unknown-code 404, as before).",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Partner voucher, redeemed in the app by its holder", value = """
                                            {
                                              "code": "PARTNER_VOUCHER",
                                              "message": "This voucher can only be used through the partner service it was bought on, not here.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Already redeemed", value = """
                                            {
                                              "code": "ALREADY_REDEEMED",
                                              "message": "This voucher has already been fully redeemed.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Reference used for another voucher", value = """
                                            {
                                              "code": "DUPLICATE_REFERENCE",
                                              "message": "This reference was already used for another voucher redemption.",
                                              "data": null
                                            }
                                            """)}
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "VOUCHER_ATTEMPTS_LOCKED — this caller presented 5 unknown or not-theirs "
                            + "codes within a minute and is locked out of voucher redemption for 30 minutes "
                            + "from the attempt that tripped it, never extended by attempts made while locked; "
                            + "or they have as many attempts in flight at once as misses left, and must wait "
                            + "for one to finish (at most a minute). A CORRECT code is refused too until it "
                            + "ends. `Retry-After` (seconds) and `data.retryAfterSeconds` both say how long "
                            + "is left.",
                    headers = @io.swagger.v3.oas.annotations.headers.Header(name = "Retry-After",
                            description = "Seconds until the caller may try again",
                            schema = @Schema(type = "integer", example = "1800")),
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Locked out", value = """
                                    {
                                      "code": "VOUCHER_ATTEMPTS_LOCKED",
                                      "message": "Too many incorrect voucher codes were tried. Please wait and try again later.",
                                      "data": { "retryAfterSeconds": 1800 }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('CUSTOMER','SHOP_USER','SHOP_ADMIN','MERCHANT_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Dtos.RedemptionResponse>> redeem(@Valid @RequestBody Dtos.RedeemVoucherRequest req) {
        // Everything, tenant resolution included, runs INSIDE the guarded
        // attempt: a slot is reserved before any lookup (a locked caller
        // learns nothing, holds no row lock, and cannot outrun the count with
        // parallel requests), and settled once the transaction has rolled back.
        // The attempt that trips the lock keeps its own 404/403; the next one
        // gets the 429.
        //
        // The eligibility deferral sits INSIDE the attempt: a holder whose V44
        // check is deferred rolls back, is asked about once with the voucher's
        // row lock released, and is replayed — all within this ONE reserved
        // slot, settled once. The deferral itself is never a miss (it is not a
        // VoucherCodeGuessException), so only the replay's outcome counts.
        requireTillFields(req);
        Dtos.RedemptionResponse data = guessGuard.attempt(() -> {
            UUID tenantId = tenantContext.requireTenantId();
            UUID merchantId = CallerDetails.resolveMerchantId(req.merchantId());
            return eligibilityDeferral.run(() -> voucherService.redeemIdempotent(tenantId, merchantId, req));
        });
        return ResponseEntity.ok(ApiResult.ok("Voucher redeemed successfully", data));
    }

    /**
     * {@code amount}, {@code currency} and {@code reference} are REQUIRED of a
     * TILL — a POS key, shop staff or a merchant admin — and stay optional for
     * a CUSTOMER redeeming their own voucher in the app (owner decision,
     * 2026-12-09). Each one closes a hole that an integrator hit in testing:
     *
     * <ul>
     *   <li>no {@code reference} means every call is a new use, so a retry
     *       after a timeout spends the voucher a SECOND time. Full-voucher use
     *       hid that (the retry met ALREADY_REDEEMED); partial use does not,
     *       and nothing in the data tells a double spend from a genuine second
     *       visit;</li>
     *   <li>no {@code amount} means "spend the whole voucher", which a till did
     *       on a smaller bill: a USD 50 voucher consumed by a USD 20 sale, the
     *       customer losing the difference;</li>
     *   <li>no {@code currency} leaves nothing for the mismatch check to
     *       compare, so a ZWG voucher was spent against a USD bill.</li>
     * </ul>
     *
     * <p>It is NOT a bean-validation annotation on the record, because the same
     * record serves the customer app, the partner API, the staging public
     * surface and the purchase-order path. An annotation is caller-agnostic and
     * would refuse a customer who has no bill, no receipt number and nothing to
     * name a currency from. {@code CallerDetails.isPlainCustomer()} is the same
     * test {@code TenantContext} and {@code requireCallerMayRedeemFor} use, so
     * a mixed CUSTOMER+staff token counts as a till.
     *
     * <p>It runs BEFORE {@code guessGuard.attempt}, so a malformed request
     * never reserves a guess slot: a till that forgets a field must not be able
     * to spend its own lockout budget, and the refusal says nothing about
     * whether the code exists. The envelope is byte-identical to a bean
     * validation failure ({@code 400 BAD_REQUEST} / "Validation failed" /
     * field-to-message map), so a client has one render path for "your request
     * is missing fields".
     */
    private static void requireTillFields(Dtos.RedeemVoucherRequest req) {
        if (CallerDetails.isPlainCustomer()) {
            return;
        }
        Map<String, String> missing = new LinkedHashMap<>();
        if (req.amount() == null) {
            missing.put("amount", "amount is required");
        }
        if (req.currency() == null || req.currency().isBlank()) {
            missing.put("currency", "currency is required");
        }
        if (req.reference() == null || req.reference().isBlank()) {
            missing.put("reference", "reference is required");
        }
        if (!missing.isEmpty()) {
            throw new LoyaltyDataException(HttpStatus.BAD_REQUEST, "400 BAD_REQUEST",
                    "Validation failed", missing);
        }
    }

    @PostMapping("/{id}/transfer")
    @Operation(summary = "Transfer a voucher to another customer (ONE hop only)",
            description = """
                    Hands the voucher to another customer. The recipient becomes the new assignee and \
                    redeems it as their own.

                    **A voucher can only be transferred ONCE.** The lifecycle is issued → transferred → \
                    redeemed; a voucher that has already changed hands is refused with \
                    `VOUCHER_ALREADY_TRANSFERRED`. This keeps a voucher from becoming a bearer instrument \
                    that circulates and can be sold on — the merchant is billed for issuing it and needs \
                    the link between who was given the incentive and who redeems it to survive.

                    Only an **unused, live** voucher moves: `ISSUED` or `VIEWED`. \
                    `PARTIALLY_USED` is refused along with the terminal states — the original holder has \
                    already consumed part of the value, and splitting the rest across two people makes the \
                    redemption trail ambiguous. An expired voucher is refused too.

                    The **caller must be the current holder** (a CUSTOMER whose JWT phone matches the \
                    assignee). SUPER_ADMIN, and a MERCHANT_ADMIN / SHOP_ADMIN of the voucher's own \
                    merchant, may transfer on a customer's behalf for support — but never to their own \
                    phone (`STAFF_RECIPIENT`). A SHOP_USER (cashier) cannot transfer at all.

                    Send exactly one of `toUserId` or `toPhone`. An unknown `toPhone` is auto-enrolled as a \
                    PENDING loyalty user, so you can pass a voucher to someone who hasn't signed up yet — \
                    it becomes redeemable once they register.

                    The pre-expiry warning is reset on transfer so the NEW holder gets their own warning; \
                    the delivered/viewed timestamps are left as history.""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Voucher transferred — the response shows the NEW assignee. `code` is "
                            + "ALWAYS null: the transfer rotates the voucher's code and deliberately "
                            + "withholds it from the caller (the sender), or the rotation would be "
                            + "pointless. The recipient reads the new code in-app as the voucher's new "
                            + "assignee, and receives it by WhatsApp/SMS.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Transferred", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Voucher transferred successfully",
                                      "data": {
                                        "id": "9f8e7d6c-5b4a-3210-fedc-ba9876543210",
                                        "code": null,
                                        "status": "VIEWED",
                                        "voucherType": "SINGLE_USE",
                                        "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                        "shopId": null,
                                        "batchId": null,
                                        "campaignSource": null,
                                        "assignedUserId": "66666666-7777-8888-9999-000000000000",
                                        "assigneePhone": "+263771234567",
                                        "assigneeName": "Sedrick Nyanyiwa",
                                        "senderName": "Tawanda Mpofu",
                                        "senderPhone": "+263782608767",
                                        "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                        "issuerPhone": "+263772000111",
                                        "issuerEmail": "shopadmin@westgate.co.zw",
                                        "usesRemaining": 1,
                                        "value": 10.0000,
                                        "currency": "USD",
                                        "baseValue": 10.0000,
                                        "issuedAt": "2026-08-20T09:00:00Z",
                                        "deliveredAt": "2026-08-20T09:00:05Z",
                                        "viewedAt": "2026-08-21T09:00:00Z",
                                        "redeemedAt": null,
                                        "transferredAt": "2026-08-20T10:00:00Z",
                                        "expiresAt": "2027-08-20T09:00:00Z",
                                        "transferredFromUserId": "44444444-4444-4444-4444-444444444444",
                                        "transferredFromPhone": "+263779999888",
                                        "remainingBalance": 10.0000,
                                        "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                        "redeemScope": "MERCHANT"
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Already transferred (`VOUCHER_ALREADY_TRANSFERRED`), not in a "
                            + "transferable state (`VOUCHER_NOT_TRANSFERABLE`), expired "
                            + "(`VOUCHER_EXPIRED`), sending to yourself (`SELF_TRANSFER`), neither / "
                            + "both of toUserId and toPhone supplied (`RECIPIENT_REQUIRED`), or a `toPhone` "
                            + "that is not a mobile number of this cell's country "
                            + "(`RECIPIENT_NOT_LOCAL_MOBILE`, 2026-12-16; checked before anything changes).",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Already transferred once", value = """
                                            {
                                              "code": "VOUCHER_ALREADY_TRANSFERRED",
                                              "message": "This voucher has already been transferred once and can't be passed on again.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Not transferable", value = """
                                            {
                                              "code": "VOUCHER_NOT_TRANSFERABLE",
                                              "message": "Only an unused voucher can be transferred (this one is REDEEMED).",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Recipient missing or ambiguous", value = """
                                            {
                                              "code": "RECIPIENT_REQUIRED",
                                              "message": "supply exactly one of toUserId or toPhone",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Recipient not a local mobile", value = """
                                            {
                                              "code": "RECIPIENT_NOT_LOCAL_MOBILE",
                                              "message": "Vouchers can only be sent to a local mobile number.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "The voucher belongs to another tenant (`CROSS_TENANT`), an admin does not "
                            + "administer the voucher's merchant (`NOT_MERCHANT_OWNER`), or an admin tried "
                            + "to send a customer's voucher to their own phone (`STAFF_RECIPIENT`). A "
                            + "SHOP_USER token is refused outright (Spring Security's plain 403) — a cashier "
                            + "cannot move a customer's voucher. A customer naming a voucher that is not "
                            + "theirs gets the 404 below, never a 403 (2026-12-17).",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Admin of another merchant", value = """
                                            {
                                              "code": "NOT_MERCHANT_OWNER",
                                              "message": "You can only act on merchants you administer.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Staff sending it to themselves", value = """
                                            {
                                              "code": "STAFF_RECIPIENT",
                                              "message": "Staff can't transfer a customer's voucher to their own phone.",
                                              "data": null
                                            }
                                            """)
                            }
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "No voucher with this id, or (to a customer) a voucher that is not theirs, "
                            + "in any tenant: one answer, checked before the tenant and the voucher's kind, so "
                            + "a customer cannot tell the two apart (2026-12-17).",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found, or not yours", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "voucher not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "Staff only (never a customer moving their own voucher, never SUPER_ADMIN): "
                            + "the caller has transferred the most customer vouchers allowed in the cell's "
                            + "window (24 hours, 50 by default, counted per account). `Retry-After` and "
                            + "`data.retryAfterSeconds` say when the window ends. Enforced for the Foundry "
                            + "portal's staff and shop-pinned staff.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Too many staff transfers", value = """
                                    {
                                      "code": "TRANSFER_LIMIT_EXCEEDED",
                                      "message": "You've transferred the most customer vouchers allowed in 24 hours. Ask a super admin to transfer this one.",
                                      "data": { "retryAfterSeconds": 3600 }
                                    }
                                    """)
                    )
            )
    })
    // No SHOP_USER, deliberately: transfer re-points a voucher's code at whoever
    // the caller names, so a cashier holding it could send any customer's
    // voucher in the tenant to an accomplice. The holder transfers their own
    // (CUSTOMER), and an admin of the voucher's merchant may act for them.
    @PreAuthorize("hasAnyRole('CUSTOMER','SHOP_ADMIN','MERCHANT_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Dtos.VoucherResponse>> transfer(
            @PathVariable UUID id,
            @Valid @RequestBody Dtos.VoucherTransferRequest req) {
        java.util.UUID tenantId = tenantContext.requireTenantId();
        // A staff transfer to the caller's own phone is refused with STAFF_RECIPIENT
        // evidence; written once the transfer's transaction has ended (2026-12-09).
        Dtos.VoucherResponse data = com.innbucks.loyaltyservice.service.FraudEvidence.run(
                () -> voucherService.transfer(tenantId, id, req));
        return ResponseEntity.ok(ApiResult.ok("Voucher transferred successfully", data));
    }

    @PostMapping("/{id}/revoke")
    @Operation(summary = "Revoke an issued voucher",
            description = "Marks the voucher REVOKED so it can no longer be redeemed. Use for fraud, " +
                          "support refunds, or when a customer reports their code stolen. Revoke does NOT " +
                          "inspect the current status — an already-redeemed voucher is simply set to " +
                          "REVOKED. A voucher the customer PAID for (a paid purchase order) that still " +
                          "held value is revoked as asked, and its holder is told by SMS (without the " +
                          "code) to contact the business or InnBucks support.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Voucher revoked",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Revoked", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Voucher revoked successfully",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Voucher not found",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not found", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "voucher not found",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "The voucher belongs to a merchant the caller does not administer "
                            + "(NOT_MERCHANT_OWNER) or to another tenant (CROSS_TENANT). A SHOP_ADMIN is "
                            + "pinned to its token's merchant and a MERCHANT_ADMIN to its organization's "
                            + "merchants; SUPER_ADMIN is exempt. Note revoke does NOT reject an "
                            + "already-redeemed voucher — it simply sets the status to REVOKED.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not your merchant", value = """
                                    {
                                      "code": "NOT_MERCHANT_OWNER",
                                      "message": "You can only act on merchants you administer.",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "The caller has revoked the most vouchers allowed in the cell's window (24 "
                            + "hours, 50 by default, counted per account; SUPER_ADMIN is never counted). "
                            + "`Retry-After` and `data.retryAfterSeconds` say when the window ends. Enforced "
                            + "for the Foundry portal's merchant admins. **A shop-pinned SHOP_ADMIN (a till's "
                            + "supervisor, POS guide v2.6 §10.2) only gets it once the host enforces it with a "
                            + "guide update**: by default it is counted, never refused.",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Too many revokes", value = """
                                    {
                                      "code": "REVOKE_LIMIT_EXCEEDED",
                                      "message": "You've revoked the most vouchers allowed in 24 hours. Ask a super admin to revoke this one.",
                                      "data": { "retryAfterSeconds": 3600 }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Void>> revoke(@PathVariable UUID id) {
        voucherService.revoke(tenantContext.requireTenantId(), id);
        return ResponseEntity.ok(ApiResult.ok("Voucher revoked successfully", null));
    }

    @PostMapping("/codes/{code}/viewed")
    @Operation(summary = "Mark a voucher as viewed by the customer",
            description = "Read receipt — call this when the customer's app displays the voucher. " +
                          "Used by analytics to measure delivery-to-view conversion. No tenant header required " +
                          "since the code itself identifies the tenant. An unrecognised code is a no-op 200, " +
                          "not a 404 — but for a customer it counts toward the voucher guessing lockout, " +
                          "so call this only for a code the customer actually holds.\n\n" +
                          "Who records a view: the voucher's holder, SUPER_ADMIN, and staff of the voucher's own " +
                          "merchant (a till or supervisor by the merchant on its token, a merchant admin by its " +
                          "business). A partner voucher: its holder and SUPER_ADMIN only. Staff calling for " +
                          "another merchant's voucher (or a partner voucher) get the same 200 an unknown code " +
                          "gets, and nothing is recorded.\n\n" +
                          "A customer calling for a voucher that is not theirs gets that same 200 too, nothing " +
                          "recorded, and it counts toward the guessing lockout like an unknown code (2026-12-17; " +
                          "it was 403 `NOT_VOUCHER_OWNER`, which said the code exists). There is deliberately " +
                          "no 403 and no 404 here.")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "View recorded",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "View recorded", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Voucher view recorded",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "VOUCHER_ATTEMPTS_LOCKED — the caller's voucher-guessing lockout, shared "
                            + "with /redeem: 5 counted misses within a minute on either endpoint lock both for "
                            + "30 minutes, and attempts in flight use the same budget. `Retry-After` (seconds) "
                            + "and `data.retryAfterSeconds` both say how long is left.",
                    headers = @io.swagger.v3.oas.annotations.headers.Header(name = "Retry-After",
                            description = "Seconds until the caller may try again",
                            schema = @Schema(type = "integer", example = "1800")),
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Locked out", value = """
                                    {
                                      "code": "VOUCHER_ATTEMPTS_LOCKED",
                                      "message": "Too many incorrect voucher codes were tried. Please wait and try again later.",
                                      "data": { "retryAfterSeconds": 1800 }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('CUSTOMER','SHOP_USER','SHOP_ADMIN','MERCHANT_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<Void>> markViewed(
            @io.swagger.v3.oas.annotations.Parameter(example = "4829137605128368",
                    description = "The voucher code — send the raw value from the API. Grouped input is "
                            + "accepted if its spaces are URL-encoded as %20 (a '+' in a path is a literal "
                            + "plus, not a space, and will not match).")
            @PathVariable String code) {
        // Shares the redeem lockout. A customer's unknown code, and since
        // 2026-12-17 a real code someone else holds, are both a silent 200 and
        // both counted from the result (markViewed answers false for either),
        // so the answer says nothing about which codes exist and a guess costs. Staff are not counted for an unknown code — they get
        // a 200 either way, so there is nothing to learn — and neither is a
        // code the check digit says was mistyped, which reveals nothing.
        boolean staff = VoucherGuessGuard.isStaffCaller();
        boolean mistyped = VoucherCodes.isMistypedNumeric(VoucherCodes.normalize(code));
        guessGuard.attempt(() -> voucherService.markViewed(code),
                found -> !found && !staff && !mistyped);
        return ResponseEntity.ok(ApiResult.ok("Voucher view recorded", null));
    }

    @GetMapping("/users/by-phone/{phoneNumber}/active")
    @Operation(summary = "List a phone's active vouchers in the caller's tenant",
            description = "Returns every voucher in an active state (ISSUED, VIEWED, " +
                          "PARTIALLY_USED) attached to the given phone's LoyaltyUser **within the tenant on " +
                          "the request** (X-Tenant-Id required). Powers the SuperApp \"my vouchers\" wallet " +
                          "view. Results are strictly tenant-scoped — a phone that also holds vouchers under " +
                          "another tenant will never surface them here. " +
                          "CUSTOMER callers can only request their own phone (JWT phoneNumber claim must " +
                          "match the path); MERCHANT_ADMIN / SHOP_ADMIN / SUPER_ADMIN can look up any phone " +
                          "for support, but only ever see their own tenant's vouchers. A MERCHANT_ADMIN or " +
                          "SHOP_ADMIN sees the `code` only of vouchers of a merchant it administers: another " +
                          "merchant's voucher in the tenant is listed with `code` null (its value and expiry " +
                          "still shown). SUPER_ADMIN sees every code. A SHOP_USER (cashier) " +
                          "can look up any phone in the tenant but gets every `code` as null: the till " +
                          "sees that the customer holds a voucher, never the code that spends it. The " +
                          "customer reads their code out from their own WhatsApp/SMS/app. A SHOP_USER " +
                          "looking up the number on its own account gets no codes either: a staff phone " +
                          "is typed in by whoever created the account, so only a customer session proves one."
                    + PartnerVoucherCodes.DOC
                    + " (A SHOP_USER gets neither: its view is unchanged.)")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Active vouchers returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Active vouchers", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Active vouchers retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "c1b7e9f0-9012-3456-0123-456789012345",
                                            "code": "4829137605128368",
                                            "status": "ISSUED",
                                            "voucherType": "SINGLE_USE",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "shopId": null,
                                            "batchId": null,
                                            "campaignSource": null,
                                            "assignedUserId": "d2c8f0a1-0123-4567-1234-567890123456",
                                            "assigneePhone": "+263771234567",
                                            "assigneeName": "Sedrick Nyanyiwa",
                                            "senderName": "Tawanda Mpofu",
                                            "senderPhone": "+263782608767",
                                            "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                            "issuerPhone": "+263772000111",
                                            "issuerEmail": "shopadmin@westgate.co.zw",
                                            "usesRemaining": 1,
                                            "value": 5.0000,
                                            "currency": "USD",
                                            "baseValue": 5.0000,
                                            "issuedAt": "2026-05-04T10:30:00Z",
                                            "deliveredAt": "2026-05-04T10:30:05Z",
                                            "viewedAt": null,
                                            "redeemedAt": null,
                                            "transferredAt": null,
                                            "expiresAt": "2026-06-03T10:30:00Z",
                                            "transferredFromUserId": null,
                                            "transferredFromPhone": null,
                                            "remainingBalance": 5.0000,
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "redeemScope": "MERCHANT"
                                          }
                                        ],
                                        "page": 0,
                                        "size": 20,
                                        "totalElements": 1,
                                        "totalPages": 1,
                                        "first": true,
                                        "last": true
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Missing X-Tenant-Id / X-Tenant-Code header",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "MISSING_TENANT",
                                      "message": "X-Tenant-Id or X-Tenant-Code header is required",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "CUSTOMER tried to read another customer's vouchers, or the caller is not a member of the tenant",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "NOT_PHONE_OWNER",
                                      "message": "you can only view vouchers for your own phone",
                                      "data": null
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "This staff or till caller has looked up more phones than its hourly or daily "
                            + "budget allows. ONLY when the host enforces it: a POS key's budget ships in watch "
                            + "mode (refuses nothing); a person's staff token is enforced. A customer reading "
                            + "their own phone is never counted. `Retry-After` says when the window ends.",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(name = "Lookup budget used up", value = """
                                    {
                                      "code": "LOOKUP_LIMIT_EXCEEDED",
                                      "message": "Too many customer lookups from this account. Please try again later.",
                                      "data": { "retryAfterSeconds": 1740 }
                                    }
                                    """)
                    )
            )
    })
    @PreAuthorize("hasAnyRole('CUSTOMER','SHOP_USER','SHOP_ADMIN','MERCHANT_ADMIN','SUPER_ADMIN')")
    public ResponseEntity<ApiResult<PageResponse<Dtos.VoucherResponse>>> activeForPhone(@PathVariable String phoneNumber,
                                                                                       @ParameterObject Pageable pageable) {
        // Gate 1 — tenant scope. X-Tenant-Id is required and TenantContext
        // enforces the caller's membership of it, exactly like GET
        // /users/{id}/transactions. This is what stops a cashier/admin in one
        // tenant from enumerating a customer's vouchers in another tenant: the
        // lookup below is scoped to this tenant only.
        UUID tenantId = tenantContext.requireTenantId();
        // Gate 2 — identity. CUSTOMER may only ask for their own phone (matches
        // the wallet-owner pattern in /users/{id}/transactions and
        // TransferService). Staff roles bypass this owner check for support /
        // ops, but stay bounded to their tenant by the scoped query above.
        PhoneVoucherView view = requireCallerMayListPhoneVouchers(phoneNumber);
        // Gate 2b — the per-caller lookup budget (2026-12-17). A customer reads
        // only their own phone and is not counted; staff and tills are.
        lookupBudget.spend(com.innbucks.loyaltyservice.service.LookupBudget.Lookup.VOUCHERS_BY_PHONE);
        Page<Dtos.VoucherResponse> page = voucherService.activeForPhone(tenantId, phoneNumber, pageable);
        // Gate 3 — the CODE. A cashier sees that a customer holds a voucher, its
        // value and its expiry, never the code that spends it. The code is a
        // bearer credential and redeem accepts it from any till of the merchant,
        // so a code a SHOP_USER can read is a voucher that SHOP_USER can spend
        // without the customer present. At the till the customer supplies it
        // from their own WhatsApp/SMS/app, which is the only proof they are there.
        // Nor a partner voucher's last 4 (FC-79): what a till reads stays as POS
        // guide v2.4 documents it, and a till cannot take a partner voucher.
        if (view == PhoneVoucherView.WITHOUT_CODES) {
            page = page.map(Dtos.VoucherResponse::withoutCodeOrLast4);
        }
        // Gate 4 — ANOTHER merchant's code (FC-79). The list covers the whole
        // tenant, and a tenant can hold merchants of several businesses: a
        // merchant or shop admin sees only its own merchants' codes. The
        // caller's own PROVEN phone keeps every code. (A PARTNER voucher's code
        // was already withheld by the mapper from everyone but SUPER_ADMIN and
        // its holder, with its last 4 in its place.)
        if (view == PhoneVoucherView.WITH_CODES) {
            page = codeVisibility.onPhoneList(tenantId, phoneNumber, page);
        }
        PageResponse<Dtos.VoucherResponse> data = PageResponse.from(page);
        return ResponseEntity.ok(ApiResult.ok("Active vouchers retrieved successfully", data));
    }

    /** What a phone-keyed voucher read may show the caller. */
    enum PhoneVoucherView { WITH_CODES, WITHOUT_CODES }

    /**
     * Authz gate for phone-keyed reads. Mirrors UserService.requireCallerOwnsOrIsAdmin
     * but works directly off a phone string (the phone-keyed wallet endpoints don't
     * have a LoyaltyUser handy at the call site).
     *
     * <p>Order matters. The caller's own PROVEN phone (a plain customer session,
     * FC-77) is checked first and sees its own codes; a staff token's phone claim
     * proves nothing, so a cashier looking up "their own" number is treated like
     * any other caller. SUPER_ADMIN, MERCHANT_ADMIN and SHOP_ADMIN get the list
     * WITH codes, which the handler then narrows: another merchant's code is
     * withheld ({@code VoucherCodeVisibility}, FC-79), and a partner voucher's
     * code reaches only SUPER_ADMIN and its holder (the mapper). A SHOP_USER (a
     * cashier or a POS key) gets the list with every code removed. Anyone else is
     * refused.
     */
    static PhoneVoucherView requireCallerMayListPhoneVouchers(String phoneNumber) {
        // The rule is AccessPolicy's: the caller's PROVEN phone (FC-77), else
        // the staff roles; a cashier's typed account phone proves nothing.
        return switch (com.innbucks.loyaltyservice.security.AccessPolicy.phoneVoucherAccess(phoneNumber)) {
            case WITH_CODES -> PhoneVoucherView.WITH_CODES;
            case WITHOUT_CODES -> PhoneVoucherView.WITHOUT_CODES;
        };
    }

    @GetMapping
    @Operation(summary = "Find vouchers by status",
            description = "Operator/merchant query: list every voucher in the given status across the tenant. " +
                          "Common statuses: ISSUED, PARTIALLY_USED, REDEEMED, EXPIRED, REVOKED."
                    + ReportsPermissions.DOC_CODES_WITHHELD
                    + " For that caller `sort=code` is refused (400)."
                    + PartnerVoucherCodes.DOC)
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Vouchers returned",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "By status", value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Vouchers retrieved successfully",
                                      "data": {
                                        "content": [
                                          {
                                            "id": "c1b7e9f0-9012-3456-0123-456789012345",
                                            "code": "4829137605128368",
                                            "status": "ISSUED",
                                            "voucherType": "SINGLE_USE",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "shopId": null,
                                            "batchId": null,
                                            "campaignSource": null,
                                            "assignedUserId": "d2c8f0a1-0123-4567-1234-567890123456",
                                            "assigneePhone": "+254700000000",
                                            "assigneeName": "Sedrick Nyanyiwa",
                                            "senderName": "Tawanda Mpofu",
                                            "senderPhone": "+263782608767",
                                            "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                            "issuerPhone": "+263772000111",
                                            "issuerEmail": "shopadmin@westgate.co.zw",
                                            "usesRemaining": 1,
                                            "value": 5.0000,
                                            "currency": "USD",
                                            "baseValue": 5.0000,
                                            "issuedAt": "2026-05-04T10:30:00Z",
                                            "deliveredAt": "2026-05-04T10:30:05Z",
                                            "viewedAt": null,
                                            "redeemedAt": null,
                                            "transferredAt": null,
                                            "expiresAt": "2026-06-03T10:30:00Z",
                                            "transferredFromUserId": null,
                                            "transferredFromPhone": null,
                                            "remainingBalance": 5.0000,
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "redeemScope": "MERCHANT"
                                          },
                                          {
                                            "id": "f4eab2c3-2345-6789-3456-789012345678",
                                            "code": "5630219487361501",
                                            "status": "ISSUED",
                                            "voucherType": "SINGLE_USE",
                                            "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                            "shopId": null,
                                            "batchId": null,
                                            "campaignSource": null,
                                            "assignedUserId": null,
                                            "assigneePhone": "+254711111111",
                                            "assigneeName": "Sedrick Nyanyiwa",
                                            "senderName": "Tawanda Mpofu",
                                            "senderPhone": "+263782608767",
                                            "issuerUserId": "77777777-7777-7777-7777-777777777777",
                                            "issuerPhone": "+263772000111",
                                            "issuerEmail": "shopadmin@westgate.co.zw",
                                            "usesRemaining": 1,
                                            "value": 5.0000,
                                            "currency": "USD",
                                            "baseValue": 5.0000,
                                            "issuedAt": "2026-05-03T14:00:00Z",
                                            "deliveredAt": "2026-05-03T14:00:05Z",
                                            "viewedAt": null,
                                            "redeemedAt": null,
                                            "transferredAt": null,
                                            "expiresAt": "2026-06-02T14:00:00Z",
                                            "transferredFromUserId": null,
                                            "transferredFromPhone": null,
                                            "remainingBalance": 5.0000,
                                            "tenantId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                                            "redeemScope": "MERCHANT"
                                          }
                                        ],
                                        "page": 0,
                                        "size": 20,
                                        "totalElements": 2,
                                        "totalPages": 1,
                                        "first": true,
                                        "last": true
                                      }
                                    }
                                    """)
                    )
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = """
                            Unknown status value. The retired `DELIVERED` is still \
                            ACCEPTED here and binds to `ISSUED` (V48 merged the two), \
                            so an operator console still sending the old filter keeps \
                            working — but the service never RETURNS `DELIVERED`. Also \
                            `sort=code` from a caller whose codes are withheld \
                            (`loyalty-reports:read`).""",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Bad status", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Invalid value for 'status'. Accepted values: ISSUED, VIEWED, REDEEMED, PARTIALLY_USED, EXPIRED, REVOKED.",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Sort by code while codes are withheld", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Validation failed",
                                              "data": { "sort": "Voucher codes are not shown to this account, so the list can't be sorted by code." }
                                            }
                                            """)
                            }
                    )
            )
    })
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','SHOP_ADMIN','SUPER_ADMIN') or " + ReportsPermissions.HAS_READ)
    public ResponseEntity<ApiResult<PageResponse<Dtos.VoucherResponse>>> findByStatus(@RequestParam("status") Voucher.Status status,
                                                                                      @ParameterObject Pageable pageable) {
        // A merchant or shop admin lists its own merchants' vouchers, never a
        // sibling merchant's in the same tenant (codes included).
        UUID tenantId = tenantContext.requireTenantId();
        // Codes withheld means codes cannot be rebuilt either: no ordering by
        // the hidden column (FC-79).
        ReportsPermissions.refuseCodeSortWhenWithheld(pageable.getSort());
        java.util.Set<UUID> readable = merchantAuthz.readableMerchants(tenantId);
        Page<Dtos.VoucherResponse> page = voucherService.findByStatus(tenantId, readable, status, pageable);
        // A partner voucher's last 4 only for that merchant's own staff (FC-79).
        page = codeVisibility.onReadableList(readable, page);
        // Read-only platform access lists every merchant's vouchers and none of
        // their codes: a code is a bearer credential.
        if (ReportsPermissions.codesWithheld()) {
            page = page.map(Dtos.VoucherResponse::withoutCode);
        }
        PageResponse<Dtos.VoucherResponse> data = PageResponse.from(page);
        return ResponseEntity.ok(ApiResult.ok("Vouchers retrieved successfully", data));
    }
}

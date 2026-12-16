package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.service.RedemptionService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.TransferService;
import com.innbucks.loyaltyservice.service.VoucherService;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * <b>TEST-ONLY endpoints, with no USER authentication.</b> Everything under
 * {@code /loyalty/public/**} is reachable with <b>no JWT, no bearer token, no
 * tenant header and no role</b> — it exists so a frontend can be built and
 * demoed against real data before its auth flow is wired up.
 *
 * <p>This lives in its own controller, under its own path prefix and its own
 * Swagger tag, purely so the split is impossible to miss: everything in the
 * other controllers is authenticated, everything here is not.
 *
 * <p><b>One credential IS required: {@code x-api-key}</b>, checked for the whole
 * prefix by {@link com.innbucks.loyaltyservice.security.PublicTestApiKeyFilter}
 * before any method here runs. It authenticates the APP, not the customer — the
 * key ships in a client, so it is a throttle and a kill switch (rotatable from
 * Firebase Remote Config without an app release), not access control. Everything
 * this class says below about there being no caller still holds.
 *
 * <h2>How identity works without a token</h2>
 *
 * There is no caller, so <b>the phone number in the URL IS the identity</b>.
 * Each endpoint resolves that phone to its loyalty account and then runs the
 * SAME production service method the authenticated endpoint runs, with a
 * synthesised {@code CUSTOMER} authentication for that customer (see
 * {@link #asCustomer}). That matters: the ownership and single-hop rules are
 * not bypassed or re-implemented here, they execute exactly as they do in
 * production. Only the way the caller is identified differs.
 *
 * <h2>How the tenant is resolved without a header</h2>
 *
 * {@code X-Tenant-Id} is deliberately not accepted. Instead:
 * <ul>
 *   <li>Reads that are genuinely global need no tenant at all — wallets are
 *       keyed by phone, and the statement/voucher lists aggregate across every
 *       tenant projection the phone has.</li>
 *   <li>A voucher operation takes the tenant from the <b>voucher row itself</b>.</li>
 *   <li>The points writes resolve it: the configured override if set, else the
 *       phone's ACTIVE projection, else its oldest. They used to REFUSE when a
 *       phone spanned tenants; they no longer do, because the choice does not
 *       move different money — wallets are global per phone, so only the ledger
 *       attribution differs. See {@link #resolveActingProjection}.</li>
 * </ul>
 *
 * <h2>Rules for anything added under this prefix</h2>
 * <ol>
 *   <li><b>Off unless explicitly switched on.</b> Gated by
 *       {@code loyalty.public-test.enabled}, default {@code false}. A cell that
 *       forgets to set it serves 404s, which is the safe direction.</li>
 *   <li><b>Nothing here re-checks the api-key.</b> The filter covers the prefix
 *       by shape, so a mapping added to this class is gated the moment it
 *       exists — which is the point. Don't move that check into the methods,
 *       where the one that forgets it is a live un-gated endpoint.</li>
 *   <li><b>Never call a service method this controller re-implements.</b> The
 *       point of these endpoints is to exercise the real behaviour; a
 *       convenience shortcut that skips a guard would make the test surface
 *       lie about production.</li>
 *   <li><b>Every call is logged</b> at WARN with a masked phone, so there is a
 *       trail of what was done while the switch was on.</li>
 * </ol>
 *
 * <p><b>This must not be enabled on a production cell.</b> A phone number is
 * guessable, and these endpoints now MOVE VALUE as well as read it — an enabled
 * cell lets anyone who can guess a number spend that customer's points and
 * vouchers. That is an accepted trade for a staging environment and nowhere
 * else.
 */
@RestController
@RequestMapping("/loyalty/public")
@Slf4j
@Tag(name = "Public (TEST ONLY — no auth)",
     description = """
             **Endpoints for frontend testing. No bearer token, no tenant header, no role.**

             Send nothing but the request itself — no `Authorization`, no `X-Tenant-Id`. These exist \
             so the app can be built against real data before its auth flow is wired up, and they are \
             disabled (404) unless the cell sets `LOYALTY_PUBLIC_TEST_ENABLED=true`.

             **Optional `x-api-key`.** A cell MAY put a shared key in front of this whole prefix \
             (`LOYALTY_PUBLIC_TEST_API_KEY`). Where one is set, every call needs the header and a \
             missing or wrong value is a `401`; where it is blank — the default — no header is needed. \
             Ask which applies to the cell you are pointed at. The key identifies the APP, not the \
             customer, so it is a throttle and a kill switch and does not make these endpoints safe to \
             point a production build at.

             The phone number in the URL is the identity. Each endpoint runs the same production \
             service method as its authenticated twin, so the real rules (ownership, single-hop voucher \
             transfer, insufficient funds) all still apply — only the way the caller is identified differs.

             Every other tag in this document requires a bearer token. If you are looking for the \
             endpoint you will SHIP against, it is there, not here.

             **Do not point a production build at these.** A phone number is guessable, and these move \
             value as well as read it.""")
@SecurityRequirements   // documents "no auth" — overrides the global bearerAuth requirement
public class PublicTestController {

    /** Hard ceiling on page size — a public endpoint must not accept `?size=100000`. */
    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final List<Voucher.Status> ACTIVE_VOUCHER_STATUSES = Voucher.LIVE_STATUSES;

    private final LoyaltyUserRepository users;
    private final WalletRepository wallets;
    private final VoucherRepository vouchers;
    private final MerchantRepository merchants;
    private final TransactionService transactions;
    private final TransferService transfers;
    private final RedemptionService redemptions;
    private final VoucherService voucherService;
    /** Every spend here runs the V44 eligibility check outside its transaction. */
    private final com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral;

    /**
     * Master switch. Default {@code false} so the endpoints are absent unless a
     * cell deliberately turns them on — the same fail-closed posture
     * {@code ProductionSecretsGuard} takes for secrets.
     */
    @Value("${loyalty.public-test.enabled:false}")
    private boolean enabled;

    /**
     * Optional tenant pin for the points writes. Only consulted when set; when
     * blank the tenant comes from the phone's own projection. Exists for a cell
     * that has several tenants, where the phone alone is ambiguous.
     */
    @Value("${loyalty.public-test.tenant-id:}")
    private String configuredTenantId;

    /** Optional merchant pin, same rationale as the tenant one. */
    @Value("${loyalty.public-test.merchant-id:}")
    private String configuredMerchantId;

    public PublicTestController(LoyaltyUserRepository users,
                                WalletRepository wallets,
                                VoucherRepository vouchers,
                                MerchantRepository merchants,
                                TransactionService transactions,
                                TransferService transfers,
                                RedemptionService redemptions,
                                VoucherService voucherService,
                                com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral) {
        this.eligibilityDeferral = eligibilityDeferral;
        this.users = users;
        this.wallets = wallets;
        this.vouchers = vouchers;
        this.merchants = merchants;
        this.transactions = transactions;
        this.transfers = transfers;
        this.redemptions = redemptions;
        this.voucherService = voucherService;
    }

    @PostConstruct
    void warnIfEnabled() {
        if (enabled) {
            // Deliberately says nothing about the api-key: this class does not
            // know whether one is configured, and the gate is opt-in. Asserting
            // "behind an x-api-key" here would be a flat lie on an ungated cell,
            // and a reassuring one. PublicTestProvisioningCheck knows, and emits
            // the gated / UNGATED line — one source of truth for that question.
            log.warn("PUBLIC TEST endpoints are ENABLED (/loyalty/public/**). Reads AND WRITES against "
                    + "customer wallets and vouchers are live on this cell, and the phone number in the "
                    + "URL is the only identity — so whoever can reach these endpoints can spend any "
                    + "phone's points. This must NOT be a production cell.");
        }
    }

    // =====================================================================
    // Reads
    // =====================================================================

    @GetMapping("/customers/{phoneNumber}/wallet")
    @Operation(summary = "[TEST — no auth] Points wallet for a customer, by phone number",
            description = """
                    Total points and active-voucher count for the phone, aggregated across every tenant.

                    Points are GLOBAL per customer — one wallet keyed by phone — so this needs no tenant \
                    at all. `totalVouchers` counts vouchers in ISSUED / VIEWED / PARTIALLY_USED.

                    **Authenticated equivalent:** `GET /loyalty/users/me/wallet`.""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Wallet retrieved",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Wallet retrieved",
                                      "data": {
                                        "phoneNumber": "+263771234567",
                                        "totalPoints": 225.00,
                                        "totalVouchers": 3
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "Public test endpoints are disabled on this cell")
    })
    @NoResourceCheck(NoResourceCheck.PUBLIC_STAGING)
    public ResponseEntity<ApiResult<PublicWalletResponse>> wallet(
            @Parameter(description = "Customer phone in E.164 form", example = "+263771234567")
            @PathVariable String phoneNumber) {
        requireEnabled();
        String phone = requirePhone(phoneNumber, "wallet");

        BigDecimal totalPoints = wallets.findByPhoneNumber(phone).stream()
                .map(w -> w.getBalance() == null ? BigDecimal.ZERO : w.getBalance())
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        long totalVouchers = 0L;
        List<UUID> userIds = projectionIds(phone);
        if (!userIds.isEmpty()) {
            for (Object[] row : vouchers.countActiveGroupedByUserId(userIds)) {
                totalVouchers += (Long) row[1];
            }
        }
        return ResponseEntity.ok(ApiResult.ok("Wallet retrieved",
                new PublicWalletResponse(phone, totalPoints, totalVouchers)));
    }

    @GetMapping("/customers/{phoneNumber}/transactions")
    @Operation(summary = "[TEST — no auth] Points statement for a customer, by phone number",
            description = """
                    Every earn, redemption, reversal and adjustment, newest first, across every merchant \
                    and every tenant the phone has transacted with.

                    `balanceAfter` is always `null` here: the running balance is only recorded on write \
                    paths, and computing it per row would cost a wallet lookup each. Use the wallet \
                    endpoint for the current balance.

                    An unknown phone returns an empty page, not a 404 — to a caller holding only a phone \
                    number, "not a customer" and "no activity yet" are deliberately the same answer.

                    **Authenticated equivalent:** `GET /loyalty/users/me/transactions` (the caller's own                     statement, from their session; no account id).""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Statement retrieved"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "Public test endpoints are disabled on this cell")
    })
    @NoResourceCheck(NoResourceCheck.PUBLIC_STAGING)
    public ResponseEntity<ApiResult<PageResponse<Dtos.TransactionResponse>>> transactionsByPhone(
            @Parameter(description = "Customer phone in E.164 form", example = "+263771234567")
            @PathVariable String phoneNumber,
            @ParameterObject Pageable pageable) {
        requireEnabled();
        String phone = requirePhone(phoneNumber, "statement");
        PageResponse<Dtos.TransactionResponse> data = PageResponse.from(
                transactions.statementForPhone(projectionIds(phone), capped(pageable)));
        return ResponseEntity.ok(ApiResult.ok("Transactions retrieved successfully", data));
    }

    @GetMapping("/customers/{phoneNumber}/vouchers")
    @Operation(summary = "[TEST — no auth] Active vouchers for a customer, by phone number",
            description = """
                    Vouchers in an active state (ISSUED / VIEWED / PARTIALLY_USED) held by \
                    the phone, across every tenant.

                    `value` is always a money amount in `currency` (V45 — value types are retired). \
                    `voucherType` is SINGLE_USE on every voucher issued today: MULTI_USE is retired, and \
                    only legacy rows still carry it. What is left to spend is `remainingBalance` (V61). \
                    Both are a snapshot frozen at issuance, so render what the voucher carries.

                    **Authenticated equivalent:** \
                    `GET /loyalty/vouchers/users/by-phone/{phoneNumber}/active` (which is scoped to the \
                    tenant on the header; this one is not).""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Vouchers retrieved"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "Public test endpoints are disabled on this cell")
    })
    @NoResourceCheck(NoResourceCheck.PUBLIC_STAGING)
    public ResponseEntity<ApiResult<PageResponse<Dtos.VoucherResponse>>> vouchersByPhone(
            @Parameter(description = "Customer phone in E.164 form", example = "+263771234567")
            @PathVariable String phoneNumber,
            @ParameterObject Pageable pageable) {
        requireEnabled();
        String phone = requirePhone(phoneNumber, "vouchers");
        List<UUID> userIds = projectionIds(phone);
        if (userIds.isEmpty()) {
            return ResponseEntity.ok(ApiResult.ok("Active vouchers retrieved successfully",
                    PageResponse.from(org.springframework.data.domain.Page.empty(capped(pageable)))));
        }
        var page = vouchers.findByAssignedUserIdInAndStatusIn(
                userIds, ACTIVE_VOUCHER_STATUSES, capped(pageable)).map(VoucherService::toResponse)
                // No caller here is a partner merchant's staff: a partner code's last 4 stay out (FC-79).
                .map(Dtos.VoucherResponse::withoutLast4);
        return ResponseEntity.ok(ApiResult.ok("Active vouchers retrieved successfully",
                PageResponse.from(page)));
    }

    // =====================================================================
    // Writes
    // =====================================================================

    @PostMapping("/customers/{phoneNumber}/points/send")
    @Operation(summary = "[TEST — no auth] Send points to another customer (P2P)",
            description = """
                    Moves points from the phone in the URL to `toPhone`. The sender is the URL's phone — \
                    there is no `fromUserId` to supply, it is resolved for you.

                    Runs the SAME service method as the authenticated endpoint, so every real rule still \
                    applies: the sender must be registered (you cannot spend a PENDING balance), an \
                    unknown `toPhone` is auto-enrolled PENDING, self-transfer is refused, and \
                    INSUFFICIENT_FUNDS is returned when the balance is short.

                    **Authenticated equivalent:** `POST /loyalty/transfer`.""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Points sent; returns the sender's new balance",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points transferred successfully",
                                      "data": { "newBalance": 75.00 }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "BAD_AMOUNT, SELF_TRANSFER or INSUFFICIENT_FUNDS; TRANSFER_WHOLE_POINTS_ONLY, "
                                + "TRANSFER_BELOW_MINIMUM or RECIPIENT_NOT_LOCAL_MOBILE (FC-84; a sender over its "
                                + "transfer count is 429 TRANSFER_LIMIT_REACHED). A phone spanning "
                                + "several tenants no longer returns AMBIGUOUS_TENANT — the acting "
                                + "projection is resolved for you (ACTIVE first, then oldest)."),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "USER_PENDING / USER_BLOCKED / USER_INACTIVE — the sender's account "
                                + "cannot spend. USER_PENDING means no projection for that phone has "
                                + "been promoted to ACTIVE yet; it is cleared by the "
                                + "POST /loyalty/internal/users/promote webhook, never by the customer."),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "Public test endpoints are disabled, or no such customer")
    })
    public ResponseEntity<ApiResult<Map<String, Object>>> sendPoints(
            @Parameter(description = "SENDER's phone in E.164 form", example = "+263771111111")
            @PathVariable String phoneNumber,
            @Valid @RequestBody PublicSendPointsRequest body) {
        requireEnabled();
        String phone = requirePhone(phoneNumber, "send-points");
        LoyaltyUser sender = resolveActingProjection(phone);

        BigDecimal balance = asCustomer(sender, () -> eligibilityDeferral.run(() -> transfers.transfer(
                sender.getTenantId(),
                new Dtos.TransferRequest(sender.getId(), null, body.toPhone(),
                        body.points(), body.reason()))));
        return ResponseEntity.ok(ApiResult.ok("Points transferred successfully",
                Map.of("newBalance", balance)));
    }

    @PostMapping("/customers/{phoneNumber}/points/redeem")
    @Operation(summary = "[TEST — no auth] Redeem a customer's points",
            description = """
                    Burns points from the phone in the URL at a merchant.

                    `merchantId` may be omitted when the tenant has exactly one merchant (the usual case \
                    on a test cell) or when `LOYALTY_PUBLIC_TEST_MERCHANT_ID` is pinned; otherwise supply \
                    it. `reference` is the customer's own idempotency key: a repeat with the same \
                    (merchant, reference) for the SAME phone replays the original instead of debiting twice. \
                    It is stored as `C:<the customer's loyalty user id>:<reference>`, so it never claims a \
                    till's receipt number and another phone's identical reference is that phone's own. A \
                    reference already used by one of the customer's non-redemption transactions is 409 \
                    `DUPLICATE_REFERENCE` (nothing moves, no balance is returned).

                    **Authenticated equivalent:** `POST /loyalty/redeem`.""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Points redeemed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Points redeemed successfully",
                                      "data": {
                                        "status": "OK",
                                        "transactionId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                                        "newBalance": 25.00
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "INSUFFICIENT_FUNDS, or AMBIGUOUS_MERCHANT (supply merchantId, or "
                                + "pin LOYALTY_PUBLIC_TEST_MERCHANT_ID). The TENANT is resolved for "
                                + "you and no longer returns AMBIGUOUS_TENANT."),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "Public test endpoints are disabled, or no such customer"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "DUPLICATE_REFERENCE — the customer's reference is already tied to one of "
                                + "their non-redemption transactions at this merchant. Nothing is debited and no "
                                + "balance is returned; use a fresh reference.",
                    content = @Content(mediaType = "application/json",
                            examples = {
                                    @ExampleObject(name = "Reference used by a non-redemption transaction", value = """
                                    {
                                      "code": "DUPLICATE_REFERENCE",
                                      "message": "This reference is already used by a non-redemption transaction.",
                                      "data": null
                                    }
                                    """)}))
    })
    public ResponseEntity<ApiResult<Map<String, Object>>> redeemPoints(
            @Parameter(description = "Customer phone in E.164 form", example = "+263771234567")
            @PathVariable String phoneNumber,
            @Valid @RequestBody PublicRedeemPointsRequest body) {
        requireEnabled();
        String phone = requirePhone(phoneNumber, "redeem-points");
        LoyaltyUser customer = resolveActingProjection(phone);
        UUID merchantId = resolveMerchant(customer.getTenantId(), body.merchantId());

        RedemptionService.RedemptionResult result = asCustomer(customer, () -> eligibilityDeferral.run(() ->
                redemptions.redeemPointsIdempotent(customer.getTenantId(), merchantId,
                        new Dtos.RedemptionRequest(merchantId, customer.getId(), body.points(),
                                body.reason(), body.reference()),
                        true)));
        return ResponseEntity.ok(ApiResult.ok("Points redeemed successfully", Map.of(
                "status", "OK",
                "transactionId", result.transactionId(),
                "newBalance", result.balance())));
    }

    @PostMapping("/vouchers/{voucherId}/transfer")
    @Operation(summary = "[TEST — no auth] Transfer a voucher to another customer (ONE hop only)",
            description = """
                    Hands the voucher to `toPhone`. The current holder is read from the voucher itself, \
                    so no sender phone is needed.

                    **A voucher can only be transferred ONCE** — a second attempt is refused with \
                    `VOUCHER_ALREADY_TRANSFERRED`. Only an unused, live voucher moves (ISSUED / \
                    VIEWED); PARTIALLY_USED and the terminal states are refused, as is an \
                    expired one. All of that is the production rule, running unchanged.

                    The tenant comes from the voucher row, so nothing needs pinning here.

                    **Authenticated equivalent:** `POST /loyalty/vouchers/{id}/transfer`.""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Transferred; the response shows the NEW assignee"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "VOUCHER_ALREADY_TRANSFERRED, VOUCHER_NOT_TRANSFERABLE, "
                                + "VOUCHER_EXPIRED, SELF_TRANSFER, or RECIPIENT_REQUIRED"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "Public test endpoints are disabled, or no such voucher")
    })
    public ResponseEntity<ApiResult<Dtos.VoucherResponse>> transferVoucher(
            @PathVariable UUID voucherId,
            @Valid @RequestBody PublicVoucherTransferRequest body) {
        requireEnabled();
        Voucher v = vouchers.findById(voucherId)
                .orElseThrow(() -> LoyaltyException.notFound("voucher"));
        log.warn("PUBLIC TEST voucher transfer voucherId={} to={}",
                voucherId, MsisdnMasking.mask(body.toPhone()));

        LoyaltyUser holder = holderOf(v);
        Dtos.VoucherResponse data = asCustomer(holder, () -> com.innbucks.loyaltyservice.service.FraudEvidence.run(
                () -> voucherService.transfer(v.getTenantId(), voucherId,
                        new Dtos.VoucherTransferRequest(null, body.toPhone(), body.note()))));
        return ResponseEntity.ok(ApiResult.ok("Voucher transferred successfully", data));
    }

    @PostMapping("/vouchers/redeem")
    @Operation(summary = "[TEST — no auth] Redeem a voucher by code",
            description = """
                    Redeems the voucher identified by `code`. The tenant comes from the voucher row; \
                    `merchantId` may be omitted when the voucher already names one.

                    Runs the production redemption path, so the real guards apply — wrong merchant, \
                    already fully redeemed, expired, revoked.

                    Every voucher holds a BALANCE. Send `amount` to pay part of a bill with it: the \
                    voucher comes back PARTIALLY_USED with `remainingBalance` above zero. Omit `amount` \
                    (or send more than is left) to spend what is left: it comes back REDEEMED with \
                    `remainingBalance` 0, and `value` says how much was actually applied. The holder \
                    gets a WhatsApp (SMS fallback) after every use saying what was used and what is \
                    left. `reference` makes a retry safe: the same value for the same voucher replays \
                    the original use with `replayed: true`. It is the customer's own (stored as \
                    `C:<their loyalty account id>:<reference>`), never a till's receipt number.

                    **Authenticated equivalent:** `POST /loyalty/vouchers/redeem`.""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "Voucher redeemed",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Voucher redeemed successfully",
                                      "data": {
                                        "redemptionId": "5c2f1e90-1111-2222-3333-444455556666",
                                        "voucherId": "9f8e7d6c-5b4a-3210-fedc-ba9876543210",
                                        "status": "PARTIALLY_USED",
                                        "usesRemaining": 1,
                                        "value": 20.0000,
                                        "redeemedAt": "2026-08-25T14:02:00Z",
                                        "remainingBalance": 30.0000,
                                        "currency": "USD",
                                        "reference": "TILL3-RCPT-88412",
                                        "replayed": false
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "Expired (EXPIRED), a validation error, an amount "
                            + "with fractions of a cent (AMOUNT_PRECISION), or the merchant has been switched "
                            + "off (MERCHANT_INACTIVE, \"merchant is not active; no loyalty operations will run\"; "
                            + "nothing spent, never counted)"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403", description = "Wrong merchant (WRONG_MERCHANT) or the holder's "
                            + "account state (USER_BLOCKED / USER_PENDING / USER_INACTIVE)"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409", description = "Already fully redeemed (ALREADY_REDEEMED), revoked "
                            + "(REVOKED), or the reference names another voucher's use (DUPLICATE_REFERENCE)",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "DUPLICATE_REFERENCE",
                                      "message": "This reference was already used for another voucher redemption.",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "Public test endpoints are disabled, or no such voucher code")
    })
    public ResponseEntity<ApiResult<Dtos.RedemptionResponse>> redeemVoucher(
            @Valid @RequestBody PublicRedeemVoucherRequest body) {
        requireEnabled();
        // Typed-code lookup (grouped / hyphenated / lower-case forgiven) — this
        // 404s BEFORE voucherService.redeem runs, so normalising only there
        // would still refuse every grouped code on this path.
        Voucher v = voucherService.findByTypedCode(body.code())
                .orElseThrow(() -> LoyaltyException.notFound("voucher"));
        // voucherId only: the code is a bearer credential, and WARN lines leave
        // the process (Sentry breadcrumbs), which is why NotificationGateway
        // never logs one either.
        log.warn("PUBLIC TEST voucher redeem voucherId={}", v.getId());

        UUID merchantId = body.merchantId() != null
                ? body.merchantId()
                : (v.getMerchantId() != null ? v.getMerchantId()
                                             : resolveMerchant(v.getTenantId(), null));
        LoyaltyUser holder = holderOf(v);
        Dtos.RedemptionResponse data = asCustomer(holder, () -> eligibilityDeferral.run(() ->
                voucherService.redeemIdempotent(v.getTenantId(), merchantId,
                        new Dtos.RedeemVoucherRequest(merchantId, v.getCode(),
                                holder == null ? null : holder.getId(), null, null, null,
                                body.amount(), body.reference()))));
        return ResponseEntity.ok(ApiResult.ok("Voucher redeemed successfully", data));
    }

    // =====================================================================
    // Plumbing
    // =====================================================================

    /**
     * Run {@code work} as if the given customer were the authenticated caller.
     *
     * <p>This is what lets the public endpoints call the REAL service methods
     * instead of re-implementing them. Those methods check ownership through
     * {@link CallerDetails} ("is the caller the voucher's holder?", "does the
     * caller own the sending wallet?"), and with no token there is no caller,
     * so they would refuse everything.
     *
     * <p>Synthesising the authentication here — rather than adding a "test mode"
     * bypass inside the services — is the important part: <b>not one production
     * guard is weakened or skipped.</b> Each rule executes exactly as it does
     * for a real logged-in customer; only the way that customer was identified
     * differs. A bypass flag threaded through the services would be a permanent
     * hole in the real code paths for the sake of a test surface.
     *
     * <p>The context is cleared in a finally so nothing leaks onto the thread
     * for the next request the container serves on it.
     */
    private <T> T asCustomer(LoyaltyUser customer, Supplier<T> work) {
        var previous = SecurityContextHolder.getContext().getAuthentication();
        try {
            if (customer != null) {
                var auth = new UsernamePasswordAuthenticationToken(
                        "public-test@" + MsisdnMasking.mask(customer.getPhoneNumber()),
                        null, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
                // Proven by construction: this staging-only surface acts AS the
                // customer it names (see above), never on a token.
                auth.setDetails(new CallerDetails(null, null,
                        customer.getPhoneNumber(), customer.getId(), null, true));
                SecurityContextHolder.getContext().setAuthentication(auth);
            }
            return work.get();
        } finally {
            SecurityContextHolder.getContext().setAuthentication(previous);
        }
    }

    /**
     * 404 rather than 403 when the switch is off: an endpoint that isn't meant
     * to exist on this cell should look like it doesn't exist, not advertise
     * that there's a feature here waiting to be unlocked.
     *
     * <p>The backstop only. {@code PublicTestApiKeyFilter} answers the same 404
     * for the whole prefix first, before the body is read. This check runs after
     * binding, so on its own a malformed body or path variable got a 400 that
     * showed the route exists and named its fields.
     */
    private void requireEnabled() {
        if (!enabled) {
            throw new LoyaltyException(HttpStatus.NOT_FOUND, "404 NOT_FOUND",
                    GlobalExceptionHandler.NOT_FOUND_MESSAGE);
        }
    }

    private String requirePhone(String phoneNumber, String op) {
        if (phoneNumber == null || phoneNumber.isBlank()) {
            throw LoyaltyException.badRequest("PHONE_REQUIRED", "phoneNumber is required");
        }
        // Audit trail: unauthenticated access to someone's loyalty account.
        log.warn("PUBLIC TEST {} phoneNumber={}", op, MsisdnMasking.mask(phoneNumber));
        return phoneNumber;
    }

    private List<UUID> projectionIds(String phone) {
        return users.findByPhoneNumber(phone).stream().map(LoyaltyUser::getId).toList();
    }

    /**
     * The loyalty account to act as, for a phone that may have several.
     *
     * <p><b>This used to refuse (AMBIGUOUS_TENANT) rather than choose.</b> That
     * was the wrong call for these two endpoints, and it blocked the customer app
     * entirely: a {@code LoyaltyUser} is a per-tenant PROJECTION, and six paths
     * mint one whenever a phone is touched under a new tenant — buying an event
     * ticket creates one under the seeded ticketing tenant. So any customer who
     * has bought a ticket AND used a loyalty merchant has two, which is the
     * ordinary super-app case, not an anomaly.
     *
     * <p>What made refusing disproportionate is that <b>the choice does not move
     * different money</b>. {@code TransferService} resolves both wallets by PHONE
     * ({@code walletService.mainWallet(sender.getPhoneNumber())}), and the wallet
     * is global per phone — {@code UserService.createWithWallet} deliberately
     * reuses the one MAIN wallet across projections rather than creating a
     * per-tenant silo. The balance debited, the amount credited and the recipient
     * are identical whichever projection is picked. The tenant decides only
     * LEDGER ATTRIBUTION (which tenant/merchant stamps the rows) and which tenant
     * an auto-enrolled recipient lands under. Refusing a correct money movement
     * because we cannot label its bookkeeping is the wrong trade.
     *
     * <p>Order of preference, and why:
     * <ol>
     *   <li><b>The configured pin</b>, when set — an operator who named a tenant
     *       meant it, and the existing 404-when-absent behaviour is preserved.</li>
     *   <li><b>An ACTIVE projection</b> over a PENDING one. Registration is a
     *       property of the PHONE, not of a projection — the promote webhook
     *       flips every row for a phone at once — so a customer holding one
     *       ACTIVE row is registered, full stop. Without this, a registered
     *       customer who then transacts with a NEW merchant gets a freshly
     *       auto-enrolled PENDING projection and would be refused as unregistered
     *       depending purely on which row we happened to pick. That is a real
     *       bug, not a preference.</li>
     *   <li><b>Oldest, then id</b> — a total order, so the same request resolves
     *       the same way every time and the attribution is reproducible rather
     *       than dependent on row order.</li>
     * </ol>
     *
     * <p>Note what this does NOT change: a caller with no ACTIVE projection at all
     * still cannot spend. They now get the truthful {@code USER_PENDING} from
     * {@code requireSpendable} instead of a tenant error that named the wrong
     * problem and pointed at a server env var the caller cannot set.
     */
    private LoyaltyUser resolveActingProjection(String phone) {
        List<LoyaltyUser> found = users.findByPhoneNumber(phone);
        if (found.isEmpty()) {
            throw LoyaltyException.notFound("customer");
        }
        UUID pinned = parseUuidOrNull(configuredTenantId);
        if (pinned != null) {
            return found.stream()
                    .filter(u -> pinned.equals(u.getTenantId()))
                    .findFirst()
                    .orElseThrow(() -> LoyaltyException.notFound("customer in the configured test tenant"));
        }
        return found.stream()
                .min(Comparator
                        .comparing((LoyaltyUser u) -> u.getStatus() == LoyaltyUser.Status.ACTIVE ? 0 : 1)
                        .thenComparing(LoyaltyUser::getCreatedAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(LoyaltyUser::getId))
                .orElseThrow();  // unreachable: `found` is non-empty
    }

    /** Explicit id wins; else the configured pin; else the tenant's only merchant. */
    private UUID resolveMerchant(UUID tenantId, UUID explicit) {
        if (explicit != null) {
            return explicit;
        }
        UUID pinned = parseUuidOrNull(configuredMerchantId);
        if (pinned != null) {
            return pinned;
        }
        List<Merchant> all = merchants.findByTenantId(tenantId);
        if (all.size() == 1) {
            return all.get(0).getId();
        }
        throw LoyaltyException.badRequest("AMBIGUOUS_MERCHANT",
                all.isEmpty()
                        ? "This tenant has no merchant configured."
                        : "This tenant has " + all.size() + " merchants. Supply merchantId, or pin "
                          + "LOYALTY_PUBLIC_TEST_MERCHANT_ID.");
    }

    /** The voucher's current holder, or null when it is unassigned (bulk-issued). */
    private LoyaltyUser holderOf(Voucher v) {
        if (v.getAssignedUserId() != null) {
            return users.findById(v.getAssignedUserId()).orElse(null);
        }
        if (v.getAssigneePhone() != null && !v.getAssigneePhone().isBlank()) {
            return users.findByPhoneNumber(v.getAssigneePhone()).stream().findFirst().orElse(null);
        }
        return null;
    }

    private static UUID parseUuidOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return UUID.fromString(s.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Clamp an unauthenticated caller's page size; keeps their sort/page index. */
    private Pageable capped(Pageable pageable) {
        if (pageable == null || pageable.isUnpaged()) {
            return PageRequest.of(0, DEFAULT_PAGE_SIZE);
        }
        if (pageable.getPageSize() <= MAX_PAGE_SIZE) {
            return pageable;
        }
        return PageRequest.of(pageable.getPageNumber(), MAX_PAGE_SIZE, pageable.getSort());
    }

    // =====================================================================
    // Request / response shapes — deliberately minimal: a phone and an amount.
    // No tenantId, no fromUserId, no headers.
    // =====================================================================

    public record PublicWalletResponse(String phoneNumber, BigDecimal totalPoints, long totalVouchers) {}

    public record PublicSendPointsRequest(
            @io.swagger.v3.oas.annotations.media.Schema(example = "+263772222222",
                    description = "Recipient's phone. Auto-enrolled as PENDING if unknown.")
            @jakarta.validation.constraints.NotBlank String toPhone,
            @io.swagger.v3.oas.annotations.media.Schema(example = "250.0000")
            @jakarta.validation.constraints.NotNull
            @jakarta.validation.constraints.Positive BigDecimal points,
            @io.swagger.v3.oas.annotations.media.Schema(example = "Birthday gift", nullable = true, maxLength = 100,
                    description = "Optional note, at most 100 characters: it is stored as the transfer's "
                            + "reference, which holds 100.")
            @jakarta.validation.constraints.Size(max = 100) String reason) {}

    public record PublicRedeemPointsRequest(
            @io.swagger.v3.oas.annotations.media.Schema(example = "500.0000")
            @jakarta.validation.constraints.NotNull
            @jakarta.validation.constraints.Positive BigDecimal points,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true,
                    description = "Optional when the tenant has exactly one merchant.")
            UUID merchantId,
            @io.swagger.v3.oas.annotations.media.Schema(example = "Counter redemption", nullable = true)
            @jakarta.validation.constraints.Size(max = 1000) String reason,
            @io.swagger.v3.oas.annotations.media.Schema(example = "ORDER-4471", nullable = true,
                    description = "Idempotency key — a repeat with the same value for the same phone replays "
                            + "the original; the same value for a different phone is 409 DUPLICATE_REFERENCE.")
            String reference) {}

    public record PublicVoucherTransferRequest(
            @io.swagger.v3.oas.annotations.media.Schema(example = "+263772222222")
            @jakarta.validation.constraints.NotBlank String toPhone,
            @io.swagger.v3.oas.annotations.media.Schema(example = "Passing this on", nullable = true,
                    description = "Optional, at most 200 characters. Accepted and not stored or sent anywhere.")
            @jakarta.validation.constraints.Size(max = 200) String note) {}

    public record PublicRedeemVoucherRequest(
            @io.swagger.v3.oas.annotations.media.Schema(example = "4829137605128368", maxLength = 64,
                    description = "The voucher code as the customer has it: 16 digits "
                            + "(4829137605128368), or a legacy 12-character code. Grouped input "
                            + "(4829 1376 0512 8368), hyphens and lower case are all accepted.")
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 64, message = "code must be at most 64 characters")
            String code,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true,
                    description = "Optional when the voucher already names a merchant.")
            UUID merchantId,
            @io.swagger.v3.oas.annotations.media.Schema(example = "20.00", nullable = true,
                    description = "How much of the bill to pay with the voucher, in its currency, at most two "
                            + "decimal places. Omit it to spend the whole remaining balance; more than is left "
                            + "applies what is left.")
            @jakarta.validation.constraints.Positive(message = "amount must be greater than zero")
            BigDecimal amount,
            @io.swagger.v3.oas.annotations.media.Schema(example = "TILL3-RCPT-88412", nullable = true,
                    maxLength = 100,
                    description = "Optional idempotency key, unique per merchant. A retry with the same value "
                            + "for the same voucher replays the original use (`replayed: true`); the same value "
                            + "for another voucher is 409 DUPLICATE_REFERENCE.")
            @jakarta.validation.constraints.Size(max = 100, message = "reference must be at most 100 characters")
            String reference) {

        /** Code and merchant only — spend the whole balance, no idempotency key. */
        public PublicRedeemVoucherRequest(String code, UUID merchantId) {
            this(code, merchantId, null, null);
        }
    }
}

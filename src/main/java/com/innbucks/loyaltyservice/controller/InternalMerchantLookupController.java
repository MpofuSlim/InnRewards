package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.security.NoResourceCheck;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.service.ShopCheckoutService;
import com.innbucks.loyaltyservice.service.TicketingLoyaltyService;
import com.innbucks.loyaltyservice.service.UserService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Service-to-service endpoints consumed by other backends (today: user-service
 * for shop-staff creation and scope, payment-service for shop-checkout,
 * booking-service for the ticketing bridge). Gated
 * by a shared-secret header rather than the user JWT — the caller is another
 * microservice, not a logged-in user.
 *
 * <p>Class-level {@link Hidden} keeps every endpoint here out of the public
 * Swagger UI; the gateway additionally blocks {@code /loyalty/internal/**}
 * at the edge via the {@code loyalty-internal-deny} route. Per-method
 * {@code @ApiResponses} blocks are intentionally omitted as a result (the
 * endpoints never render in any consumer-facing spec); {@link Operation}
 * summaries are kept so anyone reading the code or running springdoc
 * locally still sees a one-line description per handler.
 */
@RestController
@RequestMapping("/loyalty/internal")
@Slf4j
@Hidden
public class InternalMerchantLookupController {

    private final MerchantRepository merchants;
    private final ShopRepository shops;
    private final UserService userService;
    private final ShopCheckoutService shopCheckoutService;
    private final TicketingLoyaltyService ticketingLoyaltyService;
    private final com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier;
    private final String expectedToken;
    private final com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral;

    public InternalMerchantLookupController(MerchantRepository merchants,
                                            ShopRepository shops,
                                            UserService userService,
                                            ShopCheckoutService shopCheckoutService,
                                            TicketingLoyaltyService ticketingLoyaltyService,
                                            com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier,
                                            @Value("${innbucks.internal-api-token:}") String expectedToken,
                                            com.innbucks.loyaltyservice.service.EligibilityDeferral eligibilityDeferral) {
        this.eligibilityDeferral = eligibilityDeferral;
        this.merchants = merchants;
        this.shops = shops;
        this.userService = userService;
        this.shopCheckoutService = shopCheckoutService;
        this.ticketingLoyaltyService = ticketingLoyaltyService;
        this.memberNotifier = memberNotifier;
        this.expectedToken = expectedToken;
    }

    /**
     * Every loyalty merchant an organization owns (user-service V39).
     *
     * <p>user-service's shop-staff screens ask this to decide which merchants'
     * staff a merchant admin may manage: ownership is
     * {@code merchants.organization_id}, and the organization is the one the
     * admin's session acts for. It replaced {@code ids-by-admin}, which answered
     * the same question keyed on the admin's EMAIL — the binding this change
     * retired.
     *
     * <p>An organization that owns nothing is a 200 with an empty list: the
     * consumer's next step (refuse, fail closed) is the same, and a 404 here
     * would make the endpoint an existence oracle for organizations.
     */
    @GetMapping("/merchants/ids-by-organization")
    @Operation(summary = "(S2S) List every merchantId an organization owns",
            description = "Returns {organizationId, merchantIds} — the ids of ALL merchants whose "
                          + "organizationId matches, oldest first. Used by user-service to authorize a "
                          + "merchant admin over shop-staff endpoints. Empty list when it owns none.")
    @NoResourceCheck(NoResourceCheck.INTERNAL)
    public ResponseEntity<?> idsByOrganization(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam(value = "organizationId", required = false) UUID organizationId) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (organizationId == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "organizationId is required"));
        }
        List<UUID> merchantIds = merchants.findByOrganizationIdOrderByCreatedAtAsc(organizationId).stream()
                .map(Merchant::getId)
                .toList();
        log.debug("Internal lookup resolved organizationId={} -> {} merchant(s)", organizationId, merchantIds.size());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("organizationId", organizationId);
        body.put("merchantIds", merchantIds);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/shops/{id}")
    @Operation(summary = "(S2S) Resolve a shop by id",
            description = "Returns the shop's tenantId + merchantId + status. Used by user-service " +
                          "when promoting a shop-staff user — needs the parent tenant to grant the " +
                          "right scope without trusting a client-supplied tenant claim.")
    @NoResourceCheck(NoResourceCheck.INTERNAL)
    public ResponseEntity<?> getShop(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                     @PathVariable UUID id) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Optional<Shop> hit = shops.findById(id);
        if (hit.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        Shop s = hit.get();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("shopId", s.getId());
        body.put("merchantId", s.getMerchantId());
        body.put("tenantId", s.getTenantId());
        body.put("status", s.getStatus().name());
        return ResponseEntity.ok(body);
    }

    /**
     * Promote-on-registration webhook. Called by user-service the moment a
     * phone completes signup so every PENDING LoyaltyUser matching that phone
     * — across all tenants — flips to ACTIVE. Idempotent: replays are safe and
     * report how many rows actually changed.
     *
     * <p>Body: {@code {"phoneNumber": "+263771234567"}}.
     */
    @org.springframework.web.bind.annotation.PostMapping("/users/promote")
    @Operation(summary = "(S2S) Promote a customer's PENDING loyalty rows to ACTIVE",
            description = "Webhook from user-service: when a phone completes signup, every " +
                          "PENDING LoyaltyUser row matching that phone (across all tenants) flips " +
                          "to ACTIVE. Idempotent — replays report how many rows actually changed.")
    @NoResourceCheck(NoResourceCheck.INTERNAL)
    public ResponseEntity<?> promote(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                     @org.springframework.web.bind.annotation.RequestBody Map<String, String> body) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String phone = body == null ? null : body.get("phoneNumber");
        if (phone == null || phone.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "phoneNumber is required"));
        }
        int promoted = userService.promoteByPhone(phone);
        log.info("Promoted {} PENDING LoyaltyUser(s) for phone={}", promoted, MsisdnMasking.mask(phone));
        // Tell the customer their accrued points are now spendable. Best-effort,
        // and only when something actually flipped (idempotent replays are silent).
        // Fired here (post-commit of promoteByPhone) rather than inside the service.
        if (promoted > 0) {
            memberNotifier.notifyPointsUnlocked(phone);
        }
        return ResponseEntity.ok(Map.of("phoneNumber", phone, "promoted", promoted));
    }

    /**
     * Shop checkout: the customer spends points at a shop (REDEMPTION). Called
     * by payment-service when a customer pays with points.
     *
     * <p>Body: {@code {"shopId": "...", "phoneNumber": "...",
     * "pointsAmount": 200, "reference": "SHOP-..."}}. {@code pointsAmount} must
     * be > 0. A positive {@code cashAmount} is refused
     * {@code 400 CASH_EARN_NOT_ACCEPTED}: it is an amount the customer typed,
     * with no payment or till behind it, so it never earns. Cash sales earn at
     * the till's guest checkout or through a merchant QR.
     */
    @PostMapping("/shop-checkout")
    @Operation(summary = "(S2S) Shop checkout — spend points at a shop",
            description = "Called by payment-service when a customer pays at a shop with points. The " +
                          "points are burned from the customer's wallet. pointsAmount must be > 0. A " +
                          "positive cashAmount is refused 400 CASH_EARN_NOT_ACCEPTED: this path does " +
                          "not earn, because nothing here proves the cash was paid. Cash sales earn " +
                          "at the till or through a merchant QR. pointsAmount must be a whole number " +
                          "(2026-12-16): a fraction is 400 REDEEM_WHOLE_POINTS_ONLY \"Points can only be " +
                          "spent in whole numbers.\", before anything is read or written.")
    public ResponseEntity<?> shopCheckout(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                          @RequestBody Dtos.ShopCheckoutInternalRequestDTO body) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            // checkout() still performs all validation (shop existence, at-least-one
            // amount > 0, etc.) and returns the same typed error codes as before —
            // the only change is the request binding (Map -> typed DTO).
            // The burn leg is a spend: the V44 eligibility check runs outside the
            // checkout's transaction (EligibilityDeferral).
            // Refusal evidence is written after the checkout's transaction (FC-96).
            ShopCheckoutService.Result r = com.innbucks.loyaltyservice.service.FraudEvidence.run(() -> eligibilityDeferral.run(() -> shopCheckoutService.checkout(
                    body.shopId(), body.phoneNumber(), body.cashAmount(), body.pointsAmount(), body.reference())));

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("shopId", r.shopId());
            resp.put("merchantId", r.merchantId());
            resp.put("tenantId", r.tenantId());
            resp.put("loyaltyUserId", r.loyaltyUserId());
            resp.put("cashAmount", r.cashAmount());
            resp.put("pointsRedeemed", r.pointsRedeemed());
            resp.put("pointsEarned", r.pointsEarned());
            resp.put("walletBalanceAfter", r.walletBalanceAfter());
            resp.put("purchaseTransactionId", r.purchaseTransactionId());
            resp.put("redemptionTransactionId", r.redemptionTransactionId());
            return ResponseEntity.ok(resp);
        } catch (LoyaltyException e) {
            return ResponseEntity.status(e.getStatus())
                    .body(Map.of("code", e.getCode(), "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("code", "BAD_INPUT", "message", e.getMessage()));
        }
    }

    @GetMapping("/ticketing/rule")
    @Operation(summary = "(S2S) Ticketing earn/redeem rates for an event organizer")
    @NoResourceCheck(NoResourceCheck.INTERNAL)
    public ResponseEntity<?> ticketingRule(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                           @RequestParam(value = "organizerUuid", required = false) String organizerUuid) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            TicketingLoyaltyService.TicketingRule r = ticketingLoyaltyService.rule(asUuid(organizerUuid, "organizerUuid"));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("tenantId", r.tenantId());
            body.put("merchantId", r.merchantId());
            body.put("earnRate", r.earnRate());
            body.put("redeemRate", r.redeemRate());
            body.put("currency", r.currency());
            body.put("active", true);
            return ResponseEntity.ok(body);
        } catch (LoyaltyException e) {
            return ResponseEntity.status(e.getStatus()).body(Map.of("code", e.getCode(), "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("code", "BAD_INPUT", "message", e.getMessage()));
        }
    }

    @PostMapping("/ticketing/earn")
    @Operation(summary = "(S2S) Earn points on a ticket purchase (idempotent on reference)")
    @NoResourceCheck(NoResourceCheck.INTERNAL)
    public ResponseEntity<?> ticketingEarn(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                           @RequestBody Dtos.TicketingEarnRequestDTO body) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            // earn() validates organizerUuid / phoneNumber / cashAmount and throws
            // typed LoyaltyExceptions (mapped below) — behaviour unchanged; only the
            // request binding moves from an untyped Map to a typed DTO.
            TicketingLoyaltyService.EarnResult r = com.innbucks.loyaltyservice.service.FraudEvidence.run(() -> ticketingLoyaltyService.earn(
                    body.organizerUuid(), body.phoneNumber(), body.cashAmount(), body.reference()));
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("transactionId", r.transactionId());
            resp.put("merchantId", r.merchantId());
            resp.put("pointsEarned", r.pointsEarned());
            resp.put("balanceAfter", r.balanceAfter());
            resp.put("replayed", r.replayed());
            return ResponseEntity.ok(resp);
        } catch (LoyaltyException e) {
            return ResponseEntity.status(e.getStatus()).body(Map.of("code", e.getCode(), "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("code", "BAD_INPUT", "message", e.getMessage()));
        }
    }

    @PostMapping("/ticketing/redeem")
    @Operation(summary = "(S2S) Redeem points toward a ticket purchase (idempotent on reference)")
    public ResponseEntity<?> ticketingRedeem(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                             @RequestBody Dtos.TicketingRedeemRequestDTO body) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            // redeem() validates organizerUuid / phoneNumber / points and throws
            // typed LoyaltyExceptions (mapped below) — behaviour unchanged; only the
            // request binding moves from an untyped Map to a typed DTO.
            // A spend: the V44 eligibility check runs outside its transaction.
            TicketingLoyaltyService.RedeemResult r = eligibilityDeferral.run(() -> ticketingLoyaltyService.redeem(
                    body.organizerUuid(), body.phoneNumber(), body.points(), body.reference()));
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("transactionId", r.transactionId());
            resp.put("merchantId", r.merchantId());
            resp.put("balanceAfter", r.balanceAfter());
            return ResponseEntity.ok(resp);
        } catch (LoyaltyException e) {
            return ResponseEntity.status(e.getStatus()).body(Map.of("code", e.getCode(), "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("code", "BAD_INPUT", "message", e.getMessage()));
        }
    }

    private static UUID asUuid(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        try {
            return UUID.fromString(v.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(field + " is not a valid UUID");
        }
    }

    private boolean authorized(String presented) {
        if (expectedToken == null || expectedToken.isBlank()) {
            // No token configured: refuse all internal calls rather than fail-open.
            log.warn("Internal API token is not configured; rejecting call");
            return false;
        }
        if (presented == null) {
            return false;
        }
        // Constant-time compare. String.equals exits on the first mismatching
        // byte, leaving a measurable timing oracle on the shared secret —
        // an attacker can derive it byte by byte. MessageDigest.isEqual runs
        // the full comparison even when bytes diverge.
        return MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}

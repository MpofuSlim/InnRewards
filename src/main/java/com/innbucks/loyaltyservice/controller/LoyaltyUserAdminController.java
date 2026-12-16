package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.SupportDtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.security.AccessPolicy;
import com.innbucks.loyaltyservice.security.SupportAgent;
import com.innbucks.loyaltyservice.security.SupportPermissions;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.SupportActionService;
import com.innbucks.loyaltyservice.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Placing and lifting a fraud hold on a loyalty customer.
 *
 * <p>A hold is the PHONE's (V82, 2026-12-16): placing one, through
 * {@code POST /loyalty/users/{userId}/block} (SUPER_ADMIN only) or
 * {@code FraudService}'s velocity rule, blocks every membership of the phone in
 * every tenant; lifting it through any one of them releases them all.
 *
 * <p><b>Who (owner decision, 2026-12-09): SUPER_ADMIN and the InnBucks support
 * team, nobody else</b> ({@link AccessPolicy#fraudHoldLifter()}). It used to be
 * any MERCHANT_ADMIN member of the tenant, for any account in it: a loyalty
 * account belongs to the tenant, not to a merchant, so nothing bound the
 * account to the admin's business, and a merchant could lift a hold its fraud
 * rule exists to keep.
 * <ul>
 *   <li>SUPER_ADMIN: unbound, in the tenant {@code X-Tenant-Id} names
 *       ({@code UserService.require} refuses an account of another tenant).</li>
 *   <li>Support ({@code loyalty-support:supervise}, the console unblock's own
 *       permission): bound to the agent's own live lookup of the account's
 *       phone ({@code lookupId}), with a reason, exactly as the support
 *       console's {@code POST /loyalty/support/lookups/{lookupId}/memberships/{userId}/unblock},
 *       which is the support portal's endpoint. No {@code X-Tenant-Id}.</li>
 * </ul>
 * Either way the lift is recorded: one {@code MEMBERSHIP_UNBLOCKED} support
 * activity row naming who, by what authority and through this endpoint, and a
 * note when a reason is given.
 */
@RestController
@Slf4j
@RequestMapping("/loyalty/users")
@Tag(name = "Loyalty User Admin",
     description = "Fraud holds on a loyalty customer's phone: SUPER_ADMIN places them; SUPER_ADMIN, or "
             + "InnBucks support bound to a lookup, lifts them.")
public class LoyaltyUserAdminController {

    private final SupportActionService actions;
    private final TenantContext tenantContext;

    public LoyaltyUserAdminController(SupportActionService actions, TenantContext tenantContext) {
        this.actions = actions;
        this.tenantContext = tenantContext;
    }

    @PostMapping("/{userId}/block")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Put a loyalty customer's phone under a fraud hold (SUPER_ADMIN)",
            description = """
                    Holds the PHONE of the account named, in the tenant `X-Tenant-Id` names (V82): every \
                    ACTIVE membership of that phone, in every loyalty programme, becomes BLOCKED \
                    (PENDING and INACTIVE ones keep their status: they spend nothing anyway); the \
                    customer is signed out of every loyalty session; a membership created later is born \
                    BLOCKED where it would have been born ACTIVE. While held, the phone cannot earn \
                    or spend points, redeem or transfer a voucher, or send points, anywhere; it can \
                    still receive points and vouchers. A partner voucher is still redeemed through the \
                    partner's own API.

                    **Who:** SUPER_ADMIN only. InnBucks support holds a phone from the support console \
                    (`POST /loyalty/support/lookups/{lookupId}/block`, `loyalty-support:manage`). \
                    `X-Tenant-Id` Required; body Required, with `reason` Required.

                    Lifted by `POST /loyalty/users/{userId}/unblock` on any membership of the phone. \
                    Holding a phone already held keeps the hold as it was (it still blocks any ACTIVE \
                    membership and signs the phone out again). Every call writes a PHONE_HELD support \
                    activity row and keeps the reason as a note on the customer.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Phone held; the account is BLOCKED",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Phone put under a fraud hold",
                                      "data": {
                                        "id": "8f14e45f-ceea-467a-9ba6-7c3f0e2a1b44",
                                        "tenantId": "0a571c1c-7c75-4000-a000-000000000001",
                                        "phoneNumber": "+263771234567",
                                        "role": "END_USER",
                                        "status": "BLOCKED"
                                      }
                                    }"""))),
            @ApiResponse(responseCode = "400", description = "No X-Tenant-Id; no reason, or empty once formatting is removed",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "No tenant", value = """
                                            {
                                              "code": "MISSING_TENANT",
                                              "message": "X-Tenant-Id or X-Tenant-Code header is required",
                                              "data": null
                                            }"""),
                                    @ExampleObject(name = "Blank reason", value = SupportSwaggerExamples.REASON_BLANK),
                                    @ExampleObject(name = "Empty after stripping", value = SupportSwaggerExamples.INVALID_REASON)})),
            @ApiResponse(responseCode = "403",
                    description = "Not SUPER_ADMIN; or CROSS_TENANT, the account belongs to another tenant than X-Tenant-Id",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Not permitted", value = SupportSwaggerExamples.FORBIDDEN),
                                    @ExampleObject(name = "Another tenant", value = """
                                            {
                                              "code": "CROSS_TENANT",
                                              "message": "user belongs to a different tenant",
                                              "data": null
                                            }""")})),
            @ApiResponse(responseCode = "404", description = "No such account",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "user not found",
                                      "data": null
                                    }""")))
    })
    public ResponseEntity<ApiResult<Dtos.UserResponse>> block(
            @PathVariable UUID userId, @Valid @RequestBody SupportDtos.BlockRequest body) {
        SupportAgent actor = SupportAgent.current();
        LoyaltyUser user = actions.blockAsSuperAdmin(actor, tenantContext.requireTenantId(), userId, body.reason());
        log.info("Fraud hold placed on the phone of loyalty user {} in tenant {} by {}",
                userId, user.getTenantId(), actor.uuid());
        return ResponseEntity.ok(ApiResult.ok("Phone put under a fraud hold", UserService.toResponse(user)));
    }

    @PostMapping("/{userId}/unblock")
    @PreAuthorize("hasRole('SUPER_ADMIN') or " + SupportPermissions.HAS_SUPERVISE)
    @Operation(summary = "Lift a fraud hold on a loyalty account (SUPER_ADMIN or InnBucks support)",
            description = """
                    Lifts the fraud hold on the account's PHONE (V82) and returns every BLOCKED \
                    membership of that phone, in every programme, to ACTIVE, so it can spend again \
                    (a PENDING or INACTIVE membership keeps its status). This is the only way out of \
                    BLOCKED: the velocity auto-block in FraudService and the block endpoints set it \
                    and nothing else clears it.

                    **Who:** SUPER_ADMIN, or InnBucks support holding `loyalty-support:supervise`. \
                    A merchant admin, shop staff or a customer is refused 403 (owner decision, \
                    2026-12-09: merchants may no longer lift a fraud hold).

                    **SUPER_ADMIN** sends `X-Tenant-Id` (Required); the body is Optional, and its \
                    `reason`, when sent, is kept as a note on the customer.

                    **Support** sends `lookupId` (Required for support: its own live lookup of the \
                    customer, from `POST /loyalty/support/customers/lookup`) and a body with \
                    `reason` (Required for support), and no `X-Tenant-Id`. The account must be one \
                    of the looked-up customer's memberships. Support portals should call \
                    `POST /loyalty/support/lookups/{lookupId}/memberships/{userId}/unblock`, which \
                    does the same thing.

                    Every lift writes a MEMBERSHIP_UNBLOCKED support activity row naming who lifted \
                    it and by what authority.

                    Refuses an account that is neither blocked nor on a held phone. PENDING and \
                    INACTIVE are different states with different remedies, and this must not become \
                    a general make-it-active lever that bypasses them.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Hold lifted; the account is ACTIVE again",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "200 OK",
                                      "message": "Fraud hold lifted",
                                      "data": {
                                        "id": "8f14e45f-ceea-467a-9ba6-7c3f0e2a1b44",
                                        "tenantId": "0a571c1c-7c75-4000-a000-000000000001",
                                        "phoneNumber": "+263771234567",
                                        "role": "END_USER",
                                        "status": "ACTIVE"
                                      }
                                    }"""))),
            @ApiResponse(responseCode = "400",
                    description = "SUPER_ADMIN without X-Tenant-Id; support without a lookupId or a reason; "
                            + "a body without a reason",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "No tenant (SUPER_ADMIN)", value = """
                                            {
                                              "code": "MISSING_TENANT",
                                              "message": "X-Tenant-Id or X-Tenant-Code header is required",
                                              "data": null
                                            }"""),
                                    @ExampleObject(name = "No lookup (support)", value = """
                                            {
                                              "code": "lookup_required",
                                              "message": "Look the customer up first and send its lookupId.",
                                              "data": null
                                            }"""),
                                    @ExampleObject(name = "No reason (support)", value = """
                                            {
                                              "code": "reason_required",
                                              "message": "Give a reason. It is kept as a note on the customer.",
                                              "data": null
                                            }"""),
                                    @ExampleObject(name = "Body without a reason", value = SupportSwaggerExamples.REASON_BLANK)})),
            @ApiResponse(responseCode = "403",
                    description = "Not SUPER_ADMIN or support (a merchant admin, shop staff, a customer); "
                            + "or CROSS_TENANT, the account belongs to another tenant than X-Tenant-Id",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Not permitted", value = SupportSwaggerExamples.FORBIDDEN),
                                    @ExampleObject(name = "Another tenant", value = """
                                            {
                                              "code": "CROSS_TENANT",
                                              "message": "user belongs to a different tenant",
                                              "data": null
                                            }""")})),
            @ApiResponse(responseCode = "404",
                    description = "No such account; for support, the lookup is not the agent's own and live, "
                            + "or the account is not the looked-up customer's",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Unknown account (SUPER_ADMIN)", value = """
                                            {
                                              "code": "404 NOT_FOUND",
                                              "message": "user not found",
                                              "data": null
                                            }"""),
                                    @ExampleObject(name = "Lookup (support)", value = SupportSwaggerExamples.LOOKUP_NOT_FOUND),
                                    @ExampleObject(name = "Not the customer's (support)",
                                            value = SupportSwaggerExamples.MEMBERSHIP_NOT_FOUND)})),
            @ApiResponse(responseCode = "409",
                    description = "USER_NOT_BLOCKED — the account is not under a fraud hold",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(value = """
                                    {
                                      "code": "USER_NOT_BLOCKED",
                                      "message": "This account is not blocked (status PENDING).",
                                      "data": null
                                    }""")))
    })
    public ResponseEntity<ApiResult<Dtos.UserResponse>> unblock(
            @PathVariable UUID userId,
            @Parameter(description = "Support: Required, the agent's own live lookup of the customer. "
                    + "SUPER_ADMIN: not used.")
            @RequestParam(required = false) UUID lookupId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = false,
                    description = "Support: Required. SUPER_ADMIN: Optional.")
            @Valid @RequestBody(required = false) SupportDtos.UnblockRequest body) {
        AccessPolicy.FraudHoldLifter lifter = AccessPolicy.fraudHoldLifter();
        SupportAgent actor = SupportAgent.current();
        String reason = body == null ? null : body.reason();
        LoyaltyUser user = switch (lifter) {
            case SUPER_ADMIN -> actions.unblockAsSuperAdmin(actor, tenantContext.requireTenantId(), userId, reason);
            case SUPPORT -> {
                if (lookupId == null) {
                    throw LoyaltyException.badRequest("lookup_required",
                            "Look the customer up first and send its lookupId.");
                }
                if (reason == null) {
                    throw LoyaltyException.badRequest("reason_required",
                            "Give a reason. It is kept as a note on the customer.");
                }
                yield actions.unblockFromAdminEndpoint(actor, lookupId, userId, reason);
            }
        };
        log.info("Fraud hold lifted on loyalty user {} in tenant {} by {} as {}",
                userId, user.getTenantId(), actor.uuid(), lifter);
        return ResponseEntity.ok(ApiResult.ok("Fraud hold lifted", UserService.toResponse(user)));
    }
}

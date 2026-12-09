package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.security.AccessPolicy;
import com.innbucks.loyaltyservice.security.TenantContext;
import com.innbucks.loyaltyservice.service.PresenceCodeService;
import com.innbucks.loyaltyservice.service.TillPresence;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * The Super app's half of the customer presence code (2026-12-09, security item
 * #14): a signed-in customer asks for a short-lived code to show at a till. The
 * till presents it instead of typing the phone ({@link TillPresence}).
 *
 * <p>The phone is the token's PROVEN phone ({@link AccessPolicy#ownedPhone()},
 * FC-77): a staff, business or gate token, whatever phone it carries, is
 * {@code 400 NO_PHONE_CLAIM}, like every {@code /me} endpoint. There is no input
 * that names anyone else.
 */
@RestController
@RequestMapping("/loyalty/users/me")
@Tag(name = "Me",
     description = "Self-service endpoints for the authenticated caller — what's in my wallet, " +
                   "what vouchers can I redeem, etc. Resolves identity from the JWT phoneNumber claim.")
@SecurityRequirement(name = "bearerAuth")
public class MePresenceCodeController {

    private final TillPresence tillPresence;
    private final TenantContext tenantContext;

    public MePresenceCodeController(TillPresence tillPresence, TenantContext tenantContext) {
        this.tillPresence = tillPresence;
        this.tenantContext = tenantContext;
    }

    @PostMapping("/presence-code")
    @PreAuthorize("isAuthenticated()")
    @Operation(
            summary = "Get a code to show at a till (customer presence)",
            description = """
                    Returns a short-lived code the customer shows at a till, so the till can look up and spend \
                    their points without typing their phone number: `qrPayload` to render as a QR code for the \
                    till to scan, and `code`, 6 digits the customer can read out when the till cannot scan. Both \
                    are the same code.

                    - Lives `ttlSeconds` (120 by default); `expiresAt` is when it stops working.
                    - One code per customer: asking again replaces the previous one at once.
                    - The first till that uses it keeps it: no other till can. A balance lookup does not use it \
                    up; the burn or checkout that follows does.
                    - Optional `X-Tenant-Id` / `X-Tenant-Code`: the code then works only at that brand's tills. \
                    Without one it works at any brand's till.

                    Treat both values as secrets: show them only on the customer's own screen, never log or send \
                    them anywhere else. Requires a customer session (the token's proven phone); a staff, business \
                    or gate-scanner token is 400 NO_PHONE_CLAIM. Never cached (`no-store`).""")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "201", description = "Code issued",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Code issued", value = """
                                    {
                                      "code": "201 CREATED",
                                      "message": "Presence code issued",
                                      "data": {
                                        "qrPayload": "IBPC1.q2Vx0bT7kH4mN9pR1sW3yA",
                                        "code": "482913",
                                        "expiresAt": "2026-12-09T10:02:00Z",
                                        "ttlSeconds": 120,
                                        "tenantId": null
                                      }
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "NO_PHONE_CLAIM: not a customer session; or BAD_TENANT "
                            + "for an X-Tenant-Id that is not a UUID",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Not a customer session", value = """
                                            {
                                              "code": "NO_PHONE_CLAIM",
                                              "message": "/me endpoints require a customer session with a phoneNumber claim",
                                              "data": null
                                            }
                                            """),
                                    @ExampleObject(name = "Bad tenant id", value = """
                                            {
                                              "code": "BAD_TENANT",
                                              "message": "X-Tenant-Id is not a valid UUID",
                                              "data": null
                                            }
                                            """)
                            })),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401", description = "Missing or invalid bearer token"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "The X-Tenant-Id / X-Tenant-Code names no tenant",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Unknown tenant", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "tenant not found",
                                      "data": null
                                    }
                                    """))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503", description = "Codes cannot be issued right now (Redis unavailable)",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Unavailable", value = """
                                    {
                                      "code": "PRESENCE_UNAVAILABLE",
                                      "message": "Presence codes are unavailable right now. Please try again shortly.",
                                      "data": null
                                    }
                                    """)))
    })
    public ResponseEntity<ApiResult<PresenceCodeResponse>> issue() {
        String phone = AccessPolicy.ownedPhone();
        if (phone == null || phone.isBlank()) {
            throw LoyaltyException.badRequest("NO_PHONE_CLAIM",
                    "/me endpoints require a customer session with a phoneNumber claim");
        }
        UUID tenantId = tenantContext.optionalTenantId();
        PresenceCodeService.Issued issued = tillPresence.codes().issue(phone, tenantId);
        tillPresence.issued();
        PresenceCodeResponse body = new PresenceCodeResponse(issued.qrPayload(), issued.code(),
                issued.expiresAt(), issued.ttlSeconds(), tenantId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.created("Presence code issued", body));
    }

    /**
     * A presence code: two spellings of one code. Never logged; its
     * {@code toString} leaves both out.
     */
    public record PresenceCodeResponse(
            @Schema(example = "IBPC1.q2Vx0bT7kH4mN9pR1sW3yA",
                    description = "Render as a QR code for the till to scan.")
            String qrPayload,
            @Schema(example = "482913", description = "6 digits the customer reads out when the till cannot scan.")
            String code,
            @Schema(example = "2026-12-09T10:02:00Z", description = "When the code stops working.")
            Instant expiresAt,
            @Schema(example = "120", description = "How long the code lives, in seconds.")
            long ttlSeconds,
            @Schema(example = "0a571c1c-7c75-4000-a000-000000000001", nullable = true,
                    description = "The brand the code is limited to, or null for any brand.")
            UUID tenantId) {
        @Override
        public String toString() {
            return "PresenceCodeResponse[expiresAt=" + expiresAt + ", tenantId=" + tenantId + "]";
        }
    }
}

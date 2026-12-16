package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.service.TransferService;
import com.innbucks.loyaltyservice.service.VoucherPlacesService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Two Super app reads that answer "what can I do with what I hold?" before the
 * customer tries it (2026-12-14): the points-transfer rules with the caller's
 * own count, and where one of the caller's vouchers can be spent.
 *
 * <p>Both are keyed by the token's PROVEN phone ({@link MeController#requirePhone},
 * FC-77): a staff, business or gate token is {@code 400 NO_PHONE_CLAIM}, like
 * every {@code /me} read. Neither needs {@code X-Tenant-Id}. Both are advisory
 * reads: the transfer and the redeem decide, with the same rules.
 */
@RestController
@RequestMapping("/loyalty/users/me")
@Tag(name = "Me",
     description = "Self-service endpoints for the authenticated caller — what's in my wallet, " +
                   "what vouchers can I redeem, etc. Resolves identity from the JWT phoneNumber claim.")
@SecurityRequirement(name = "bearerAuth")
public class MeSpendInfoController {

    private static final String NO_PHONE_EXAMPLE = """
            {
              "code": "NO_PHONE_CLAIM",
              "message": "/me endpoints require a customer session with a phoneNumber claim",
              "data": null
            }""";

    private final TransferService transfers;
    private final VoucherPlacesService places;

    public MeSpendInfoController(TransferService transfers, VoucherPlacesService places) {
        this.transfers = transfers;
        this.places = places;
    }

    @GetMapping("/transfer-limits")
    @PreAuthorize("isAuthenticated()")
    @Operation(
            summary = "Get the points-transfer rules and the caller's own transfer count",
            description = """
                    The rules `POST /loyalty/transfer` enforces on this cell, read from the same settings, and \
                    how many transfers the caller's wallet has made in the current window, counted by the same \
                    query the transfer refuses on.

                    - `minPoints`, `wholePointsOnly`: the smallest transfer, in whole points only.
                    - `maxPerWindow`, `window`: at most that many transfers out of the caller's wallet in the \
                    sliding window (ISO-8601 duration). The wallet is the phone's, so the count spans every \
                    program. `maxPerWindow`, `usedInWindow` and `remainingInWindow` are null when this cell \
                    has no count.
                    - `recipientRule` `LOCAL_MOBILE`: a `toPhone` recipient must be a mobile number of \
                    `recipientCountry`.
                    - `maxPointsPerTransfer`, `maxPointsPerWindow`, `pointsTransferredInWindow`, \
                    `pointsLeftInWindow`: present ONLY when this cell enforces the transfer value limits \
                    (2026-12-16), and absent otherwise. A transfer above `maxPointsPerTransfer` is \
                    `400 TRANSFER_ABOVE_MAXIMUM`; one above `pointsLeftInWindow` is \
                    `429 TRANSFER_VALUE_LIMIT_REACHED`.

                    **Advisory.** The transfer is the authority: a transfer made elsewhere a moment ago may \
                    not be counted here yet, and the transfer's own refusal (`429 TRANSFER_LIMIT_REACHED`, \
                    `429 TRANSFER_VALUE_LIMIT_REACHED`, `400 TRANSFER_BELOW_MINIMUM`, …) always wins. A caller with no wallet yet has used 0. \
                    Read-only; no `X-Tenant-Id`; `Cache-Control: no-store`.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Transfer limits retrieved",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Three of twenty used", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Transfer limits retrieved",
                                              "data": {
                                                "minPoints": 1,
                                                "wholePointsOnly": true,
                                                "maxPerWindow": 20,
                                                "window": "PT24H",
                                                "usedInWindow": 3,
                                                "remainingInWindow": 17,
                                                "recipientRule": "LOCAL_MOBILE",
                                                "recipientCountry": "ZW"
                                              }
                                            }"""),
                                    @ExampleObject(name = "No count on this cell", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Transfer limits retrieved",
                                              "data": {
                                                "minPoints": 1,
                                                "wholePointsOnly": true,
                                                "maxPerWindow": null,
                                                "window": "PT24H",
                                                "usedInWindow": null,
                                                "remainingInWindow": null,
                                                "recipientRule": "LOCAL_MOBILE",
                                                "recipientCountry": "ZW"
                                              }
                                            }"""),
                                    @ExampleObject(name = "Value limits enforced on this cell", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Transfer limits retrieved",
                                              "data": {
                                                "minPoints": 1,
                                                "wholePointsOnly": true,
                                                "maxPerWindow": 20,
                                                "window": "PT24H",
                                                "usedInWindow": 3,
                                                "remainingInWindow": 17,
                                                "recipientRule": "LOCAL_MOBILE",
                                                "recipientCountry": "ZW",
                                                "maxPointsPerTransfer": 50000,
                                                "maxPointsPerWindow": 100000,
                                                "pointsTransferredInWindow": 2500,
                                                "pointsLeftInWindow": 97500
                                              }
                                            }""")})),
            @ApiResponse(responseCode = "400",
                    description = "NO_PHONE_CLAIM — not a customer session: the JWT carries no phoneNumber, or is a staff, business or gate-scanner token",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Not a customer session", value = NO_PHONE_EXAMPLE))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid bearer token")
    })
    public ResponseEntity<ApiResult<Dtos.TransferLimitsResponse>> transferLimits() {
        String phone = MeController.requirePhone();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Transfer limits retrieved", transfers.limitsFor(phone)));
    }

    @GetMapping("/vouchers/{voucherId}/where")
    @PreAuthorize("isAuthenticated()")
    @Operation(
            summary = "Where can the caller spend one of their vouchers?",
            description = """
                    The merchants, and their shops, that accept this voucher, worked out by the same rule the \
                    redeem applies: a MERCHANT voucher at its own merchant; a BRAND voucher at every merchant \
                    of the issuing merchant's own business in that program, less the merchants the issuer \
                    excluded and never a partner's (escrow) storefront. ACTIVE merchants and shops only, by \
                    name; a merchant may have no shop listed.

                    A partner voucher is spent only through the partner service it was bought on: it answers \
                    `redeemableIn: "PARTNER"` and an empty `merchants` list. `redeemableIn` is absent on every \
                    other voucher.

                    **Only the voucher's holder** (the caller's own phone) gets an answer; a voucher that is \
                    not theirs, or does not exist, is the same 404. No voucher code is returned. At most 200 \
                    merchants and 200 shops; `truncated` says the list was cut. Call it when the customer opens \
                    one voucher, not for the whole list. Read-only; no `X-Tenant-Id`; `Cache-Control: no-store`.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Voucher places retrieved",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "A brand voucher", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Voucher places retrieved",
                                              "data": {
                                                "voucherId": "5b1f6c2a-9d3e-4f70-8a1b-2c3d4e5f6a7b",
                                                "redeemScope": "BRAND",
                                                "merchants": [
                                                  {
                                                    "merchantId": "b4c0d2e3-2345-6789-abcd-ef0123456789",
                                                    "name": "Chicken Inn",
                                                    "category": "F&B",
                                                    "shops": [
                                                      {
                                                        "shopId": "c7d8e9f0-1234-5678-90ab-cdef12345678",
                                                        "name": "Chicken Inn Westgate",
                                                        "address": "Westgate Shopping Centre, Harare"
                                                      }
                                                    ]
                                                  },
                                                  {
                                                    "merchantId": "d1e2f3a4-5678-90ab-cdef-123456789012",
                                                    "name": "Pizza Inn",
                                                    "category": "F&B",
                                                    "shops": []
                                                  }
                                                ],
                                                "truncated": false
                                              }
                                            }"""),
                                    @ExampleObject(name = "A partner voucher", value = """
                                            {
                                              "code": "200 OK",
                                              "message": "Voucher places retrieved",
                                              "data": {
                                                "voucherId": "7a2b3c4d-5e6f-4a1b-8c2d-3e4f5a6b7c8d",
                                                "redeemScope": "MERCHANT",
                                                "redeemableIn": "PARTNER",
                                                "merchants": [],
                                                "truncated": false
                                              }
                                            }""")})),
            @ApiResponse(responseCode = "400",
                    description = "NO_PHONE_CLAIM — not a customer session; or a voucherId that is not a UUID",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = {
                                    @ExampleObject(name = "Not a customer session", value = NO_PHONE_EXAMPLE),
                                    @ExampleObject(name = "voucherId is not a UUID", value = """
                                            {
                                              "code": "400 BAD_REQUEST",
                                              "message": "Invalid value for 'voucherId'.",
                                              "data": null
                                            }""")})),
            @ApiResponse(responseCode = "401", description = "Missing or invalid bearer token"),
            @ApiResponse(responseCode = "404", description = "No such voucher, or not the caller's: one answer",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = ApiResult.class),
                            examples = @ExampleObject(name = "Unknown or not yours", value = """
                                    {
                                      "code": "404 NOT_FOUND",
                                      "message": "voucher not found",
                                      "data": null
                                    }""")))
    })
    public ResponseEntity<ApiResult<Dtos.VoucherPlacesResponse>> where(
            @Parameter(description = "The voucher's `id`, as `GET /loyalty/users/me/vouchers` returns it.",
                    required = true)
            @PathVariable UUID voucherId) {
        MeController.requirePhone();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok("Voucher places retrieved", places.placesFor(voucherId)));
    }
}

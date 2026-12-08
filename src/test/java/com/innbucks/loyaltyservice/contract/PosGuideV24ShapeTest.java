package com.innbucks.loyaltyservice.contract;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.innbucks.loyaltyservice.controller.QrController;
import com.innbucks.loyaltyservice.controller.RedemptionRateController;
import com.innbucks.loyaltyservice.controller.ShopController;
import com.innbucks.loyaltyservice.controller.TransactionController;
import com.innbucks.loyaltyservice.controller.VoucherController;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.util.VoucherCodes;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins what the InnBucks Loyalty POS Integration Guide v2.4 (the PDF sent to
 * partners) promises about every till call, at the level that needs no
 * database: who may call each endpoint, the JSON field names of each request
 * and response, the request limits the guide quotes, how a voucher code is
 * read, and that no till endpoint documents a 422.
 *
 * <p><b>This test pins a document that is already in partners' hands.</b> If a
 * change makes it fail, the change breaks an integration that was built from
 * that guide. Do not edit this test to make a change pass: either keep the
 * promise, or issue a new guide version first and move this test to it in the
 * same PR, saying so to the owner. Its flow twin, run against Postgres in CI,
 * is {@code PosGuideV24ContractIT}.
 */
class PosGuideV24ShapeTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    // ------------------------------------------------------------------ §1.3 roles

    private static final Set<String> ALL_ROLES =
            Set.of("CUSTOMER", "SHOP_USER", "SHOP_ADMIN", "MERCHANT_ADMIN", "SUPER_ADMIN");

    @Test
    void everyTillEndpoint_admitsTheRolesTheGuidesTableLists() {
        // §1.3: a POS key's token is a SHOP_USER, so every endpoint but QR issue
        // and revoke must admit SHOP_USER; reverse admits it for the key's own sales.
        assertRoles(ShopController.class, "POST", "/loyalty/shops/{shopId}/balance-lookup",
                "SHOP_USER", "SHOP_ADMIN", "MERCHANT_ADMIN", "SUPER_ADMIN");
        assertRoles(TransactionController.class, "POST", "/loyalty/transactions",
                "SHOP_USER", "SHOP_ADMIN", "MERCHANT_ADMIN", "SUPER_ADMIN");
        assertRoles(ShopController.class, "POST", "/loyalty/shops/{shopId}/guest-checkout",
                "SHOP_USER", "SHOP_ADMIN", "MERCHANT_ADMIN", "SUPER_ADMIN");
        assertRoles(TransactionController.class, "POST", "/loyalty/transactions/{id}/reverse",
                "SHOP_USER", "SHOP_ADMIN", "MERCHANT_ADMIN", "SUPER_ADMIN");
        assertRoles(VoucherController.class, "GET", "/loyalty/vouchers/users/by-phone/{phoneNumber}/active",
                ALL_ROLES.toArray(String[]::new));
        assertRoles(VoucherController.class, "POST", "/loyalty/vouchers/redeem",
                ALL_ROLES.toArray(String[]::new));
        assertRoles(TransactionController.class, "POST", "/loyalty/redeem",
                ALL_ROLES.toArray(String[]::new));
        assertRoles(QrController.class, "POST", "/loyalty/qr/issue",
                "CUSTOMER", "SHOP_ADMIN", "MERCHANT_ADMIN", "SUPER_ADMIN");
        assertRoles(QrController.class, "POST", "/loyalty/qr/status",
                ALL_ROLES.toArray(String[]::new));
        assertRoles(VoucherController.class, "POST", "/loyalty/vouchers/codes/{code}/viewed",
                ALL_ROLES.toArray(String[]::new));
        assertRoles(VoucherController.class, "POST", "/loyalty/vouchers/{id}/revoke",
                "SHOP_ADMIN", "MERCHANT_ADMIN", "SUPER_ADMIN");
        assertRoles(TransactionController.class, "GET", "/loyalty/transactions/my-shop",
                "SHOP_USER", "SHOP_ADMIN", "SUPER_ADMIN");
    }

    @Test
    void theRedemptionRate_isReadableByAnySignedInCaller() {
        // "Any authenticated": no role gate on the GET.
        Method m = endpoint(RedemptionRateController.class, "GET", "/loyalty/redemption-rate");
        assertThat(m.getAnnotation(PreAuthorize.class)).isNull();
    }

    // ------------------------------------------------------------------ §8 no 422

    @Test
    void noTillEndpoint_documentsA422() {
        List<Method> till = List.of(
                endpoint(ShopController.class, "POST", "/loyalty/shops/{shopId}/balance-lookup"),
                endpoint(TransactionController.class, "POST", "/loyalty/transactions"),
                endpoint(ShopController.class, "POST", "/loyalty/shops/{shopId}/guest-checkout"),
                endpoint(TransactionController.class, "POST", "/loyalty/transactions/{id}/reverse"),
                endpoint(VoucherController.class, "GET", "/loyalty/vouchers/users/by-phone/{phoneNumber}/active"),
                endpoint(VoucherController.class, "POST", "/loyalty/vouchers/redeem"),
                endpoint(TransactionController.class, "POST", "/loyalty/redeem"),
                endpoint(RedemptionRateController.class, "GET", "/loyalty/redemption-rate"),
                endpoint(QrController.class, "POST", "/loyalty/qr/issue"),
                endpoint(QrController.class, "POST", "/loyalty/qr/status"),
                endpoint(VoucherController.class, "POST", "/loyalty/vouchers/codes/{code}/viewed"),
                endpoint(VoucherController.class, "POST", "/loyalty/vouchers/{id}/revoke"),
                endpoint(TransactionController.class, "GET", "/loyalty/transactions/my-shop"));
        for (Method m : till) {
            ApiResponses responses = m.getAnnotation(ApiResponses.class);
            if (responses == null) continue;
            assertThat(Arrays.stream(responses.value()).map(ApiResponse::responseCode))
                    .as("%s documents a 422, which the guide says no endpoint returns", m)
                    .doesNotContain("422");
        }
    }

    // ------------------------------------------------------------------ field names

    @Test
    void responses_carryEveryFieldTheGuideNames() {
        // §4, and every transaction endpoint (reverse, my-shop).
        assertFields(Dtos.TransactionResponse.class, "id", "type", "amount", "currency", "baseAmount",
                "pointsDelta", "balanceAfter", "ruleId", "campaignId", "shopId", "postedBy", "channel",
                "reference", "invoiceId", "createdAt");
        // §6.1
        assertFields(Dtos.TillBalanceResponse.class, "phoneMasked", "points", "pointsValue", "currency",
                "pointsPerUnit", "accountStatus", "canSpendHere");
        // §6.2
        assertFields(Dtos.VoucherResponse.class, "id", "code", "status", "voucherType", "merchantId",
                "assigneePhone", "assigneeName", "senderName", "usesRemaining", "value", "remainingBalance",
                "currency", "issuedAt", "expiresAt");
        // §6.3
        assertFields(Dtos.RedemptionResponse.class, "redemptionId", "voucherId", "status", "usesRemaining",
                "value", "redeemedAt", "remainingBalance", "currency", "reference", "replayed");
        // §6.5
        assertFields(Dtos.GuestShopCheckoutResponse.class, "shopId", "merchantId", "loyaltyUserId",
                "cashAmount", "pointsEarned", "walletBalanceAfter", "purchaseTransactionId", "pointsRedeemed",
                "pointsValue", "currency", "redemptionTransactionId", "replayed");
        // §7
        assertFields(Dtos.QrPayload.class, "token", "signature", "tenantId", "sourceType", "sourceId",
                "transactionType", "expiresAt");
        assertFields(Dtos.QrStatusResponse.class, "status", "expiresAt", "consumedAt", "transactionId",
                "pointsAwarded");
        assertFields(Dtos.RedemptionRateResponse.class, "pointsPerUnit");
    }

    @Test
    void requests_acceptEveryFieldTheGuideSends() {
        assertFields(Dtos.TransactionRequest.class, "merchantId", "userId", "assigneePhone", "type", "amount",
                "currency", "reference");
        assertFields(Dtos.TillBalanceRequest.class, "phoneNumber");
        assertFields(Dtos.RedeemVoucherRequest.class, "merchantId", "code", "amount", "currency", "reference",
                "userId", "outletCode", "deviceFingerprint", "ipAddress");
        assertFields(Dtos.RedemptionRequest.class, "merchantId", "userId", "assigneePhone", "points", "amount",
                "currency", "reference", "reason");
        assertFields(Dtos.GuestShopCheckoutRequest.class, "phoneNumber", "cashAmount", "pointsValue",
                "currency", "transactionType", "reference");
        assertFields(Dtos.PointsReverseRequestDTO.class, "reason");
        assertFields(Dtos.QrIssueRequest.class, "sourceType", "sourceId", "transactionType", "amount",
                "currency", "ttlSeconds");
        assertFields(Dtos.QrStatusRequest.class, "token");
    }

    // ------------------------------------------------------------------ request limits

    @Test
    void voucherRedeem_acceptsTheGuidesLimits_andRefusesOneCharacterMore() {
        assertValid(redeem("1".repeat(64), "20.00", "R".repeat(100), "USD",
                "O".repeat(80), "D".repeat(128), "I".repeat(64)));
        assertViolation(redeem("1".repeat(65), null, null, null, null, null, null), "code");
        assertViolation(redeem("4829137605128368", null, "R".repeat(101), null, null, null, null), "reference");
        assertViolation(redeem("4829137605128368", null, null, null, "O".repeat(81), null, null), "outletCode");
        assertViolation(redeem("4829137605128368", null, null, null, null, "D".repeat(129), null),
                "deviceFingerprint");
        assertViolation(redeem("4829137605128368", null, null, null, null, null, "I".repeat(65)), "ipAddress");
    }

    @Test
    void voucherRedeem_currencyIsThreeLettersInAnyCase_andAmountIsAboveZero() {
        assertValid(redeem("4829137605128368", null, null, "usd", null, null, null));
        assertValid(redeem("4829137605128368", null, null, "UsD", null, null, null));
        assertViolation(redeem("4829137605128368", null, null, "US", null, null, null), "currency");
        assertViolation(redeem("4829137605128368", null, null, "USDX", null, null, null), "currency");
        assertViolation(redeem("4829137605128368", "0", null, null, null, null, null), "amount");
        assertViolation(redeem("4829137605128368", "-1", null, null, null, null, null), "amount");
    }

    @Test
    void reverseReason_ofTheGuidesLength_isAccepted() {
        assertValid(new Dtos.PointsReverseRequestDTO("r".repeat(192)));
    }

    @Test
    void guestCheckoutReference_ofTheGuidesLength_isAccepted_andOneMoreIsNot() {
        assertValid(new Dtos.GuestShopCheckoutRequest("+263771234567", new BigDecimal("7.00"), null, "USD",
                null, "P".repeat(64)));
        assertViolation(new Dtos.GuestShopCheckoutRequest("+263771234567", new BigDecimal("7.00"), null, "USD",
                null, "P".repeat(65)), "reference");
    }

    // ------------------------------------------------------------------ §6 codes

    @Test
    void aVoucherCode_readsTheSameWithSpacesOrHyphens() {
        String raw = sixteenDigitCode();
        String grouped = raw.substring(0, 4) + " " + raw.substring(4, 8) + " " + raw.substring(8, 12)
                + " " + raw.substring(12);
        String hyphened = grouped.replace(' ', '-');
        assertThat(VoucherCodes.normalize(grouped)).isEqualTo(raw);
        assertThat(VoucherCodes.normalize(hyphened)).isEqualTo(raw);
        assertThat(VoucherCodes.isWellFormedNumeric(raw)).isTrue();
        assertThat(raw).hasSize(16).doesNotStartWith("0");
    }

    @Test
    void aSixteenDigitCodeWithOneDigitWrong_isMistyped_notUnknown() {
        String raw = sixteenDigitCode();
        char last = raw.charAt(15);
        String wrong = raw.substring(0, 15) + (char) ('0' + ((last - '0' + 1) % 10));
        assertThat(VoucherCodes.isMistypedNumeric(wrong)).isTrue();
        assertThat(VoucherCodes.isMistypedNumeric(raw)).isFalse();
    }

    @Test
    void aLegacyTwelveCharacterCode_isNotReadAsMistyped() {
        // §6: legacy 12-character codes stay valid and have no check digit.
        assertThat(VoucherCodes.isMistypedNumeric(VoucherCodes.normalize("k7m2-pq9x-r4tb"))).isFalse();
    }

    // ------------------------------------------------------------------ helpers

    private static String sixteenDigitCode() {
        String first = "482913760512836";
        return first + VoucherCodes.checkDigit(first);
    }

    private static Dtos.RedeemVoucherRequest redeem(String code, String amount, String reference, String currency,
                                                    String outlet, String device, String ip) {
        return new Dtos.RedeemVoucherRequest(null, code, null, outlet, device, ip,
                amount == null ? null : new BigDecimal(amount), reference, currency);
    }

    private static void assertValid(Object request) {
        Set<ConstraintViolation<Object>> v = validator.validate(request);
        assertThat(v).as("violations on %s", request.getClass().getSimpleName()).isEmpty();
    }

    private static void assertViolation(Object request, String field) {
        Set<String> fields = validator.validate(request).stream()
                .map(c -> c.getPropertyPath().toString()).collect(Collectors.toSet());
        assertThat(fields).contains(field);
    }

    /** The record's JSON names: its component names, none renamed or hidden. */
    private static void assertFields(Class<? extends Record> type, String... guideFields) {
        Set<String> names = new LinkedHashSet<>();
        for (RecordComponent c : type.getRecordComponents()) {
            assertThat(c.getAccessor().getAnnotation(JsonIgnore.class))
                    .as("%s.%s is hidden from JSON", type.getSimpleName(), c.getName()).isNull();
            assertThat(c.getAccessor().getAnnotation(JsonProperty.class))
                    .as("%s.%s is renamed on the wire", type.getSimpleName(), c.getName()).isNull();
            names.add(c.getName());
        }
        assertThat(names).as("fields of %s", type.getSimpleName()).contains(guideFields);
    }

    private static void assertRoles(Class<?> controller, String verb, String path, String... guideRoles) {
        Method m = endpoint(controller, verb, path);
        PreAuthorize pre = m.getAnnotation(PreAuthorize.class);
        assertThat(pre).as("%s %s has no role gate", verb, path).isNotNull();
        Set<String> roles = new TreeSet<>();
        Matcher q = Pattern.compile("'([A-Z_]+)'").matcher(pre.value());
        while (q.find()) roles.add(q.group(1));
        assertThat(roles).as("roles on %s %s", verb, path).containsAll(Set.of(guideRoles));
        // A role the guide says cannot call it must not have crept in.
        Set<String> refused = new TreeSet<>(ALL_ROLES);
        refused.removeAll(Set.of(guideRoles));
        if (!refused.isEmpty()) {
            assertThat(roles).as("roles on %s %s", verb, path).doesNotContainAnyElementsOf(refused);
        }
    }

    private static Method endpoint(Class<?> controller, String verb, String path) {
        RequestMapping base = controller.getAnnotation(RequestMapping.class);
        String prefix = base == null || base.value().length == 0 ? "" : base.value()[0];
        for (Method m : controller.getDeclaredMethods()) {
            String[] paths = switch (verb) {
                case "GET" -> m.isAnnotationPresent(GetMapping.class) ? orRoot(m.getAnnotation(GetMapping.class).value(),
                        m.getAnnotation(GetMapping.class).path()) : null;
                case "POST" -> m.isAnnotationPresent(PostMapping.class) ? orRoot(m.getAnnotation(PostMapping.class).value(),
                        m.getAnnotation(PostMapping.class).path()) : null;
                default -> throw new IllegalArgumentException(verb);
            };
            if (paths == null) continue;
            for (String p : paths) {
                if ((prefix + p).equals(path)) return m;
            }
        }
        throw new AssertionError("No " + verb + " " + path + " on " + controller.getSimpleName()
                + " — the guide documents it");
    }

    private static String[] orRoot(String[] value, String[] path) {
        String[] p = value.length > 0 ? value : path;
        return p.length == 0 ? new String[]{""} : p;
    }
}

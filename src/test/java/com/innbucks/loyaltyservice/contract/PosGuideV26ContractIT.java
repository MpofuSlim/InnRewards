package com.innbucks.loyaltyservice.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.RuleAdminService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.service.VoucherService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.MerchantFixtures;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pins what the InnBucks Loyalty POS Integration Guide v2.6 (the PDF sent to
 * partners such as GAAP) promises a till, end to end: a POS API key's till
 * token as user-service mints it, the real security chain, real services and
 * real Postgres. Every call a till makes in a day is driven the way the guide
 * shows it, and the status, the {@code code}, the success {@code message} and
 * the documented fields are asserted.
 *
 * <p><b>This test pins a document that is already in partners' hands.</b> If a
 * change makes it fail, the change breaks an integration that was built from
 * that guide. Do not edit this test to make a change pass: either keep the
 * promise, or issue a new guide version first and move this test to it in the
 * same PR, saying so to the owner. Its no-database twin is
 * {@code PosGuideV26ShapeTest}.
 *
 * <p><b>Moved from v2.4 to v2.6 on 2026-12-09</b>, under exactly that rule.
 * v2.6 makes {@code amount}, {@code currency} and {@code reference} REQUIRED
 * of a till on {@code POST /loyalty/vouchers/redeem} (owner decision), so the
 * two v2.4 cases that redeemed with no {@code amount} now send the bill total
 * instead, and {@link #s66_aTillMustSendAmountCurrencyAndReference()} pins the
 * refusal. The version skips v2.5, which changed no behaviour: it only added
 * guidance about calling the token exchange server-side and about a bodyless
 * 403 from a blocked origin, neither of which this suite can drive.
 */
class PosGuideV26ContractIT extends ControllerSecurityTestBase {

    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;

    @Autowired MerchantService merchantService;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired TransactionService transactionService;
    @Autowired UserService userService;
    @Autowired VoucherService voucherService;
    @Autowired ShopRepository shopRepository;
    @Autowired WalletRepository wallets;
    @Autowired LoyaltyUserRepository loyaltyUsers;
    @Autowired ObjectMapper json;

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;
    private final UUID keyId = UUID.randomUUID();
    private String customerPhone;
    private UUID customerId;

    @BeforeEach
    void seed() {
        asPlatform();
        tenantId = newTenant("pos-guide");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Guide Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null))).id();
        ruleAdminService.createRule(tenantId, merchantId, new Dtos.RuleRequest(null, TransactionType.PURCHASE,
                BigDecimal.ONE, BigDecimal.ONE, null, null, null, null));
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName("Guide Cafe Samora Machel");
        shopId = shopRepository.save(shop).getId();

        customerPhone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        transactionService.post(tenantId, merchantId,
                new Dtos.TransactionRequest(merchantId, null, customerPhone, TransactionType.PURCHASE,
                        new BigDecimal("1000"), "USD", "SEED-" + UUID.randomUUID()),
                EarnChannel.CHECKOUT_S2S);
        userService.promoteByPhone(customerPhone);
        LoyaltyUser u = loyaltyUsers.findByTenantIdAndPhoneNumber(tenantId, customerPhone).orElseThrow();
        customerId = u.getId();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------ §3 envelope, tenant header

    @Test
    void s3_aTenantScopedCallWithNoTenantHeader_isMissingTenant() throws Exception {
        mockMvc.perform(post("/loyalty/transactions")
                        .header("Authorization", bearer(till()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(earnBody(customerPhone, "10.00", ref())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_TENANT"));
    }

    // ------------------------------------------------------------ §4 earn

    @Test
    void s4_anEarn_is201_withTheTransactionResponse() throws Exception {
        String reference = "R".repeat(96);   // "up to 96 characters"
        earn(customerPhone, "25.00", reference)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("201 CREATED"))
                .andExpect(jsonPath("$.message").value("Transaction posted successfully"))
                .andExpect(jsonPath("$.data.id").exists())
                .andExpect(jsonPath("$.data.type").value("PURCHASE"))
                .andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.pointsDelta").value(25))
                .andExpect(jsonPath("$.data.shopId").value(shopId.toString()))
                .andExpect(jsonPath("$.data.postedBy").value(keyId.toString()))
                .andExpect(jsonPath("$.data.reference").value(reference))
                .andExpect(jsonPath("$.data.createdAt").exists());
    }

    @Test
    void s4_theSameReferenceAgain_isRefused_notEarnedTwice() throws Exception {
        String reference = ref();
        earn(customerPhone, "10.00", reference).andExpect(status().isCreated());
        BigDecimal after = balance();
        earn(customerPhone, "10.00", reference)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        assertThat(balance()).isEqualByComparingTo(after);
    }

    @Test
    void s4_anEarnWithNoReference_isReferenceRequired() throws Exception {
        earn(customerPhone, "10.00", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REFERENCE_REQUIRED"));
    }

    @Test
    void s4_bothOrNeitherRecipient_isRecipientRequired_andABadPhoneIsBadPhone() throws Exception {
        mockMvc.perform(post("/loyalty/transactions").headers(tillHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"PURCHASE","amount":10.00,"currency":"USD","reference":"%s"}
                                """.formatted(ref())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RECIPIENT_REQUIRED"));
        earn("12345", "10.00", ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_PHONE"));
    }

    // ------------------------------------------------------------ §5 reverse

    @Test
    void s5_aKeyReversesItsOwnEarn_withNoBody_andOnlyOnce() throws Exception {
        String reference = ref();
        String id = data(earn(customerPhone, "10.00", reference).andExpect(status().isCreated())).get("id").asText();

        mockMvc.perform(post("/loyalty/transactions/{id}/reverse", id).headers(tillHeaders()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Transaction reversed successfully"))
                .andExpect(jsonPath("$.data.type").value("ADJUSTMENT"))
                .andExpect(jsonPath("$.data.reference").value("REV-" + reference));

        mockMvc.perform(post("/loyalty/transactions/{id}/reverse", id).headers(tillHeaders()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REVERSED"));
    }

    @Test
    void s5_aReasonOfTheGuidesLength_isAccepted() throws Exception {
        String id = data(earn(customerPhone, "10.00", ref()).andExpect(status().isCreated())).get("id").asText();
        mockMvc.perform(post("/loyalty/transactions/{id}/reverse", id).headers(tillHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"%s\"}".formatted("r".repeat(192))))
                .andExpect(status().isOk());
    }

    @Test
    void s5_anUnknownTransaction_is404() throws Exception {
        mockMvc.perform(post("/loyalty/transactions/{id}/reverse", UUID.randomUUID()).headers(tillHeaders()))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------ §6.1 balance lookup

    @Test
    void s61_theBalanceLookup_answersEveryDocumentedField() throws Exception {
        lookup(customerPhone)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Balance retrieved"))
                .andExpect(jsonPath("$.data.phoneMasked").exists())
                .andExpect(jsonPath("$.data.points").value(1000))
                .andExpect(jsonPath("$.data.pointsValue").exists())
                .andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.pointsPerUnit").exists())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.canSpendHere").value(true));
    }

    @Test
    void s61_anUnknownPhone_isA200WithNone_neverA404() throws Exception {
        lookup("+26378" + String.format("%07d", Math.floorMod(System.nanoTime() + 7, 10_000_000L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.points").value(0))
                .andExpect(jsonPath("$.data.accountStatus").value("NONE"))
                .andExpect(jsonPath("$.data.canSpendHere").value(false));
    }

    // ------------------------------------------------------------ §6.3 voucher redeem

    @Test
    void s63_aGroupedCode_redeemsPartly_andTheResponseCarriesTheBalance() throws Exception {
        String code = issueVoucher("50.00");
        redeem(grouped(code, ' '), "20.00", "USD", ref())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Voucher redeemed successfully"))
                .andExpect(jsonPath("$.data.redemptionId").exists())
                .andExpect(jsonPath("$.data.voucherId").exists())
                .andExpect(jsonPath("$.data.status").value("PARTIALLY_USED"))
                .andExpect(jsonPath("$.data.usesRemaining").value(1))
                .andExpect(jsonPath("$.data.value").value(20.0))
                .andExpect(jsonPath("$.data.remainingBalance").value(30.0))
                .andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.redeemedAt").exists())
                .andExpect(jsonPath("$.data.replayed").value(false));

        // Hyphens read the same; more than the balance takes only the balance.
        redeem(grouped(code, '-'), "100.00", "usd", ref())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REDEEMED"))
                .andExpect(jsonPath("$.data.usesRemaining").value(0))
                .andExpect(jsonPath("$.data.value").value(30.0))
                .andExpect(jsonPath("$.data.remainingBalance").value(0.0));

        redeem(code, "1.00", "USD", ref())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REDEEMED"));
    }

    @Test
    void s63_aRetryWithTheSameReference_replays_andSpendsNothing_evenForAnotherAmount() throws Exception {
        String code = issueVoucher("50.00");
        String reference = ref();
        JsonNode first = data(redeem(code, "20.00", "USD", reference).andExpect(status().isOk()));

        redeem(code, "35.00", "ZWG", reference)          // currency is not checked on a replay
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.redemptionId").value(first.get("redemptionId").asText()))
                .andExpect(jsonPath("$.data.value").value(20.0))
                .andExpect(jsonPath("$.data.reference").value(reference))
                .andExpect(jsonPath("$.data.replayed").value(true));

        // The balance is untouched: 30 is still there to spend. Since v2.6 a
        // till names the bill total rather than omitting it; an amount at or
        // above what is left still spends everything that is left.
        redeem(code, "30.00", "USD", ref())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(30.0));
    }

    @Test
    void s63_theSameReferenceOnAnotherVoucher_isDuplicateReference() throws Exception {
        String reference = ref();
        redeem(issueVoucher("10.00"), "5.00", "USD", reference).andExpect(status().isOk());
        String other = issueVoucher("10.00");
        redeem(other, "5.00", "USD", reference)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        redeem(other, "10.00", "USD", ref())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(10.0));
    }

    @Test
    void s63_aBillInAnotherCurrency_isCurrencyMismatch_withTheVouchersCurrency() throws Exception {
        String code = issueVoucher("10.00");
        redeem(code, "5.00", "ZWG", ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CURRENCY_MISMATCH"))
                .andExpect(jsonPath("$.data.currency").value("USD"));
        redeem(code, "5.00", "US", ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.currency").exists());
    }

    @Test
    void s63_amountRules_andAMistypedOrUnknownCode() throws Exception {
        String code = issueVoucher("10.00");
        redeem(code, "1.005", "USD", ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AMOUNT_PRECISION"));

        char last = code.charAt(15);
        String mistyped = code.substring(0, 15) + (char) ('0' + ((last - '0' + 1) % 10));
        redeem(mistyped, "1.00", "USD", ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VOUCHER_CODE_MISTYPED"));

        String unknownFirst = "999999999999999";
        String unknown = unknownFirst + com.innbucks.loyaltyservice.util.VoucherCodes.checkDigit(unknownFirst);
        redeem(unknown, "1.00", "USD", ref())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("404 NOT_FOUND"));
    }

    // ------------------------------------------------------------ §6.2 active vouchers

    @Test
    void s66_aTillMustSendAmountCurrencyAndReference() throws Exception {
        // NEW IN v2.6 (owner decision, 2026-12-09). The guide's §6.3 now marks
        // all three Required for a till. Each closes a hole an integrator hit:
        // no reference makes a timed-out retry a second use, no amount spent a
        // USD 50 voucher on a USD 20 bill, no currency spent a ZWG voucher
        // against a USD bill.
        String code = issueVoucher("10.00");

        redeem(code, null, null, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400 BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.data.amount").value("amount is required"))
                .andExpect(jsonPath("$.data.currency").value("currency is required"))
                .andExpect(jsonPath("$.data.reference").value("reference is required"));

        // Each one alone is named, and nothing was spent by any of the refusals.
        redeem(code, "5.00", "USD", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.reference").value("reference is required"));
        redeem(code, "5.00", null, ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.currency").value("currency is required"));
        redeem(code, null, "USD", ref())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.amount").value("amount is required"));

        redeem(code, "10.00", "USD", ref())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(10.0))
                .andExpect(jsonPath("$.data.status").value("REDEEMED"));
    }

    @Test
    void s62_aTillListsTheCustomersVouchers_withoutTheirCodes() throws Exception {
        issueVoucher("10.00");
        mockMvc.perform(get("/loyalty/vouchers/users/by-phone/{phone}/active", customerPhone).headers(tillHeaders()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Active vouchers retrieved successfully"))
                .andExpect(jsonPath("$.data.content[0].id").exists())
                .andExpect(jsonPath("$.data.content[0].code").doesNotExist())
                .andExpect(jsonPath("$.data.content[0].value").value(10.0))
                .andExpect(jsonPath("$.data.content[0].remainingBalance").value(10.0))
                .andExpect(jsonPath("$.data.content[0].currency").value("USD"))
                .andExpect(jsonPath("$.data.page").exists())
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.totalPages").exists())
                .andExpect(jsonPath("$.data.first").exists())
                .andExpect(jsonPath("$.data.last").exists());
    }

    // ------------------------------------------------------------ §6.4 burn + rate

    @Test
    void s64_aBurnByPhone_isOk_andTheSameReferenceReplaysWithNoSecondDebit() throws Exception {
        String reference = ref();
        JsonNode first = data(burn(reference).andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Points redeemed successfully"))
                .andExpect(jsonPath("$.data.status").value("OK"))
                .andExpect(jsonPath("$.data.newBalance").exists()));
        BigDecimal after = balance();
        assertThat(after).isLessThan(new BigDecimal("1000"));

        burn(reference)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.transactionId").value(first.get("transactionId").asText()));
        assertThat(balance()).isEqualByComparingTo(after);
    }

    @Test
    void s64_theRedemptionRate_needsNoTenantHeader() throws Exception {
        mockMvc.perform(get("/loyalty/redemption-rate").header("Authorization", bearer(till())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pointsPerUnit").exists());
    }

    // ------------------------------------------------------------ §6.5 guest checkout

    @Test
    void s65_aSplitCheckout_is201_andTheSameReferenceReplays() throws Exception {
        String reference = ref();
        checkout(reference)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("201 CREATED"))
                .andExpect(jsonPath("$.message").value("Guest checkout completed successfully"))
                .andExpect(jsonPath("$.data.shopId").value(shopId.toString()))
                .andExpect(jsonPath("$.data.merchantId").value(merchantId.toString()))
                .andExpect(jsonPath("$.data.loyaltyUserId").exists())
                .andExpect(jsonPath("$.data.cashAmount").value(7.0))
                .andExpect(jsonPath("$.data.pointsEarned").exists())
                .andExpect(jsonPath("$.data.walletBalanceAfter").exists())
                .andExpect(jsonPath("$.data.purchaseTransactionId").exists())
                .andExpect(jsonPath("$.data.pointsRedeemed").value(500))
                .andExpect(jsonPath("$.data.pointsValue").value(5.0))
                .andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.redemptionTransactionId").exists())
                .andExpect(jsonPath("$.data.replayed").value(false));
        BigDecimal after = balance();

        checkout(reference)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.replayed").value(true));
        assertThat(balance()).isEqualByComparingTo(after);
    }

    // ------------------------------------------------------------ §7 QR

    @Test
    void s7_aTillCannotIssueAQr_andAnUnknownTokenIsTheDocumented404() throws Exception {
        mockMvc.perform(post("/loyalty/qr/issue").headers(tillHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sourceType":"MERCHANT","sourceId":"%s","transactionType":"QR_PAY"}
                                """.formatted(merchantId)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/loyalty/qr/status").headers(tillHeaders())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"qr_unknown_" + UUID.randomUUID().toString().substring(0, 8) + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("This QR code is invalid or has expired."));
    }

    // ------------------------------------------------------------ §10.1 viewed, §10.2 revoke

    @Test
    void s101_viewed_needsNoTenantHeader_andAnswersEvenForAnUnknownCode() throws Exception {
        String code = issueVoucher("10.00");
        for (String c : List.of(code, "1234567812345678")) {
            mockMvc.perform(post("/loyalty/vouchers/codes/{code}/viewed", c)
                            .header("Authorization", bearer(till())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.message").value("Voucher view recorded"))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
    }

    @Test
    void s102_aTillCannotRevoke_aSupervisorCan_andThenTheVoucherIsRevoked() throws Exception {
        Dtos.VoucherResponse voucher = issue("10.00");
        String code = voucher.code();
        UUID voucherId = voucher.id();
        mockMvc.perform(post("/loyalty/vouchers/{id}/revoke", voucherId).headers(tillHeaders()))
                .andExpect(status().isForbidden());

        String supervisor = TestJwtFactory.shopAdmin("sup-" + UUID.randomUUID() + "@test.local",
                merchantId, shopId, jwtSecret);
        mockMvc.perform(post("/loyalty/vouchers/{id}/revoke", voucherId)
                        .header("Authorization", bearer(supervisor))
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Voucher revoked successfully"))
                .andExpect(jsonPath("$.data").doesNotExist());

        redeem(code, "1.00", "USD", ref())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVOKED"));
    }

    // ------------------------------------------------------------ §10.3 my-shop

    @Test
    void s103_theShopFeed_showsEarnsAndBurns_butNoVoucherUse_andNoBalance() throws Exception {
        String earnId = data(earn(customerPhone, "10.00", ref()).andExpect(status().isCreated())).get("id").asText();
        String burnId = data(burn(ref()).andExpect(status().isOk())).get("transactionId").asText();
        String useId = data(redeem(issueVoucher("10.00"), "5.00", "USD", ref())
                .andExpect(status().isOk())).get("redemptionId").asText();

        mockMvc.perform(get("/loyalty/transactions/my-shop").headers(tillHeaders()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].id", hasItem(earnId)))
                .andExpect(jsonPath("$.data.content[?(@.id == '%s')].type".formatted(burnId)).value("REDEMPTION"))
                .andExpect(jsonPath("$.data.content[*].id", not(hasItem(useId))))
                .andExpect(jsonPath("$.data.content[0].balanceAfter").doesNotExist());
    }

    @Test
    void s103_aTokenWithNoShop_isShopRequired() throws Exception {
        String merchantKey = TestJwtFactory.posKey(UUID.randomUUID(), merchantId, null, jwtSecret);
        mockMvc.perform(get("/loyalty/transactions/my-shop")
                        .header("Authorization", bearer(merchantKey))
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SHOP_REQUIRED"));
    }

    // ------------------------------------------------------------ helpers

    private void asPlatform() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "it-fixture", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
    }

    private String till() {
        return TestJwtFactory.posKey(keyId, merchantId, shopId, jwtSecret);
    }

    private org.springframework.http.HttpHeaders tillHeaders() {
        org.springframework.http.HttpHeaders h = new org.springframework.http.HttpHeaders();
        h.set("Authorization", bearer(till()));
        h.set("X-Tenant-Id", tenantId.toString());
        return h;
    }

    private static String ref() {
        return "TILL-1-" + UUID.randomUUID();
    }

    private static String grouped(String code, char sep) {
        return code.substring(0, 4) + sep + code.substring(4, 8) + sep + code.substring(8, 12) + sep
                + code.substring(12);
    }

    private JsonNode data(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString()).get("data");
    }

    private static String earnBody(String phone, String amount, String reference) {
        return reference == null
                ? """
                  {"assigneePhone":"%s","type":"PURCHASE","amount":%s,"currency":"USD"}
                  """.formatted(phone, amount)
                : """
                  {"assigneePhone":"%s","type":"PURCHASE","amount":%s,"currency":"USD","reference":"%s"}
                  """.formatted(phone, amount, reference);
    }

    private ResultActions earn(String phone, String amount, String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/transactions").headers(tillHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .content(earnBody(phone, amount, reference)));
    }

    private ResultActions lookup(String phone) throws Exception {
        return mockMvc.perform(post("/loyalty/shops/{shopId}/balance-lookup", shopId).headers(tillHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumber\":\"%s\"}".formatted(phone)));
    }

    private ResultActions burn(String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/redeem").headers(tillHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"assigneePhone":"%s","amount":2.00,"currency":"USD","reference":"%s"}
                        """.formatted(customerPhone, reference)));
    }

    private ResultActions checkout(String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shopId).headers(tillHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"phoneNumber":"%s","cashAmount":7.00,"pointsValue":5.00,"currency":"USD",
                         "transactionType":"PURCHASE","reference":"%s"}
                        """.formatted(customerPhone, reference)));
    }

    private ResultActions redeem(String code, String amount, String currency, String reference) throws Exception {
        StringBuilder body = new StringBuilder("{\"code\":\"").append(code).append('"');
        if (amount != null) body.append(",\"amount\":").append(amount);
        if (currency != null) body.append(",\"currency\":\"").append(currency).append('"');
        if (reference != null) body.append(",\"reference\":\"").append(reference).append('"');
        body.append(",\"outletCode\":\"HARARE-CBD-01\",\"deviceFingerprint\":\"till-1\"}");
        return mockMvc.perform(post("/loyalty/vouchers/redeem").headers(tillHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.toString()));
    }

    private String issueVoucher(String face) {
        return issue(face).code();
    }

    private Dtos.VoucherResponse issue(String face) {
        asPlatform();
        try {
            return voucherService.issue(tenantId, new Dtos.IssueVoucherRequest(merchantId, null,
                    new BigDecimal(face), "USD", null, null, null, customerId,
                    Voucher.DeliveryChannel.NONE, null));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private BigDecimal balance() {
        return wallets.findFirstByPhoneNumberAndType(customerPhone, Wallet.Type.MAIN)
                .map(Wallet::getBalance).orElse(BigDecimal.ZERO);
    }
}

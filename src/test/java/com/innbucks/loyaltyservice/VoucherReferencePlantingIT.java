package com.innbucks.loyaltyservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-91 end to end — real JWTs, the real security chain, real services, real
 * Postgres with V75 and the {@code uq_voucher_redemption_merchant_reference}
 * index. A customer redeemed their own voucher for a cent under a till's NEXT
 * receipt number; the till's redeem of that voucher under that receipt was
 * then answered with the customer's use ({@code replayed: true}, value 0.01),
 * so a till that took the $20 it asked for off the bill gave it away. Now the
 * customer's reference is their own, and a till's replay answers only a use
 * that till made. The till's own retries, a rotated key's and another merchant
 * admin's, still replay with nothing spent twice.
 */
class VoucherReferencePlantingIT extends ControllerSecurityTestBase {

    // The same overrides as ReferencePlantingIT, TillSplitCheckoutIT and
    // PosGuideV26ContractIT, so this class shares their application context.
    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;

    @Autowired MerchantService merchantService;
    @Autowired TransactionService transactionService;
    @Autowired UserService userService;
    @Autowired VoucherService voucherService;
    @Autowired VoucherRepository voucherRepository;
    @Autowired VoucherRedemptionRepository redemptions;
    @Autowired ShopRepository shopRepository;
    @Autowired LoyaltyUserRepository loyaltyUsers;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;
    private UUID otherShopId;
    private final UUID keyId = UUID.randomUUID();
    private final UUID otherKeyId = UUID.randomUUID();
    private final UUID aliceUuid = UUID.randomUUID();
    private String alicePhone;
    private UUID aliceId;

    @BeforeEach
    void seed() {
        asPlatform();
        tenantId = newTenant("fc91");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Voucher Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null),
                        null, null, null,
                        // Owned by the organization the merchant-admin tokens act for.
                        TestJwtFactory.DEFAULT_ORGANIZATION)).id();
        shopId = shop("Voucher Cafe First Street");
        otherShopId = shop("Voucher Cafe Second Street");

        alicePhone = uniquePhone();
        transactionService.post(tenantId, merchantId,
                new Dtos.TransactionRequest(merchantId, null, alicePhone, TransactionType.PURCHASE,
                        new BigDecimal("1"), "USD", "SEED-" + UUID.randomUUID()),
                EarnChannel.CHECKOUT_S2S);
        userService.promoteByPhone(alicePhone);
        LoyaltyUser alice = loyaltyUsers.findByTenantIdAndPhoneNumber(tenantId, alicePhone).orElseThrow();
        assertThat(alice.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        aliceId = alice.getId();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ---- a customer's use under the till's receipt ----

    @Test
    void aCustomersOwnUse_neverClaimsTheTillsReceipt_soTheTillsRedeemStillSpends() throws Exception {
        String code = issueToAlice("50.00");
        String receipt = receipt();

        // The customer uses one cent of their voucher at the till's merchant,
        // under the till's NEXT receipt number.
        JsonNode theirs = data(redeem(customer(), code, "0.01", receipt).andExpect(status().isOk()));
        assertThat(theirs.get("reference").asText()).as("echoed as sent").isEqualTo(receipt);
        VoucherRedemption stored = redemptions.findById(UUID.fromString(theirs.get("redemptionId").asText()))
                .orElseThrow();
        assertThat(stored.getReference()).isEqualTo("C:" + aliceId + ":" + receipt);
        assertThat(stored.getPostedByStaff()).isFalse();
        assertThat(stored.getRedeemedBy()).isEqualTo(aliceUuid);
        assertThat(stored.getShopId()).isNull();

        // Before the fix: 200 replayed: true, value 0.01, nothing spent; the till
        // took $20 off the bill on the strength of it.
        JsonNode tills = data(redeem(till(keyId, shopId), code, "20.00", receipt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replayed").value(false)));
        assertThat(tills.get("value").decimalValue()).isEqualByComparingTo("20");
        assertThat(remaining(code)).isEqualByComparingTo("29.99");
        VoucherRedemption tillUse = redemptions.findById(UUID.fromString(tills.get("redemptionId").asText()))
                .orElseThrow();
        assertThat(tillUse.getReference()).isEqualTo(receipt);
        assertThat(tillUse.getRedeemedBy()).isEqualTo(keyId);
        assertThat(tillUse.getShopId()).isEqualTo(shopId);
        assertThat(tillUse.getPostedByStaff()).isTrue();
    }

    @Test
    void aUsePlantedBeforeTheFix_isA409ForEveryKindOfTill_andSpendsNothing() throws Exception {
        String code = issueToAlice("50.00");
        String receipt = receipt();
        // The customer's cent, written by the old build: raw receipt, no markers.
        plant(code, receipt);

        for (String token : List.of(till(keyId, shopId), till(otherKeyId, null),
                merchantAdmin(UUID.randomUUID()))) {
            redeem(token, code, "20.00", receipt)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"))
                    .andExpect(jsonPath("$.message")
                            .value("This reference was already used for another voucher redemption."));
        }
        assertThat(remaining(code)).isEqualByComparingTo("49.99");
    }

    // ---- the till's own retries ----

    @Test
    void theTillsOwnRetry_andOneUnderAnotherKeyOfTheSameShop_replay_andSpendOnce() throws Exception {
        String code = issueToAlice("50.00");
        String receipt = receipt();
        String first = data(redeem(till(keyId, shopId), code, "20.00", receipt).andExpect(status().isOk()))
                .get("redemptionId").asText();

        for (String token : List.of(till(keyId, shopId), till(otherKeyId, shopId))) {
            JsonNode again = data(redeem(token, code, "20.00", receipt)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.replayed").value(true)));
            assertThat(again.get("redemptionId").asText()).isEqualTo(first);
            assertThat(again.get("reference").asText()).isEqualTo(receipt);
        }
        assertThat(remaining(code)).as("spent once").isEqualByComparingTo("30");
    }

    @Test
    void aRetryAtAnotherShopOfTheMerchant_isA409() throws Exception {
        String code = issueToAlice("50.00");
        String receipt = receipt();
        redeem(till(keyId, shopId), code, "20.00", receipt).andExpect(status().isOk());

        redeem(till(otherKeyId, otherShopId), code, "20.00", receipt)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        assertThat(remaining(code)).isEqualByComparingTo("30");
    }

    @Test
    void aShoplessKeysRetryUnderTheRotatedKey_andAnotherMerchantAdmins_replay_andSpendOnce() throws Exception {
        String code = issueToAlice("50.00");
        String receipt = receipt();
        String first = data(redeem(till(keyId, null), code, "20.00", receipt).andExpect(status().isOk()))
                .get("redemptionId").asText();

        for (String token : List.of(till(otherKeyId, null), merchantAdmin(UUID.randomUUID()))) {
            JsonNode again = data(redeem(token, code, "20.00", receipt)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.replayed").value(true)));
            assertThat(again.get("redemptionId").asText()).isEqualTo(first);
        }
        assertThat(remaining(code)).as("spent once").isEqualByComparingTo("30");
    }

    // ---- the customer's own retry ----

    @Test
    void aCustomersOwnRetry_replays_andTheirReferenceOnAnotherOfTheirVouchersIsStillA409() throws Exception {
        String code = issueToAlice("50.00");
        String other = issueToAlice("10.00");
        String order = "ORDER-" + UUID.randomUUID();

        String first = data(redeem(customer(), code, "5.00", order).andExpect(status().isOk()))
                .get("redemptionId").asText();
        JsonNode again = data(redeem(customer(), code, "5.00", order)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replayed").value(true)));
        assertThat(again.get("redemptionId").asText()).isEqualTo(first);
        assertThat(again.get("reference").asText()).isEqualTo(order);
        assertThat(remaining(code)).isEqualByComparingTo("45");

        redeem(customer(), other, "5.00", order)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        assertThat(remaining(other)).isEqualByComparingTo("10");
    }

    // ---- a refused use is attributed too ----

    @Test
    void aRefusedUse_recordsWhoWasRefused() throws Exception {
        String code = issueToAlice("50.00");
        jdbc.update("UPDATE vouchers SET status = 'REVOKED' WHERE code = ?", code);

        redeem(till(keyId, shopId), code, "20.00", receipt())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVOKED"));

        UUID voucherId = voucherRepository.findByCode(code).orElseThrow().getId();
        List<VoucherRedemption> refused = redemptions.findAll().stream()
                .filter(r -> r.getVoucherId().equals(voucherId))
                .filter(r -> r.getResult() == VoucherRedemption.Result.REJECTED)
                .toList();
        assertThat(refused).hasSize(1);
        assertThat(refused.get(0).getRedeemedBy()).isEqualTo(keyId);
        assertThat(refused.get(0).getShopId()).isEqualTo(shopId);
        assertThat(refused.get(0).getPostedByStaff()).isTrue();
    }

    // ---- helpers ----

    private void asPlatform() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "it-fixture", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
    }

    private UUID shop(String name) {
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName(name);
        return shopRepository.save(shop).getId();
    }

    /** A voucher held by alice's phone, issued with no message (POS-printed shape). */
    private String issueToAlice(String face) {
        asPlatform();
        try {
            return voucherService.issue(tenantId, new Dtos.IssueVoucherRequest(merchantId, null,
                    new BigDecimal(face), "USD", null, alicePhone, null, null,
                    Voucher.DeliveryChannel.NONE, null)).code();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** A use the old build let the customer write: raw reference, no attribution. */
    private void plant(String code, String reference) {
        Voucher v = voucherRepository.findByCode(code).orElseThrow();
        VoucherRedemption r = new VoucherRedemption();
        r.setTenantId(tenantId);
        r.setVoucherId(v.getId());
        r.setMerchantId(merchantId);
        r.setResult(VoucherRedemption.Result.SUCCESS);
        r.setReference(reference);
        r.setAmount(new BigDecimal("0.0100"));
        r.setBaseAmount(new BigDecimal("0.0100"));
        r.setBalanceAfter(new BigDecimal("49.9900"));
        r.setFirstUse(true);
        redemptions.saveAndFlush(r);
        jdbc.update("UPDATE vouchers SET remaining_balance = 49.99, status = 'PARTIALLY_USED' WHERE id = ?",
                v.getId());
    }

    private BigDecimal remaining(String code) {
        return voucherRepository.findByCode(code).orElseThrow().getRemainingBalance();
    }

    private static String uniquePhone() {
        return "+26377" + String.format("%07d", Math.floorMod(System.nanoTime() ^ UUID.randomUUID().hashCode(),
                10_000_000L));
    }

    private static String receipt() {
        return "TILL-1-" + UUID.randomUUID() + "-VCH";
    }

    private String till(UUID key, UUID shop) {
        return TestJwtFactory.posKey(key, merchantId, shop, jwtSecret);
    }

    /** A merchant admin of the voucher's merchant: no merchant and no shop on the token. */
    private String merchantAdmin(UUID userUuid) {
        return TestJwtFactory.builder("admin-" + userUuid + "@test.local")
                .role("MERCHANT_ADMIN").userId(userUuid).sign(jwtSecret);
    }

    private String customer() {
        return TestJwtFactory.builder("customer-" + UUID.randomUUID() + "@test.local")
                .role("CUSTOMER").tier(1).verified(true).phoneNumber(alicePhone).userId(aliceUuid)
                .sign(jwtSecret);
    }

    // merchantId is in every body: a CUSTOMER or merchant-admin token carries no
    // merchant, and on a till token the claim wins over it anyway.
    private ResultActions redeem(String token, String code, String amount, String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/vouchers/redeem")
                .header("Authorization", bearer(token))
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"merchantId":"%s","code":"%s","amount":%s,"currency":"USD","reference":"%s"}
                        """.formatted(merchantId, code, amount, reference)));
    }

    private JsonNode data(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }
}

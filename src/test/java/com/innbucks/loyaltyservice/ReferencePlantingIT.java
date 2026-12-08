package com.innbucks.loyaltyservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.GuestCheckoutNotifier;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.RuleAdminService;
import com.innbucks.loyaltyservice.service.TicketingLoyaltyService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.service.WalletService;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-78 end to end — real JWTs, the real security chain, real services, real
 * Postgres and its {@code uq_txn_merchant_reference} index. A customer could
 * write into a merchant's reference namespace, and the till's idempotent replay
 * trusted it:
 *
 * <ul>
 *   <li>a customer's own burn under the till's next receipt number turned the
 *       till's real burn for that receipt into a free replay;</li>
 *   <li>a seeded {@code <receipt>:redeem} burn turned the till's checkout into
 *       {@code replayed: true} with neither leg run;</li>
 *   <li>a transfer note or a QR scanner's reference under a receipt number
 *       refused another customer's earn (which a till takes as "already
 *       landed") or burn.</li>
 * </ul>
 *
 * Every case here fails on the code before the fix. The till's and the
 * customer's own retries still replay.
 */
class ReferencePlantingIT extends ControllerSecurityTestBase {

    // The same overrides as TillSplitCheckoutIT and PosGuideV24ContractIT, so this
    // class shares their application context instead of opening another pool.
    @MockitoBean NotificationGateway notificationGateway;
    @MockitoBean MemberActivityNotifier memberNotifier;
    @MockitoBean GuestCheckoutNotifier guestCheckoutNotifier;

    @Autowired MerchantService merchantService;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired TransactionService transactionService;
    @Autowired TicketingLoyaltyService ticketing;
    @Autowired UserService userService;
    @Autowired WalletService walletService;
    @Autowired ShopRepository shopRepository;
    @Autowired LoyaltyUserRepository loyaltyUsers;
    @Autowired LoyaltyTransactionRepository transactions;
    @Autowired ObjectMapper json;

    private UUID tenantId;
    private UUID merchantId;
    private UUID shopId;
    private UUID otherShopId;
    private final UUID keyId = UUID.randomUUID();
    private final UUID otherKeyId = UUID.randomUUID();
    private String alicePhone;
    private UUID aliceId;
    private final UUID aliceUuid = UUID.randomUUID();
    private String bobPhone;

    @BeforeEach
    void seed() {
        asPlatform();
        tenantId = newTenant("fc78");
        merchantId = MerchantFixtures.createAsPlatform(merchantService, tenantId,
                new Dtos.MerchantRequest("Planting Cafe " + UUID.randomUUID(), "F&B", "USD",
                        Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.05"), null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, new BigDecimal("0.10"), null),
                        null, null, null,
                        // Owned by the organization the test's merchant-admin tokens act for.
                        TestJwtFactory.DEFAULT_ORGANIZATION)).id();
        ruleAdminService.createRule(tenantId, merchantId, new Dtos.RuleRequest(null, TransactionType.PURCHASE,
                BigDecimal.ONE, BigDecimal.ONE, null, null, null, null));
        Shop shop = new Shop();
        shop.setTenantId(tenantId);
        shop.setMerchantId(merchantId);
        shop.setName("Planting Cafe First Street");
        shopId = shopRepository.save(shop).getId();
        Shop second = new Shop();
        second.setTenantId(tenantId);
        second.setMerchantId(merchantId);
        second.setName("Planting Cafe Second Street");
        otherShopId = shopRepository.save(second).getId();

        alicePhone = uniquePhone();
        aliceId = seedCustomer(alicePhone);
        bobPhone = uniquePhone();
        seedCustomer(bobPhone);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ---- the till's burn ----

    @Test
    void aCustomersOwnBurn_neverClaimsTheTillsReceipt_soTheTillsBurnStillDebits() throws Exception {
        String receipt = receipt();
        // The customer burns one point at the till's merchant under the till's
        // NEXT receipt number.
        UUID theirs = transactionId(redeem(customer(alicePhone, aliceUuid), byUserId(aliceId, 1, receipt))
                .andExpect(status().isOk()));
        assertThat(transactions.findById(theirs).orElseThrow().getReference())
                .isEqualTo("C:" + aliceId + ":" + receipt);
        assertThat(balance(alicePhone)).isEqualByComparingTo("999");

        // Before the fix: 200 "Points redeemed", the customer's transactionId,
        // nothing debited — a free discount at every visit.
        ResultActions tills = redeem(till(keyId), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Points redeemed successfully"));
        assertThat(transactionId(tills)).isNotEqualTo(theirs);
        assertThat(balance(alicePhone)).isEqualByComparingTo("899");
        assertThat(transactions.findFirstByMerchantIdAndReference(merchantId, receipt))
                .get().extracting(LoyaltyTransaction::getPostedBy).isEqualTo(keyId);
        // V74: what kind of token wrote each row, from the token alone.
        assertThat(transactions.findById(theirs).orElseThrow().getPostedByStaff()).isFalse();
        assertThat(transactions.findById(transactionId(tills)).orElseThrow().getPostedByStaff()).isTrue();
    }

    @Test
    void aBurnPlantedBeforeTheFix_isA409ForTheTill_andDebitsNothing() throws Exception {
        String receipt = receipt();
        // A phone-session customer's 0-point burn, written by the old build: the
        // till's receipt, the customer's account, no userUuid on their token.
        plant(TransactionType.REDEMPTION, aliceId, receipt, null);

        redeem(till(keyId), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"))
                .andExpect(jsonPath("$.message").value("transaction with this merchant reference already exists"))
                .andExpect(jsonPath("$.data").doesNotExist());
        assertThat(balance(alicePhone)).isEqualByComparingTo("1000");
    }

    @Test
    void theTillsOwnRetry_replays_andSoDoesARetryUnderAnotherKeyOfTheSameShop() throws Exception {
        String receipt = receipt();
        UUID first = transactionId(redeem(till(keyId), byPhone(alicePhone, 100, receipt)).andExpect(status().isOk()));

        ResultActions retry = redeem(till(keyId), byPhone(alicePhone, 100, receipt)).andExpect(status().isOk());
        assertThat(transactionId(retry)).isEqualTo(first);
        assertThat(newBalance(retry)).isEqualByComparingTo("900");

        // POS guide §2.4: during a rotation both keys work, so the retry can go
        // out under the new one. A 409 would tell the till nothing was debited.
        ResultActions newKey = redeem(till(otherKeyId), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isOk());
        assertThat(transactionId(newKey)).isEqualTo(first);
        assertThat(balance(alicePhone)).as("debited once").isEqualByComparingTo("900");
    }

    @Test
    void aBurnRetriedAtAnotherShopOfTheMerchant_isA409() throws Exception {
        String receipt = receipt();
        redeem(till(keyId), byPhone(alicePhone, 100, receipt)).andExpect(status().isOk());

        redeem(till(otherKeyId, otherShopId), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        assertThat(balance(alicePhone)).as("debited once").isEqualByComparingTo("900");
    }

    @Test
    void aCustomersOwnRetry_stillReplaysTheirOwnBurn() throws Exception {
        String order = "ORDER-" + UUID.randomUUID();
        String customer = customer(alicePhone, aliceUuid);
        UUID first = transactionId(redeem(customer, byUserId(aliceId, 10, order)).andExpect(status().isOk()));
        UUID again = transactionId(redeem(customer, byUserId(aliceId, 10, order)).andExpect(status().isOk()));

        assertThat(again).isEqualTo(first);
        assertThat(balance(alicePhone)).as("debited once").isEqualByComparingTo("990");
    }

    // ---- a till with no shop on its token (V74 posted_by_staff) ----

    @Test
    void aShoplessKeysBurn_retriedUnderTheRotatedKey_replays_andDebitsOnce() throws Exception {
        // POS guide v2.4 §2.2: a merchant-wide key may name no shop, and its token
        // then has none. §2.4: during a rotation both keys work, so the retry can
        // go out under the new key. Neither the poster nor a shop matches.
        String receipt = receipt();
        UUID first = transactionId(redeem(till(keyId, null), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isOk()));
        LoyaltyTransaction row = transactions.findById(first).orElseThrow();
        assertThat(row.getShopId()).isNull();
        assertThat(row.getPostedByStaff()).isTrue();

        // Before: 409 "nothing was debited", and the till burned again.
        ResultActions retry = redeem(till(otherKeyId, null), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Points redeemed successfully"));
        assertThat(transactionId(retry)).isEqualTo(first);
        assertThat(newBalance(retry)).isEqualByComparingTo("900");
        assertThat(balance(alicePhone)).as("debited once").isEqualByComparingTo("900");
    }

    @Test
    void anotherMerchantAdminsRetry_replays_andDebitsOnce() throws Exception {
        String receipt = receipt();
        UUID first = transactionId(redeem(merchantAdmin(UUID.randomUUID()), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isOk()));

        ResultActions retry = redeem(merchantAdmin(UUID.randomUUID()), byPhone(alicePhone, 100, receipt))
                .andExpect(status().isOk());
        assertThat(transactionId(retry)).isEqualTo(first);
        assertThat(balance(alicePhone)).as("debited once").isEqualByComparingTo("900");
    }

    @Test
    void aCustomersBurnUnderTheReceipt_isA409ForAShoplessTill_markedOrFromBeforeTheMarker() throws Exception {
        // FALSE: a customer's token wrote it. NULL: written before V74, no shop,
        // the plant this fix closes (posted_by the customer's account, or NULL
        // for a phone session).
        String marked = receipt();
        plant(TransactionType.REDEMPTION, aliceId, marked, aliceUuid, null, null, Boolean.FALSE);
        String old = receipt();
        plant(TransactionType.REDEMPTION, aliceId, old, aliceUuid);
        String oldUnattributed = receipt();
        plant(TransactionType.REDEMPTION, aliceId, oldUnattributed, null);

        for (String receipt : List.of(marked, old, oldUnattributed)) {
            for (String token : List.of(till(keyId, null), merchantAdmin(UUID.randomUUID()))) {
                redeem(token, byPhone(alicePhone, 100, receipt))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
            }
        }
        assertThat(balance(alicePhone)).isEqualByComparingTo("1000");
    }

    // ---- the till's checkout ----

    @Test
    void aCheckoutRetriedUnderAnotherKeyOfTheSameShop_replays_andMovesNothing() throws Exception {
        String receipt = receipt();
        checkout(till(keyId), alicePhone, "7.00", "5.00", receipt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.replayed").value(false));
        BigDecimal after = balance(alicePhone);
        assertThat(after).isEqualByComparingTo("507");

        checkout(till(otherKeyId), alicePhone, "7.00", "5.00", receipt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.replayed").value(true));
        assertThat(balance(alicePhone)).isEqualByComparingTo(after);
    }

    @Test
    void aShoplessTokensCheckoutRetry_replaysOnTheShopInTheUrl_andMovesNothing() throws Exception {
        // One merchant admin rings it up at this shop; another (or a merchant-wide
        // key that names no shop) retries it there. The token has no shop, so the
        // shop in the URL decides.
        String receipt = receipt();
        checkout(merchantAdmin(UUID.randomUUID()), shopId, alicePhone, "7.00", "5.00", receipt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.replayed").value(false));
        BigDecimal after = balance(alicePhone);
        assertThat(after).isEqualByComparingTo("507");

        for (String token : List.of(merchantAdmin(UUID.randomUUID()), till(otherKeyId, null))) {
            checkout(token, shopId, alicePhone, "7.00", "5.00", receipt)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.replayed").value(true));
        }
        assertThat(balance(alicePhone)).isEqualByComparingTo(after);
    }

    @Test
    void aShoplessTokensCheckout_isA409WhenTheReceiptWasRungUpAtAnotherShop() throws Exception {
        String receipt = receipt();
        checkout(merchantAdmin(UUID.randomUUID()), otherShopId, alicePhone, "7.00", "5.00", receipt)
                .andExpect(status().isCreated());
        BigDecimal after = balance(alicePhone);

        for (String token : List.of(merchantAdmin(UUID.randomUUID()), till(otherKeyId, null))) {
            checkout(token, shopId, alicePhone, "7.00", "5.00", receipt)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        }
        assertThat(balance(alicePhone)).isEqualByComparingTo(after);
    }

    @Test
    void aQrEarnPlantedAtTheTillsShop_isNotACheckoutReplay() throws Exception {
        String receipt = receipt();
        // Before the fix a scanner chose a QR earn's reference; the row carries
        // the shop that issued the QR.
        plant(TransactionType.PURCHASE, aliceId, receipt, aliceUuid, shopId, EarnChannel.QR_PRESENCE);

        checkout(till(keyId), alicePhone, "0", "5.00", receipt)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        assertThat(balance(alicePhone)).isEqualByComparingTo("1000");
    }

    @Test
    void aSeededRedeemRow_isNotAReplayOfTheTillsCheckout() throws Exception {
        String receipt = receipt();
        // A customer's burn: no shop on the row.
        plant(TransactionType.REDEMPTION, aliceId, receipt + ":redeem", aliceUuid);

        // Before the fix: 201 replayed:true, neither leg run, the $5 points part free.
        checkout(till(keyId), alicePhone, "7.00", "5.00", receipt)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        assertThat(balance(alicePhone)).isEqualByComparingTo("1000");
        assertThat(transactions.findFirstByMerchantIdAndReference(merchantId, receipt)).isEmpty();
    }

    // ---- a transfer note and a QR scanner's reference ----

    @Test
    void aTransferNote_neverRefusesATillsEarnOrBurn() throws Exception {
        String earnReceipt = receipt();
        String burnReceipt = receipt();
        for (String note : List.of(earnReceipt, burnReceipt)) {
            transfer(customer(alicePhone, aliceUuid), aliceId, bobPhone, note).andExpect(status().isOk());
        }

        // Before the fix: 409, which a till reads as "the earn already landed".
        earn(uniquePhone(), "10.00", earnReceipt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.reference").value(earnReceipt));
        redeem(till(keyId), byPhone(bobPhone, 100, burnReceipt))
                .andExpect(status().isOk());
        assertThat(balance(bobPhone)).as("1000, +20 by transfer, -100 burned").isEqualByComparingTo("920");
    }

    @Test
    void aQrScannersReference_neverRefusesATillsEarn() throws Exception {
        String receipt = receipt();
        JsonNode qr = data(mockMvc.perform(post("/loyalty/qr/issue")
                        .header("Authorization", bearer(TestJwtFactory.shopAdmin(
                                "supervisor-" + UUID.randomUUID() + "@test.local", merchantId, shopId, jwtSecret)))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sourceType":"MERCHANT","sourceId":"%s","transactionType":"PURCHASE",
                                 "amount":10.00,"currency":"USD"}
                                """.formatted(merchantId)))
                .andExpect(status().isCreated()));

        UUID scanned = UUID.fromString(data(mockMvc.perform(post("/loyalty/qr/consume")
                        .header("Authorization", bearer(customer(alicePhone, aliceUuid)))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"token":"%s","signature":"%s","userId":"%s","reference":"%s"}
                                """.formatted(qr.get("token").asText(), qr.get("signature").asText(),
                                aliceId, receipt)))
                .andExpect(status().isOk())).get("id").asText());
        assertThat(transactions.findById(scanned).orElseThrow().getReference())
                .isEqualTo("C:" + aliceId + ":" + receipt);

        earn(bobPhone, "10.00", receipt).andExpect(status().isCreated());
    }

    // ---- the ticketing bridge (S2S) ----

    @Test
    void aTicketingEarnReplay_isOnlyTheSameBookingsOwnEarn() {
        UUID organizer = UUID.randomUUID();
        String booking = "bk-" + UUID.randomUUID();
        String phone = "+26378" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        TicketingLoyaltyService.EarnResult first = ticketing.earn(organizer, phone, new BigDecimal("25"), booking);
        assertThat(ticketing.earn(organizer, phone, new BigDecimal("25"), booking).replayed()).isTrue();

        // Another phone under the same booking reference used to be told "replayed"
        // with the first phone's earn.
        char last = phone.charAt(phone.length() - 1);
        String other = phone.substring(0, phone.length() - 1) + (char) ('0' + (last - '0' + 1) % 10);
        assertThatThrownBy(() -> ticketing.earn(organizer, other, new BigDecimal("25"), booking))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DUPLICATE_REFERENCE"));
        assertThat(first.replayed()).isFalse();
        // No token on the S2S path: the marker is NULL, never a guess.
        assertThat(transactions.findById(first.transactionId()).orElseThrow().getPostedByStaff()).isNull();
    }

    // ---- helpers ----

    private void asPlatform() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "it-fixture", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
    }

    /** A spendable customer holding 1000 points. Wallets are global per phone. */
    private UUID seedCustomer(String phone) {
        transactionService.post(tenantId, merchantId,
                new Dtos.TransactionRequest(merchantId, null, phone, TransactionType.PURCHASE,
                        new BigDecimal("1000"), "USD", "SEED-" + UUID.randomUUID()),
                EarnChannel.CHECKOUT_S2S);
        userService.promoteByPhone(phone);
        LoyaltyUser u = loyaltyUsers.findByTenantIdAndPhoneNumber(tenantId, phone).orElseThrow();
        assertThat(u.getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
        assertThat(balance(phone)).isEqualByComparingTo("1000");
        return u.getId();
    }

    /** A row written straight into the ledger, as the old build let a customer write it. */
    private void plant(TransactionType type, UUID userId, String reference, UUID postedBy) {
        plant(type, userId, reference, postedBy, null, null);
    }

    private void plant(TransactionType type, UUID userId, String reference, UUID postedBy, UUID shop,
                       EarnChannel channel) {
        plant(type, userId, reference, postedBy, shop, channel, null);
    }

    private void plant(TransactionType type, UUID userId, String reference, UUID postedBy, UUID shop,
                       EarnChannel channel, Boolean postedByStaff) {
        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setPostedByStaff(postedByStaff);
        t.setShopId(shop);
        t.setChannel(channel);
        t.setTenantId(tenantId);
        t.setMerchantId(merchantId);
        t.setUserId(userId);
        t.setType(type);
        t.setPointsDelta(BigDecimal.ZERO);
        t.setAmount(new BigDecimal("0.0010"));
        t.setCurrency("USD");
        t.setReference(reference);
        t.setPostedBy(postedBy);
        transactions.saveAndFlush(t);
    }

    private static String uniquePhone() {
        return "+26377" + String.format("%07d", Math.floorMod(System.nanoTime() ^ UUID.randomUUID().hashCode(),
                10_000_000L));
    }

    private static String receipt() {
        return "TILL-1-" + UUID.randomUUID();
    }

    private BigDecimal balance(String phone) {
        return walletService.mainWallet(phone).getBalance();
    }

    private String till(UUID key) {
        return till(key, shopId);
    }

    private String till(UUID key, UUID shop) {
        return TestJwtFactory.posKey(key, merchantId, shop, jwtSecret);
    }

    /** A merchant admin of the seeded merchant's organization: no merchant and no shop on the token. */
    private String merchantAdmin(UUID userUuid) {
        return TestJwtFactory.builder("admin-" + userUuid + "@test.local")
                .role("MERCHANT_ADMIN").userId(userUuid).sign(jwtSecret);
    }

    private String customer(String phone, UUID userUuid) {
        return TestJwtFactory.builder("customer-" + UUID.randomUUID() + "@test.local")
                .role("CUSTOMER").tier(1).verified(true).phoneNumber(phone).userId(userUuid).sign(jwtSecret);
    }

    private ResultActions redeem(String token, String body) throws Exception {
        return mockMvc.perform(post("/loyalty/redeem")
                .header("Authorization", bearer(token))
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    // merchantId is in every body: a CUSTOMER token carries no merchant, and on a
    // till token the claim wins over it anyway.
    private String byPhone(String phone, int points, String reference) {
        return """
               {"merchantId":"%s","assigneePhone":"%s","points":%d,"reason":"till burn","reference":"%s"}
               """.formatted(merchantId, phone, points, reference);
    }

    private String byUserId(UUID userId, int points, String reference) {
        return """
               {"merchantId":"%s","userId":"%s","points":%d,"reason":"coffee","reference":"%s"}
               """.formatted(merchantId, userId, points, reference);
    }

    private ResultActions earn(String phone, String amount, String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/transactions")
                .header("Authorization", bearer(till(keyId)))
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"assigneePhone":"%s","type":"PURCHASE","amount":%s,"currency":"USD","reference":"%s"}
                        """.formatted(phone, amount, reference)));
    }

    private ResultActions checkout(String token, String phone, String cash, String pointsValue, String reference)
            throws Exception {
        return checkout(token, shopId, phone, cash, pointsValue, reference);
    }

    private ResultActions checkout(String token, UUID shop, String phone, String cash, String pointsValue,
                                   String reference) throws Exception {
        return mockMvc.perform(post("/loyalty/shops/{shopId}/guest-checkout", shop)
                .header("Authorization", bearer(token))
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"phoneNumber":"%s","cashAmount":%s,"pointsValue":%s,"reference":"%s"}
                        """.formatted(phone, cash, pointsValue, reference)));
    }

    private ResultActions transfer(String token, UUID fromUserId, String toPhone, String note) throws Exception {
        return mockMvc.perform(post("/loyalty/transfer")
                .header("Authorization", bearer(token))
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"fromUserId":"%s","toPhone":"%s","points":10,"reason":"%s"}
                        """.formatted(fromUserId, toPhone, note)));
    }

    private JsonNode data(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }

    private UUID transactionId(ResultActions result) throws Exception {
        return UUID.fromString(data(result).get("transactionId").asText());
    }

    private BigDecimal newBalance(ResultActions result) throws Exception {
        return data(result).get("newBalance").decimalValue();
    }
}

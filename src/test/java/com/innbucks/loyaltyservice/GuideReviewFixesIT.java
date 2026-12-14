package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.QrToken;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.service.MerchantService;
import com.innbucks.loyaltyservice.service.QrService;
import com.innbucks.loyaltyservice.service.TransactionService;
import com.innbucks.loyaltyservice.service.TransferService;
import com.innbucks.loyaltyservice.service.UserService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The 2026-12-14 fixes against real Postgres:
 * <ul>
 *   <li>a customer who has never used a program scans its merchant QR with no
 *       {@code userId}: their account is created from their proven phone, once,
 *       and only for a QR that verifies;</li>
 *   <li>a QR consume of an unknown token is stored as QR_NOT_FOUND (V80 widens
 *       the CHECK) and never blocks; a customer retrying their own expired
 *       voucher is recorded and never blocked; guessing still blocks;</li>
 *   <li>a points transfer note is stored in a VARCHAR(100), so the request
 *       refuses more than 100 characters instead of failing at the INSERT.</li>
 * </ul>
 */
class GuideReviewFixesIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenants;
    @Autowired MerchantService merchantService;
    @Autowired UserService userService;
    @Autowired TransactionService transactionService;
    @Autowired TransferService transferService;
    @Autowired QrService qrService;
    @Autowired LoyaltyUserRepository users;
    @Autowired com.innbucks.loyaltyservice.service.FraudService fraudService;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean UserServiceClient userServiceClient;

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private UUID tenantId;
    private UUID merchantId;

    @BeforeEach
    void seed() {
        when(userServiceClient.getCustomerTier(anyString()))
                .thenAnswer(inv -> Optional.of(new com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO(
                        inv.getArgument(0), 1, 2)));
        Tenant t = new Tenant();
        t.setCode("gfix-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("Guide review fixes");
        tenantId = tenants.save(t).getId();
        merchantId = merchantService.create(tenantId,
                new Dtos.MerchantRequest("Guide Fix Store " + UUID.randomUUID().toString().substring(0, 6),
                        "Retail", "USD", Merchant.BillingCycle.MONTHLY,
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null),
                        new Dtos.FeeModel(Merchant.FeeType.FIXED, BigDecimal.ZERO, null))).id();
    }

    private static String uniquePhone() {
        return "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
    }

    private static void as(String phone, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken("it-caller", null,
                java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(null, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private Dtos.QrPayload merchantQr() {
        // The fixture runs as SUPER_ADMIN, who administers every merchant.
        return qrService.issue(tenantId, new Dtos.QrIssueRequest(QrToken.SourceType.MERCHANT, merchantId,
                TransactionType.QR_PAY, new BigDecimal("10.00"), "USD", null));
    }

    private int accounts(String phone) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_users WHERE tenant_id = ? AND phone_number = ?",
                Integer.class, tenantId, phone);
    }

    // ------------------------------------------------------------ QR consume without userId

    @Test
    void aFirstTimeCustomer_scansTheBrandsQr_withNoUserId_andGetsAnAccountAndTheEarn() {
        Dtos.QrPayload qr = merchantQr();
        String phone = uniquePhone();
        as(phone, "ROLE_CUSTOMER");

        Dtos.TransactionResponse earned = qrService.consume(tenantId,
                new Dtos.QrConsumeRequest(qr.token(), qr.signature(), null, "SCAN-1"));

        LoyaltyUser created = users.findByTenantIdAndPhoneNumber(tenantId, phone).orElseThrow();
        assertThat(created.getStatus())
                .as("an unregistered phone's first account is PENDING, like any first earn")
                .isEqualTo(LoyaltyUser.Status.PENDING);
        assertThat(created.getMerchantId()).isEqualTo(merchantId);
        assertThat(earned.type()).isEqualTo(TransactionType.QR_PAY);
        assertThat(earned.reference()).isEqualTo("C:" + created.getId() + ":SCAN-1");
        assertThat(jdbc.queryForObject("SELECT user_id FROM loyalty_transactions WHERE id = ?", UUID.class,
                earned.id())).isEqualTo(created.getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE phone_number = ? AND type = 'MAIN'",
                Integer.class, phone)).isEqualTo(1);
    }

    @Test
    void aReturningCustomer_withNoUserId_isCreditedOnTheirExistingAccount() {
        String phone = uniquePhone();
        LoyaltyUser existing = userService.findOrEnrol(tenantId, phone, merchantId);
        Dtos.QrPayload qr = merchantQr();
        as(phone, "ROLE_CUSTOMER");

        Dtos.TransactionResponse earned = qrService.consume(tenantId,
                new Dtos.QrConsumeRequest(qr.token(), qr.signature(), null, null));

        assertThat(jdbc.queryForObject("SELECT user_id FROM loyalty_transactions WHERE id = ?", UUID.class,
                earned.id())).isEqualTo(existing.getId());
        assertThat(accounts(phone)).isEqualTo(1);
    }

    @Test
    void aRefusedScan_withNoUserId_createsNoAccount() {
        Dtos.QrPayload qr = merchantQr();
        String phone = uniquePhone();
        as(phone, "ROLE_CUSTOMER");

        assertThatThrownBy(() -> qrService.consume(tenantId,
                new Dtos.QrConsumeRequest("no-such-token-" + UUID.randomUUID(), "sig", null, null)))
                .isInstanceOf(LoyaltyException.class)
                .hasFieldOrPropertyWithValue("code", "NOT_FOUND");
        assertThatThrownBy(() -> qrService.consume(tenantId,
                new Dtos.QrConsumeRequest(qr.token(), "forged-signature", null, null)))
                .hasFieldOrPropertyWithValue("code", "BAD_SIGNATURE");

        assertThat(accounts(phone)).isZero();
    }

    @Test
    void aStaffCaller_withNoUserId_getsTheValidationAnswerItAlwaysGot() {
        Dtos.QrPayload qr = merchantQr();
        as(uniquePhone(), "ROLE_SHOP_ADMIN");

        assertThatThrownBy(() -> qrService.consume(tenantId,
                new Dtos.QrConsumeRequest(qr.token(), qr.signature(), null, null)))
                .isInstanceOf(LoyaltyDataException.class)
                .satisfies(e -> {
                    LoyaltyDataException d = (LoyaltyDataException) e;
                    assertThat(d.getCode()).isEqualTo("400 BAD_REQUEST");
                    assertThat(d.getMessage()).isEqualTo("Validation failed");
                    assertThat(d.getData()).isEqualTo(Map.of("userId", "must not be null"));
                });
    }

    @Test
    void twoFirstScansAtOnce_bySameNewPhone_makeOneAccount_andBothEarn() throws Exception {
        Dtos.QrPayload first = merchantQr();
        Dtos.QrPayload second = merchantQr();
        String phone = uniquePhone();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> results = new ArrayList<>();
        try {
            for (Dtos.QrPayload qr : List.of(first, second)) {
                results.add(pool.submit(() -> {
                    as(phone, "ROLE_CUSTOMER");
                    try {
                        go.await();
                        return qrService.consume(tenantId,
                                new Dtos.QrConsumeRequest(qr.token(), qr.signature(), null, null));
                    } catch (Exception e) {
                        return e;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            go.countDown();
            for (Future<Object> f : results) {
                assertThat(f.get(60, TimeUnit.SECONDS)).isInstanceOf(Dtos.TransactionResponse.class);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(accounts(phone)).isEqualTo(1);
    }

    // ------------------------------------------------------------ the fraud hold counts guessing only

    @Test
    void unknownQrTokens_areStoredAsQrNotFound_andNeverBlockTheCustomer() {
        String phone = uniquePhone();
        LoyaltyUser scanner = userService.findOrEnrol(tenantId, phone, merchantId);
        as(phone, "ROLE_CUSTOMER");
        for (int i = 0; i < 7; i++) {
            String token = "no-such-token-" + UUID.randomUUID();
            assertThatThrownBy(() -> qrService.consume(tenantId,
                    new Dtos.QrConsumeRequest(token, "sig", null, null)))
                    .hasFieldOrPropertyWithValue("code", "NOT_FOUND");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fraud_attempts WHERE caller_phone = ? "
                + "AND reason = 'QR_NOT_FOUND'", Integer.class, phone))
                .as("V80 accepts the new reason, and every refusal is still evidence").isEqualTo(7);
        assertThat(users.findById(scanner.getId()).orElseThrow().getStatus()).isEqualTo(LoyaltyUser.Status.ACTIVE);
    }

    @Test
    void retryingAnOwnExpiredVoucher_isRecorded_neverBlocks_whileGuessingStillDoes() {
        String phone = uniquePhone();
        LoyaltyUser customer = userService.findOrEnrol(tenantId, phone, merchantId);
        as(phone, "ROLE_CUSTOMER");
        for (int i = 0; i < 7; i++) {
            fraudService.record(tenantId, null, merchantId, "4829137605128368",
                    com.innbucks.loyaltyservice.entity.FraudAttempt.Reason.EXPIRED, "redemption after expiry",
                    null, null);
        }
        assertThat(users.findById(customer.getId()).orElseThrow().getStatus())
                .isEqualTo(LoyaltyUser.Status.ACTIVE);

        for (int i = 0; i < 5; i++) {
            fraudService.record(tenantId, null, merchantId, "48291376051283" + (10 + i),
                    com.innbucks.loyaltyservice.entity.FraudAttempt.Reason.INVALID_CODE, "voucher not found",
                    null, null);
        }
        assertThat(users.findById(customer.getId()).orElseThrow().getStatus())
                .isEqualTo(LoyaltyUser.Status.BLOCKED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fraud_attempts WHERE caller_phone = ?",
                Integer.class, phone)).isEqualTo(12);
    }

    // ------------------------------------------------------------ transfer note length

    @Test
    void aTransferNote_isBoundedToWhatTheLedgerCanStore() {
        String sender = uniquePhone();
        LoyaltyUser from = userService.findOrEnrol(tenantId, sender, merchantId);
        transactionService.adjust(tenantId, from.getId(), merchantId, new BigDecimal("100"), "seed");
        as(sender, "ROLE_CUSTOMER");

        String fits = "n".repeat(100);
        transferService.transfer(tenantId, new Dtos.TransferRequest(from.getId(), null, uniquePhone(),
                new BigDecimal("10"), fits));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_transactions WHERE user_id = ? "
                + "AND type = 'TRANSFER' AND reference = ?", Integer.class, from.getId(), fits)).isEqualTo(1);

        // What the request used to accept: the column refuses it at the INSERT.
        String tooLong = "n".repeat(101);
        assertThatThrownBy(() -> transferService.transfer(tenantId, new Dtos.TransferRequest(from.getId(), null,
                uniquePhone(), new BigDecimal("10"), tooLong)))
                .isInstanceOf(DataIntegrityViolationException.class);

        // ... so the request refuses it first, with the standard field answer.
        assertThat(validator.validate(new Dtos.TransferRequest(from.getId(), null, uniquePhone(),
                new BigDecimal("10"), tooLong)))
                .extracting(v -> v.getPropertyPath().toString())
                .containsExactly("reason");
        assertThat(validator.validate(new Dtos.TransferRequest(from.getId(), null, uniquePhone(),
                new BigDecimal("10"), fits))).isEmpty();
    }
}

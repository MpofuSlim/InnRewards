package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.MemberActivityNotifier;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pins the A01 per-merchant guard on {@link TransactionService#reverse}: a
 * merchant-scoped caller (SHOP_ADMIN carries a merchantId claim) may only
 * reverse its OWN merchant's transactions, and the guard fires before any
 * money moves. Tenant-admins / SUPER_ADMIN (no merchant claim) bypass, exactly
 * like the voucher-redeem WRONG_MERCHANT check.
 */
class TransactionServiceTest {

    private final LoyaltyTransactionRepository transactions = mock(LoyaltyTransactionRepository.class);
    private final UserService users = mock(UserService.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final WalletService walletService = mock(WalletService.class);
    private final RulesEngine rulesEngine = mock(RulesEngine.class);
    private final LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);
    private final MemberActivityNotifier memberNotifier = mock(MemberActivityNotifier.class);
    // Real properties record: the compact constructor fills the defaults, so
    // this is exactly the shipped configuration (both earn guards ON).
    private final com.innbucks.loyaltyservice.config.LoyaltyProperties props =
            new com.innbucks.loyaltyservice.config.LoyaltyProperties(null, null, null, null, null, null, null);
    private final FraudService fraudService = mock(FraudService.class);
    // Mockito default (false) = "recipient is not staff", so every pre-existing
    // case runs exactly as before the guard existed.
    private final StaffRegistry staffRegistry = mock(StaffRegistry.class);

    /** Real FX service on a USD-only allowlist: USD converts by identity without
     *  touching the repository, so no stubbing is needed. */
    private final ExchangeRateService fx = new ExchangeRateService(
            mock(com.innbucks.loyaltyservice.repository.ExchangeRateRepository.class),
            new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
            new java.math.BigDecimal("25"));

    // Real MerchantAuthz over mocked repositories, so the F05 object-level
    // ownership guard on reverse is genuinely exercised (not stubbed away).
    private final com.innbucks.loyaltyservice.repository.MerchantRepository merchantRepo =
            mock(com.innbucks.loyaltyservice.repository.MerchantRepository.class);
    private final com.innbucks.loyaltyservice.repository.ShopRepository shopRepo =
            mock(com.innbucks.loyaltyservice.repository.ShopRepository.class);
    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz =
            new com.innbucks.loyaltyservice.security.MerchantAuthz(merchantRepo, shopRepo);

    private final TransactionService service = new TransactionService(
            transactions, users, merchants, walletService, rulesEngine, metrics, memberNotifier,
            props, fraudService, staffRegistry,
            new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"), fx,
            merchantAuthz);

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT_A = UUID.randomUUID();
    private static final UUID MERCHANT_B = UUID.randomUUID();
    private static final UUID ORG_A = UUID.randomUUID();
    private static final UUID ORG_B = UUID.randomUUID();

    /** Stub a merchant row in this tenant for MerchantAuthz's findById. */
    private void merchantExists(UUID merchantId, UUID organizationId) {
        com.innbucks.loyaltyservice.entity.Merchant m =
                mock(com.innbucks.loyaltyservice.entity.Merchant.class);
        when(m.getId()).thenReturn(merchantId);
        when(m.getTenantId()).thenReturn(TENANT);
        when(m.getOrganizationId()).thenReturn(organizationId);
        when(merchantRepo.findById(merchantId)).thenReturn(Optional.of(m));
    }

    private static void authenticateAsMerchantAdmin(UUID organizationId) {
        var auth = new UsernamePasswordAuthenticationToken(
                "admin@test.local", null, List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
        auth.setDetails(new CallerDetails(null, null, null, null, organizationId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static void authenticateAsSuperAdmin() {
        var auth = new UsernamePasswordAuthenticationToken(
                "root@test.local", null, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    private static void authenticateAsMerchant(UUID merchantId) {
        var auth = new UsernamePasswordAuthenticationToken(
                "caller@test.local", null, List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        auth.setDetails(new CallerDetails(merchantId, null, null, null));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private LoyaltyTransaction original(UUID merchantId, LoyaltyTransaction.Status status) {
        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setId(UUID.randomUUID());
        t.setTenantId(TENANT);
        t.setMerchantId(merchantId);
        t.setUserId(UUID.randomUUID());
        t.setType(TransactionType.PURCHASE);
        t.setPointsDelta(new BigDecimal("100"));
        t.setStatus(status);
        when(transactions.lockById(t.getId())).thenReturn(Optional.of(t));
        return t;
    }

    @Test
    void reverse_crossMerchantShopAdmin_isRejected_andNeverDebits() {
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.POSTED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsMerchant(MERCHANT_B); // SHOP_ADMIN pinned to a different merchant

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "refund"))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("NOT_MERCHANT_OWNER"));

        // Guard fires before the compensating credit is written or applied.
        assertThat(orig.getStatus()).isEqualTo(LoyaltyTransaction.Status.POSTED);
        verify(transactions, never()).saveAndFlush(any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void reverse_ownMerchantShopAdmin_passesGuard() {
        // Same merchant → guard passes. We short-circuit on the ALREADY_REVERSED
        // check right after the (passed) merchant guard so we don't have to stub
        // the whole wallet-credit path — the assertion is that NOT_MERCHANT_OWNER
        // did NOT fire for the owning merchant.
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.REVERSED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsMerchant(MERCHANT_A);

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "refund"))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("ALREADY_REVERSED"));
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void reverse_merchantAdminWhoseOrgOwnsTheMerchant_passesGuard() {
        // F05: a MERCHANT_ADMIN carries no merchantId claim, only its org. When
        // that org owns the transaction's merchant the guard passes, so we reach
        // ALREADY_REVERSED — proving the guard does not block the legitimate admin.
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.REVERSED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsMerchantAdmin(ORG_A);

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "refund"))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("ALREADY_REVERSED"));
    }

    @Test
    void reverse_merchantAdminOfAnotherOrg_isRejected_andNeverDebits() {
        // F05, the hole this closes: a MERCHANT_ADMIN of org B could reverse a
        // sibling business's transaction in the shared tenant, because the old
        // guard only compared a (null) merchantId claim. It is now refused.
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.POSTED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsMerchantAdmin(ORG_B);

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "refund"))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("NOT_MERCHANT_OWNER"));

        assertThat(orig.getStatus()).isEqualTo(LoyaltyTransaction.Status.POSTED);
        verify(transactions, never()).saveAndFlush(any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void reverse_superAdmin_bypassesTheMerchantGuard() {
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.REVERSED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsSuperAdmin();

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "refund"))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("ALREADY_REVERSED"));
    }

    @Test
    void reverse_transferLeg_isRefused_andNeverDebits() {
        // F13: a transfer is two independent legs. Reversing one leg would mint
        // points. Refused outright — even for SUPER_ADMIN, which clears the
        // merchant guard, so this proves the TRANSFER refusal, not the authz.
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.POSTED);
        orig.setType(TransactionType.TRANSFER);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsSuperAdmin();

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "undo"))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("TRANSFER_NOT_REVERSIBLE"));

        assertThat(orig.getStatus()).isEqualTo(LoyaltyTransaction.Status.POSTED);
        verify(transactions, never()).saveAndFlush(any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    // --- A04: amount validation + no-mint-from-nothing reversal --------------

    @Test
    void post_negativeAmount_isRejected_andNeverTouchesTheWallet() {
        UUID userId = UUID.randomUUID();
        com.innbucks.loyaltyservice.entity.Merchant m =
                mock(com.innbucks.loyaltyservice.entity.Merchant.class);
        when(m.getStatus()).thenReturn(com.innbucks.loyaltyservice.entity.Merchant.Status.ACTIVE);
        when(merchants.requireMerchant(TENANT, MERCHANT_A)).thenReturn(m);
        when(users.require(TENANT, userId))
                .thenReturn(mock(com.innbucks.loyaltyservice.entity.LoyaltyUser.class));

        com.innbucks.loyaltyservice.dto.Dtos.TransactionRequest req =
                new com.innbucks.loyaltyservice.dto.Dtos.TransactionRequest(
                        null, userId, null, TransactionType.PURCHASE,
                        new BigDecimal("-5"), null, null);

        assertThatThrownBy(() -> service.post(TENANT, MERCHANT_A, req, null,
                com.innbucks.loyaltyservice.entity.EarnChannel.CHECKOUT_S2S))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("INVALID_AMOUNT"));
        // Never reaches the rules engine or the wallet.
        verify(rulesEngine, never()).evaluate(any(), any(), any(), any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void reverse_originalNeverCreditedWallet_creditsNothing() {
        // The "points from nothing" guard: the original's stored pointsDelta is
        // 100, but the LEDGER shows it never actually moved the wallet
        // (appliedForTransaction == 0 — e.g. a non-positive earn post() declined
        // to apply). The reversal must NOT credit 100 back; it compensates only
        // what the ledger says moved (0), so no wallet apply happens.
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.POSTED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsMerchant(MERCHANT_A);
        when(walletService.appliedForTransaction(orig.getId())).thenReturn(BigDecimal.ZERO);

        var resp = service.reverse(TENANT, orig.getId(), "refund");

        assertThat(orig.getStatus()).isEqualTo(LoyaltyTransaction.Status.REVERSED);
        assertThat(resp.pointsDelta()).isEqualByComparingTo("0");
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    // --- The reversal's reference fits its column ----------------------------

    @Test
    void reversalReference_isCutToTheColumn_andNeverSplitsACharacter() throws Exception {
        int column = LoyaltyTransaction.class.getDeclaredField("reference")
                .getAnnotation(jakarta.persistence.Column.class).length();
        assertThat(TransactionService.REFERENCE_MAX).isEqualTo(column);

        assertThat(TransactionService.reversalReference(null)).isNull();
        assertThat(TransactionService.reversalReference("POS-1")).isEqualTo("REV-POS-1");
        // 96 + "REV-" is exactly the column: kept whole.
        assertThat(TransactionService.reversalReference("r".repeat(96))).isEqualTo("REV-" + "r".repeat(96));
        // A reversal of that reversal: REV-REV-… is cut, not refused.
        String twice = TransactionService.reversalReference("REV-" + "r".repeat(96));
        assertThat(twice).hasSize(100).isEqualTo("REV-REV-" + "r".repeat(92));
        // Postgres counts code points: 100 emoji fit a VARCHAR(100), and the
        // cut lands between two of them, never inside one.
        String emoji = "😀".repeat(120);
        String cut = TransactionService.reversalReference(emoji);
        assertThat(cut.codePointCount(0, cut.length())).isEqualTo(100);
        assertThat(cut).startsWith("REV-").endsWith("😀");
    }

    @Test
    void reverse_aLongReference_isSavedWithinTheColumn() {
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.POSTED);
        orig.setType(TransactionType.ADJUSTMENT);
        orig.setReference("REV-" + "r".repeat(96));
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsSuperAdmin();
        when(walletService.appliedForTransaction(orig.getId())).thenReturn(BigDecimal.ZERO);

        var resp = service.reverse(TENANT, orig.getId(), "undo the undo");

        assertThat(resp.reference()).hasSize(100).startsWith("REV-REV-");
    }

    @Test
    void reverse_anIntegrityFailureOtherThanTheReversalIndex_isNotReportedAsAlreadyReversed() {
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.POSTED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsSuperAdmin();
        when(walletService.appliedForTransaction(orig.getId())).thenReturn(new BigDecimal("100"));
        var overflow = new org.springframework.dao.DataIntegrityViolationException(
                "could not execute statement [ERROR: value too long for type character varying(100)]");
        when(transactions.saveAndFlush(any())).thenThrow(overflow);

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "refund")).isSameAs(overflow);
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void reverse_theReversalIndex_isStillAlreadyReversed() {
        LoyaltyTransaction orig = original(MERCHANT_A, LoyaltyTransaction.Status.POSTED);
        merchantExists(MERCHANT_A, ORG_A);
        authenticateAsSuperAdmin();
        when(walletService.appliedForTransaction(orig.getId())).thenReturn(new BigDecimal("100"));
        when(transactions.saveAndFlush(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                "could not execute statement [ERROR: duplicate key value violates unique constraint "
                        + "\"uq_txn_reverses_id\"]"));

        assertThatThrownBy(() -> service.reverse(TENANT, orig.getId(), "refund"))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("ALREADY_REVERSED"));
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    // --- Earn-integrity guards (V32): SELF_EARN + REFERENCE_REQUIRED ---------

    private static final String CASHIER_PHONE = "+263771234567";
    private static final UUID CASHIER_USER_ID = UUID.randomUUID();
    private static final UUID SHOP = UUID.randomUUID();

    private static void authenticateAsCashier() {
        var auth = new UsernamePasswordAuthenticationToken(
                "till-1@test.local", null, List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT_A, SHOP, CASHIER_PHONE, CASHIER_USER_ID));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private com.innbucks.loyaltyservice.entity.Merchant activeMerchant() {
        var m = mock(com.innbucks.loyaltyservice.entity.Merchant.class);
        when(m.getStatus()).thenReturn(com.innbucks.loyaltyservice.entity.Merchant.Status.ACTIVE);
        when(m.getId()).thenReturn(MERCHANT_A);
        when(merchants.requireMerchant(TENANT, MERCHANT_A)).thenReturn(m);
        return m;
    }

    private com.innbucks.loyaltyservice.entity.LoyaltyUser userWithPhone(String phone) {
        var u = mock(com.innbucks.loyaltyservice.entity.LoyaltyUser.class);
        when(u.getId()).thenReturn(UUID.randomUUID());
        when(u.getPhoneNumber()).thenReturn(phone);
        return u;
    }

    private static com.innbucks.loyaltyservice.dto.Dtos.TransactionRequest phoneEarn(
            String phone, String reference) {
        return new com.innbucks.loyaltyservice.dto.Dtos.TransactionRequest(
                null, null, phone, TransactionType.PURCHASE, new BigDecimal("50"), null, reference);
    }

    @Test
    void typedPhone_toCallersOwnPhone_isRefusedAndFraudLogged() {
        authenticateAsCashier();
        activeMerchant();
        // Build the recipient mock BEFORE the when(): userWithPhone() stubs a
        // fresh mock internally, and doing that inside thenReturn() nests one
        // stubbing inside another (UnfinishedStubbingException).
        var self = userWithPhone(CASHIER_PHONE);
        when(users.findOrCreatePending(TENANT, CASHIER_PHONE, MERCHANT_A)).thenReturn(self);

        assertThatThrownBy(() -> service.post(TENANT, MERCHANT_A,
                phoneEarn(CASHIER_PHONE, "RCT-001"),
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("SELF_EARN"));

        // The attempt itself is evidence: fraud row recorded (REQUIRES_NEW, so
        // it survives the rollback of this refusal) and NO transaction row.
        verify(fraudService).record(org.mockito.ArgumentMatchers.eq(TENANT), any(), org.mockito.ArgumentMatchers.eq(MERCHANT_A), any(),
                org.mockito.ArgumentMatchers.eq(com.innbucks.loyaltyservice.entity.FraudAttempt.Reason.SELF_EARN),
                any(), any(), any());
        verify(transactions, never()).saveAndFlush(any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void typedPhone_saleEarnWithoutReference_isRefusedBeforeAnyState() {
        authenticateAsCashier();
        activeMerchant();

        assertThatThrownBy(() -> service.post(TENANT, MERCHANT_A,
                phoneEarn("+263772000000", null),
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("REFERENCE_REQUIRED"));

        // Refused before recipient resolution: no lazy PENDING enrolment, no row.
        verify(users, never()).findOrCreatePending(any(), any(), any());
        verify(transactions, never()).saveAndFlush(any());
    }

    @Test
    void qrPresence_callerIsRecipient_isAllowed_thatIsThePoint() {
        // The QR consume flow credits the authenticated scanner — caller ==
        // recipient by DESIGN there, and the reference is optional. Both
        // typed-phone guards must stay out of its way.
        authenticateAsCashier();
        activeMerchant();
        var u = userWithPhone(CASHIER_PHONE);
        when(users.findOrCreatePending(TENANT, CASHIER_PHONE, MERCHANT_A)).thenReturn(u);
        when(transactions.findMerchantReference(any(), any())).thenReturn(Optional.empty());
        when(rulesEngine.evaluate(any(), any(), any(), any()))
                .thenReturn(new RulesEngine.Evaluation(BigDecimal.ZERO, null, null, null));

        var resp = service.post(TENANT, MERCHANT_A, phoneEarn(CASHIER_PHONE, null),
                com.innbucks.loyaltyservice.entity.EarnChannel.QR_PRESENCE);

        assertThat(resp).isNotNull();
        verify(fraudService, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void attribution_isStampedOnTheRow() {
        authenticateAsCashier();
        activeMerchant();
        var recipient = userWithPhone("+263772000000");
        when(users.findOrCreatePending(TENANT, "+263772000000", MERCHANT_A)).thenReturn(recipient);
        when(transactions.findMerchantReference(any(), any())).thenReturn(Optional.empty());
        when(rulesEngine.evaluate(any(), any(), any(), any()))
                .thenReturn(new RulesEngine.Evaluation(BigDecimal.ZERO, null, null, null));

        service.post(TENANT, MERCHANT_A, phoneEarn("+263772000000", "RCT-002"),
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE);

        var captor = org.mockito.ArgumentCaptor.forClass(LoyaltyTransaction.class);
        verify(transactions).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getPostedBy()).isEqualTo(CASHIER_USER_ID);
        assertThat(captor.getValue().getChannel())
                .isEqualTo(com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE);
    }

    @Test
    void s2sChannel_noReference_noAuth_postsUnattributed() {
        // Guest / shop checkout and the ticketing accrual carry no JWT and
        // resolve recipients server-side: guards off, postedBy null — the
        // documented "unattributed but legitimate" shape.
        activeMerchant();
        var recipient = userWithPhone("+263772000000");
        when(users.findOrCreatePending(TENANT, "+263772000000", MERCHANT_A)).thenReturn(recipient);
        when(transactions.findMerchantReference(any(), any())).thenReturn(Optional.empty());
        when(rulesEngine.evaluate(any(), any(), any(), any()))
                .thenReturn(new RulesEngine.Evaluation(BigDecimal.ZERO, null, null, null));

        service.post(TENANT, MERCHANT_A, phoneEarn("+263772000000", null), null,
                com.innbucks.loyaltyservice.entity.EarnChannel.CHECKOUT_S2S);

        var captor = org.mockito.ArgumentCaptor.forClass(LoyaltyTransaction.class);
        verify(transactions).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getPostedBy()).isNull();
        assertThat(captor.getValue().getChannel())
                .isEqualTo(com.innbucks.loyaltyservice.entity.EarnChannel.CHECKOUT_S2S);
        // Server-side channels never consult the staff registry — the guard is
        // typed-phone-only, and a registry miss here would be a wasted lookup
        // on every checkout.
        verify(staffRegistry, never()).isStaffPhone(any(), any());
    }

    @Test
    void typedPhone_toAColleaguesPhone_isRefusedAndFraudLogged() {
        // The shape SELF_EARN cannot see: cashier A credits cashier B. The
        // registry answers from user-service's authoritative staff set.
        authenticateAsCashier();
        activeMerchant();
        var colleague = userWithPhone("+263779999999");
        when(users.findOrCreatePending(TENANT, "+263779999999", MERCHANT_A)).thenReturn(colleague);
        when(staffRegistry.isStaffPhone(MERCHANT_A, "+263779999999")).thenReturn(true);

        assertThatThrownBy(() -> service.post(TENANT, MERCHANT_A,
                phoneEarn("+263779999999", "RCT-003"),
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("STAFF_RECIPIENT"));

        verify(fraudService).record(org.mockito.ArgumentMatchers.eq(TENANT), any(),
                org.mockito.ArgumentMatchers.eq(MERCHANT_A), any(),
                org.mockito.ArgumentMatchers.eq(com.innbucks.loyaltyservice.entity.FraudAttempt.Reason.STAFF_RECIPIENT),
                any(), any(), any());
        verify(transactions, never()).saveAndFlush(any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void typedPhone_nonStaffRecipient_passesTheStaffGuard() {
        authenticateAsCashier();
        activeMerchant();
        var recipient = userWithPhone("+263772000000");
        when(users.findOrCreatePending(TENANT, "+263772000000", MERCHANT_A)).thenReturn(recipient);
        when(transactions.findMerchantReference(any(), any())).thenReturn(Optional.empty());
        when(rulesEngine.evaluate(any(), any(), any(), any()))
                .thenReturn(new RulesEngine.Evaluation(BigDecimal.ZERO, null, null, null));
        when(staffRegistry.isStaffPhone(MERCHANT_A, "+263772000000")).thenReturn(false);

        var resp = service.post(TENANT, MERCHANT_A, phoneEarn("+263772000000", "RCT-004"),
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE);

        assertThat(resp).isNotNull();
        verify(fraudService, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void anEarnToAHeldPhone_isRefusedUserBlocked_whateverItsAccountSays() {
        // V82: a fraud hold is the PHONE's. A hold leaves a PENDING projection as
        // it is, and that projection still earns nothing while the phone is held.
        authenticateAsCashier();
        activeMerchant();
        var pending = userWithPhone("+263772000000");
        when(pending.getStatus()).thenReturn(com.innbucks.loyaltyservice.entity.LoyaltyUser.Status.PENDING);
        when(users.findOrCreatePending(TENANT, "+263772000000", MERCHANT_A)).thenReturn(pending);
        when(users.isPhoneHeld("+263772000000")).thenReturn(true);

        assertThatThrownBy(() -> service.post(TENANT, MERCHANT_A, phoneEarn("+263772000000", "RCT-004"),
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("USER_BLOCKED"));
        verify(transactions, never()).saveAndFlush(any());
        verify(walletService, never()).apply(any(), any(), any(), any(), any());
    }

    @Test
    void anEarnToAPhoneThatIsNotHeld_isNotRefusedForIt() {
        authenticateAsCashier();
        activeMerchant();
        var pending = userWithPhone("+263772000000");
        when(pending.getStatus()).thenReturn(com.innbucks.loyaltyservice.entity.LoyaltyUser.Status.PENDING);
        when(users.findOrCreatePending(TENANT, "+263772000000", MERCHANT_A)).thenReturn(pending);
        when(transactions.findMerchantReference(any(), any())).thenReturn(Optional.empty());
        when(rulesEngine.evaluate(any(), any(), any(), any()))
                .thenReturn(new RulesEngine.Evaluation(BigDecimal.ZERO, null, null, null));

        assertThat(service.post(TENANT, MERCHANT_A, phoneEarn("+263772000000", "RCT-005"),
                com.innbucks.loyaltyservice.entity.EarnChannel.TYPED_PHONE)).isNotNull();
        verify(users).isPhoneHeld("+263772000000");
    }
}

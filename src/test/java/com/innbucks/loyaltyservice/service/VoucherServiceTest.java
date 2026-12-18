package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.CryptoSigner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit coverage for the two A01 access-control fixes that live in
 * {@link VoucherService}:
 * <ul>
 *   <li>{@code activeForPhone} is scoped strictly to the caller's tenant
 *       (resolves the phone's user via the tenant-keyed unique lookup, never
 *       the cross-tenant {@code findByPhoneNumber}).</li>
 *   <li>{@code revoke} delegates to {@code MerchantAuthz.requireCallerAdministersMerchant}
 *       (F05), so a caller that does not administer the voucher's merchant —
 *       including a MERCHANT_ADMIN of another organization in the same tenant —
 *       can't void it (NOT_MERCHANT_OWNER).</li>
 * </ul>
 */
class VoucherServiceTest {

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherBatchRepository batches = mock(VoucherBatchRepository.class);
    private final VoucherRedemptionRepository redemptions = mock(VoucherRedemptionRepository.class);
    private final MerchantService merchants = mock(MerchantService.class);
    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz =
            mock(com.innbucks.loyaltyservice.security.MerchantAuthz.class);
    private final com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository rules =
            mock(com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository.class);
    private final LoyaltyUserRepository users = mock(LoyaltyUserRepository.class);
    private final UserService userService = mock(UserService.class);
    private final NotificationGateway notifications = mock(NotificationGateway.class);
    private final FraudService fraud = mock(FraudService.class);
    private final LoyaltyMetrics metrics = mock(LoyaltyMetrics.class);

    private final VoucherService service = new VoucherService(
            vouchers, batches, redemptions, merchants, merchantAuthz,
            new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
            rules, users, userService,
            notifications, fraud, metrics,
            mock(com.innbucks.loyaltyservice.integration.MemberActivityNotifier.class),
            new LoyaltyProperties(null, null, null, null, null, null, null), usdOnlyFx(),
            org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class));

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT_A = UUID.randomUUID();
    private static final UUID MERCHANT_B = UUID.randomUUID();
    private static final String PHONE = "+263770000111";
    // The default LoyaltyProperties voucher secret used above — the service's
    // signer is built from it, so the test recomputes signatures with the same key.
    private static final String VOUCHER_SECRET = "change-me-voucher-secret-change-me-voucher-secret";
    private final CryptoSigner signer = new CryptoSigner(VOUCHER_SECRET);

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

    private static void authenticateAsCustomer(String phone) {
        var auth = new UsernamePasswordAuthenticationToken(
                "customer@test.local", null, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        auth.setDetails(new CallerDetails(null, null, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    // --- Fix 1: activeForPhone tenant scoping ----------------------------------

    @Test
    void activeForPhone_scopesToTenant_neverCrossTenantLookup() {
        Pageable pageable = PageRequest.of(0, 20);
        // No projection for this phone in the caller's tenant → empty page.
        when(users.findByTenantIdAndPhoneNumber(TENANT, PHONE)).thenReturn(Optional.empty());

        Page<Dtos.VoucherResponse> result = service.activeForPhone(TENANT, PHONE, pageable);

        assertThat(result.getContent()).isEmpty();
        // The whole point of the fix: the phone→user resolution is tenant-keyed,
        // so the cross-tenant aggregate lookups are never reached.
        verify(users).findByTenantIdAndPhoneNumber(TENANT, PHONE);
        verify(users, never()).findByPhoneNumber(anyString());
        verify(vouchers, never()).findByAssignedUserIdInAndStatusIn(any(), any(), any());
    }

    @Test
    void activeForPhone_findsTheCustomer_whenTheNumberIsTypedLocally() {
        // Projections store E.164; "0771…" typed into a support screen used to
        // miss the customer and read as "no vouchers".
        when(userService.normalizePhone("0771234567")).thenReturn("+263771234567");
        when(users.findByTenantIdAndPhoneNumber(TENANT, "+263771234567")).thenReturn(Optional.empty());

        service.activeForPhone(TENANT, "0771234567", PageRequest.of(0, 20));

        verify(users).findByTenantIdAndPhoneNumber(TENANT, "+263771234567");
        verify(users, never()).findByTenantIdAndPhoneNumber(TENANT, "0771234567");
    }

    @Test
    void activeForPhone_anUnparseableNumber_isLookedUpAsTyped_notRefused() {
        when(userService.normalizePhone("abc")).thenThrow(
                com.innbucks.loyaltyservice.exception.LoyaltyException.badRequest("BAD_PHONE", "Invalid phone number: abc"));
        when(users.findByTenantIdAndPhoneNumber(TENANT, "abc")).thenReturn(Optional.empty());

        assertThat(service.activeForPhone(TENANT, "abc", PageRequest.of(0, 20)).getContent()).isEmpty();
    }

    @Test
    void activeForPhone_returnsOnlyThatTenantsUsersVouchers() {
        Pageable pageable = PageRequest.of(0, 20);
        LoyaltyUser u = new LoyaltyUser();
        u.setId(UUID.randomUUID());
        u.setTenantId(TENANT);
        u.setPhoneNumber(PHONE);
        when(users.findByTenantIdAndPhoneNumber(TENANT, PHONE)).thenReturn(Optional.of(u));

        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT_A);
        v.setTemplateId(UUID.randomUUID());
        v.setCode("VCH-ABCD1234");
        v.setAssignedUserId(u.getId());
        when(vouchers.findByAssignedUserIdAndStatusIn(any(UUID.class), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(v), pageable, 1));

        Page<Dtos.VoucherResponse> result = service.activeForPhone(TENANT, PHONE, pageable);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).code()).isEqualTo("VCH-ABCD1234");
        // Vouchers are pulled for the tenant-scoped user id, not a cross-tenant set.
        verify(vouchers).findByAssignedUserIdAndStatusIn(org.mockito.ArgumentMatchers.eq(u.getId()), any(), any());
        verify(users, never()).findByPhoneNumber(anyString());
    }

    // --- Fix 3: revoke per-merchant guard --------------------------------------

    private Voucher voucherOwnedBy(UUID merchantId) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(merchantId);
        v.setTemplateId(UUID.randomUUID());
        v.setCode("VCH-REVOKE-1");
        when(vouchers.findById(v.getId())).thenReturn(Optional.of(v));
        return v;
    }

    @Test
    void revoke_callerDoesNotAdministerMerchant_isRejected_andDoesNotRevoke() {
        // F05: revoke now delegates to MerchantAuthz.requireCallerAdministersMerchant
        // (object-level ownership — it catches a MERCHANT_ADMIN of another org, which
        // the old currentMerchantId()-only guard let through). Here the guard refuses.
        Voucher v = voucherOwnedBy(MERCHANT_A);
        org.mockito.Mockito.doThrow(LoyaltyException.forbidden("NOT_MERCHANT_OWNER",
                        "You can only act on merchants you administer."))
                .when(merchantAuthz).requireCallerAdministersMerchant(TENANT, MERCHANT_A);

        assertThatThrownBy(() -> service.revoke(TENANT, v.getId()))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("NOT_MERCHANT_OWNER"));

        // Guard fires before any state change — the voucher is untouched.
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.ISSUED);
    }

    @Test
    void revoke_callerAdministersMerchant_succeeds_viaMerchantAuthz() {
        // The mocked guard admits by default; revoke must actually CALL it (so it
        // can never silently stop enforcing ownership), then revoke.
        Voucher v = voucherOwnedBy(MERCHANT_A);

        service.revoke(TENANT, v.getId());

        verify(merchantAuthz).requireCallerAdministersMerchant(TENANT, MERCHANT_A);
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.REVOKED);
    }

    @Test
    void revoke_wrongTenant_stillRejectedFirst() {
        Voucher v = voucherOwnedBy(MERCHANT_A);
        authenticateAsMerchant(MERCHANT_A);

        assertThatThrownBy(() -> service.revoke(UUID.randomUUID(), v.getId()))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("CROSS_TENANT"));
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.ISSUED);
    }

    // --- Fix: transfer rotates the code + signature and redacts the response ----

    private Voucher transferableVoucher(String assigneePhone) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT_A);
        v.setTemplateId(UUID.randomUUID());
        v.setAssignedUserId(UUID.randomUUID());
        v.setAssigneePhone(assigneePhone);
        v.setStatus(Voucher.Status.ISSUED);
        v.setUsesRemaining(1);
        String code = "VCH-OLDCODE1";
        v.setCode(code);
        v.setSignature(signer.sign(TENANT + ":" + v.getTemplateId() + ":" + code));
        return v;
    }

    @Test
    void transfer_rotatesCodeAndSignature_deliversToRecipient_andRedactsResponseCode() {
        String senderPhone = "+263770000111";
        String recipientPhone = "+263771112222";
        Voucher v = transferableVoucher(senderPhone);
        String oldCode = v.getCode();
        String oldSig = v.getSignature();
        when(vouchers.lockById(v.getId())).thenReturn(Optional.of(v));
        // uniqueCode() probes findByCode until it finds a free one — none taken.
        when(vouchers.findByCode(anyString())).thenReturn(Optional.empty());

        LoyaltyUser recipient = new LoyaltyUser();
        recipient.setId(UUID.randomUUID());
        recipient.setTenantId(TENANT);
        recipient.setPhoneNumber(recipientPhone);
        when(userService.findOrCreatePending(TENANT, recipientPhone, MERCHANT_A)).thenReturn(recipient);

        // An admin of the voucher's merchant moving it on the holder's behalf
        // (merchant pin: VoucherTransferStaffTest, with the real MerchantAuthz).
        authenticateAsMerchant(MERCHANT_A);

        Dtos.VoucherResponse resp = service.transfer(TENANT, v.getId(),
                new Dtos.VoucherTransferRequest(null, recipientPhone, "for my sister"));

        // Code rotated — the sender's old code is dead.
        assertThat(v.getCode()).isNotEqualTo(oldCode);
        assertThat(v.getSignature()).isNotEqualTo(oldSig);
        // The new signature is a valid HMAC over the NEW code (not the old one).
        assertThat(signer.verify(TENANT + ":" + v.getTemplateId() + ":" + v.getCode(), v.getSignature()))
                .isTrue();
        // The response the caller (sender/staff) gets carries NO code.
        assertThat(resp.code()).isNull();
        // Reassigned to the recipient.
        assertThat(v.getAssigneePhone()).isEqualTo(recipientPhone);
        assertThat(v.getAssignedUserId()).isEqualTo(recipient.getId());
        // The rotated code is handed to the NEW holder out-of-band.
        verify(notifications).deliver(v, recipientPhone);
    }

    // --- Fix: a CUSTOMER may only redeem a voucher assigned to their phone ------

    @Test
    void redeem_customerNotAssignee_isRejected_andVoucherUntouched() {
        Voucher v = transferableVoucher("+263779998888"); // assigned to someone else
        when(vouchers.lockByCode(v.getCode())).thenReturn(Optional.of(v));
        when(metrics.redemptionLatency())
                .thenReturn(mock(io.micrometer.core.instrument.Timer.class));

        // A genuine customer whose phone is NOT the assignee tries to redeem.
        authenticateAsCustomer("+263770000111");

        Dtos.RedeemVoucherRequest req = new Dtos.RedeemVoucherRequest(
                MERCHANT_A, v.getCode(), null, null, null, null);

        assertThatThrownBy(() -> service.redeem(TENANT, MERCHANT_A, req))
                .isInstanceOf(LoyaltyException.class)
                // Answered like an unknown code to a customer (2026-12-17).
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getCode()).isEqualTo("404 NOT_FOUND"));

        // Refused before any consumption — the voucher is untouched.
        assertThat(v.getStatus()).isEqualTo(Voucher.Status.ISSUED);
        assertThat(v.getUsesRemaining()).isEqualTo(1);
        // Logged as a fraud attempt with the dedicated reason.
        verify(fraud).record(eq(TENANT), any(), eq(MERCHANT_A), eq(v.getCode()),
                eq(com.innbucks.loyaltyservice.entity.FraudAttempt.Reason.NOT_ASSIGNEE),
                anyString(), any(), any());
    }

    @Test
    void redeem_staffBearer_bypassesAssigneeCheck_andSucceeds() {
        Voucher v = transferableVoucher("+263779998888"); // assigned to a customer
        when(vouchers.lockByCode(v.getCode())).thenReturn(Optional.of(v));
        when(merchants.requireMerchant(TENANT, MERCHANT_A))
                .thenReturn(new com.innbucks.loyaltyservice.entity.Merchant());
        when(redemptions.save(any())).thenAnswer(inv -> {
            VoucherRedemption r = inv.getArgument(0);
            r.setRedeemedAt(Instant.now());
            return r;
        });
        when(metrics.redemptionLatency())
                .thenReturn(mock(io.micrometer.core.instrument.Timer.class));

        // Staff present the customer's code at the counter — no phone claim,
        // exempt from the assignee check.
        authenticateAsMerchant(MERCHANT_A);

        Dtos.RedeemVoucherRequest req = new Dtos.RedeemVoucherRequest(
                MERCHANT_A, v.getCode(), null, null, null, null);

        Dtos.RedemptionResponse resp = service.redeem(TENANT, MERCHANT_A, req);

        assertThat(resp.status()).isEqualTo(Voucher.Status.REDEEMED.name());
        assertThat(v.getUsesRemaining()).isEqualTo(0);
        // The assignee-mismatch fraud path was never taken.
        verify(fraud, never()).record(any(), any(), any(), any(),
                eq(com.innbucks.loyaltyservice.entity.FraudAttempt.Reason.NOT_ASSIGNEE),
                anyString(), any(), any());
    }

    /** Real FX service on a USD-only allowlist: USD converts by identity without
     *  touching the repository, so no stubbing is needed. */
    private static ExchangeRateService usdOnlyFx() {
        return new ExchangeRateService(
                org.mockito.Mockito.mock(com.innbucks.loyaltyservice.repository.ExchangeRateRepository.class),
                new com.innbucks.loyaltyservice.config.SupportedCurrencies("USD", "USD"),
                new java.math.BigDecimal("25"));
    }
}

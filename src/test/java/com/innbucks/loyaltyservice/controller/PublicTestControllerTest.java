package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.dto.ApiResult;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.GlobalExceptionHandler;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.service.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pins the guard rails on the TEST-ONLY unauthenticated surface.
 *
 * <p>Pure JUnit + Mockito — no {@code @SpringBootTest}, per the repo's
 * no-Docker-sandbox convention. The behaviour that matters here is the
 * controller's own gating and clamping, not Spring wiring.
 */
class PublicTestControllerTest {

    private static final String PHONE = "+263771234567";

    private final LoyaltyUserRepository users = mock(LoyaltyUserRepository.class);
    private final TransactionService transactions = mock(TransactionService.class);
    private final com.innbucks.loyaltyservice.repository.WalletRepository wallets =
            mock(com.innbucks.loyaltyservice.repository.WalletRepository.class);
    private final com.innbucks.loyaltyservice.repository.VoucherRepository vouchers =
            mock(com.innbucks.loyaltyservice.repository.VoucherRepository.class);
    private final com.innbucks.loyaltyservice.repository.MerchantRepository merchants =
            mock(com.innbucks.loyaltyservice.repository.MerchantRepository.class);
    private final com.innbucks.loyaltyservice.service.TransferService transfers =
            mock(com.innbucks.loyaltyservice.service.TransferService.class);
    private final com.innbucks.loyaltyservice.service.RedemptionService redemptions =
            mock(com.innbucks.loyaltyservice.service.RedemptionService.class);
    private final com.innbucks.loyaltyservice.service.VoucherService voucherService =
            mock(com.innbucks.loyaltyservice.service.VoucherService.class);

    private PublicTestController controller(boolean enabled) {
        return controller(enabled, null, null);
    }

    /** Overload for the tests that exercise the configured tenant / merchant pins. */
    private PublicTestController controller(boolean enabled, String tenantPin, String merchantPin) {
        PublicTestController c = new PublicTestController(users, wallets, vouchers, merchants,
                transactions, transfers, redemptions, voucherService,
                new com.innbucks.loyaltyservice.service.EligibilityDeferral(
                        org.mockito.Mockito.mock(com.innbucks.loyaltyservice.service.OnDemandEligibilityCheck.class),
                        org.mockito.Mockito.mock(com.innbucks.loyaltyservice.service.UserService.class)));
        ReflectionTestUtils.setField(c, "enabled", enabled);
        if (tenantPin != null) ReflectionTestUtils.setField(c, "configuredTenantId", tenantPin);
        if (merchantPin != null) ReflectionTestUtils.setField(c, "configuredMerchantId", merchantPin);
        return c;
    }

    // ---- the master switch ----

    @Test
    void disabledByDefault_returns404_andNeverTouchesTheDatabase() {
        // Fail-closed is the whole safety story: a cell that never sets
        // LOYALTY_PUBLIC_TEST_ENABLED must not serve customer history to
        // anonymous callers. 404 (not 403) so a disabled cell doesn't advertise
        // that there's a feature here to unlock.
        PublicTestController c = controller(false);

        assertThatThrownBy(() -> c.transactionsByPhone(PHONE, PageRequest.of(0, 20)))
                .isInstanceOf(LoyaltyException.class)
                .hasMessage(GlobalExceptionHandler.NOT_FOUND_MESSAGE);

        verify(users, never()).findByPhoneNumber(any());
        verify(transactions, never()).statementForPhone(anyList(), any());
    }

    @Test
    void enabled_returnsTheStatement() {
        UUID userId = UUID.randomUUID();
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(user(userId)));
        when(transactions.statementForPhone(eq(List.of(userId)), any())).thenReturn(oneRow());

        ResponseEntity<ApiResult<PageResponse<Dtos.TransactionResponse>>> resp =
                controller(true).transactionsByPhone(PHONE, PageRequest.of(0, 20));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getData().getContent()).hasSize(1);
    }

    // ---- cross-tenant collapse ----

    @Test
    void collapsesEveryTenantProjectionForThePhoneIntoOneFeed() {
        // A phone maps to one LoyaltyUser per tenant. The customer has one
        // history, so all projections must go into a single query — paginating
        // per projection and stitching would mis-order the feed.
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(user(a), user(b)));
        when(transactions.statementForPhone(anyList(), any())).thenReturn(oneRow());

        controller(true).transactionsByPhone(PHONE, PageRequest.of(0, 20));

        verify(transactions).statementForPhone(eq(List.of(a, b)), any());
    }

    @Test
    void unknownPhone_returnsEmptyPage_notA404() {
        // Deliberate: to a caller holding only a phone number, "not a customer"
        // and "no activity yet" must be indistinguishable, or the endpoint
        // becomes a registration oracle for anyone enumerating numbers.
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of());
        when(transactions.statementForPhone(eq(List.of()), any()))
                .thenReturn(Page.empty(PageRequest.of(0, 20)));

        ResponseEntity<ApiResult<PageResponse<Dtos.TransactionResponse>>> resp =
                controller(true).transactionsByPhone(PHONE, PageRequest.of(0, 20));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().getData().getContent()).isEmpty();
        assertThat(resp.getBody().getData().getTotalElements()).isZero();
    }

    // ---- input guards ----

    @Test
    void blankPhone_isRejectedBeforeAnyLookup() {
        PublicTestController c = controller(true);

        assertThatThrownBy(() -> c.transactionsByPhone("   ", PageRequest.of(0, 20)))
                .isInstanceOf(LoyaltyException.class)
                .hasMessageContaining("phoneNumber is required");

        verify(users, never()).findByPhoneNumber(any());
    }

    @Test
    void oversizedPageRequest_isClampedTo100() {
        // An unauthenticated caller must not be able to ask for the whole table
        // in one request.
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(user(UUID.randomUUID())));
        when(transactions.statementForPhone(anyList(), any())).thenReturn(oneRow());

        controller(true).transactionsByPhone(PHONE, PageRequest.of(3, 5_000));

        var captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(transactions).statementForPhone(anyList(), captor.capture());
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
        assertThat(captor.getValue().getPageNumber())
                .as("clamping the size must not move the caller off their page")
                .isEqualTo(3);
    }

    @Test
    void reasonablePageRequest_isPassedThroughUnchanged() {
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(user(UUID.randomUUID())));
        when(transactions.statementForPhone(anyList(), any())).thenReturn(oneRow());

        controller(true).transactionsByPhone(PHONE, PageRequest.of(1, 25));

        var captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(transactions).statementForPhone(anyList(), captor.capture());
        assertThat(captor.getValue().getPageSize()).isEqualTo(25);
        assertThat(captor.getValue().getPageNumber()).isEqualTo(1);
    }

    // ---- writes: the tenant/merchant resolution that replaces the header ----

    @Test
    void sendPoints_resolvesTheSenderFromThePhone_soNoIdsAreSentByTheClient() {
        // The whole point of the public surface: the FE sends a phone and an
        // amount. No tenantId, no fromUserId, no headers.
        UUID senderId = UUID.randomUUID();
        UUID tenant = UUID.randomUUID();
        LoyaltyUser sender = user(senderId);
        sender.setTenantId(tenant);
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(sender));
        when(transfers.transfer(any(), any())).thenReturn(new java.math.BigDecimal("75.00"));

        controller(true).sendPoints(PHONE, new PublicTestController.PublicSendPointsRequest(
                "+263772222222", new java.math.BigDecimal("25"), "gift"));

        var req = org.mockito.ArgumentCaptor.forClass(Dtos.TransferRequest.class);
        verify(transfers).transfer(eq(tenant), req.capture());
        assertThat(req.getValue().fromUserId())
                .as("sender resolved from the URL phone, not supplied by the caller")
                .isEqualTo(senderId);
        assertThat(req.getValue().toPhone()).isEqualTo("+263772222222");
    }

    @Test
    void sendPoints_prefersTheActiveProjection_whenThePhoneSpansSeveralTenants() {
        // This case used to be refused with AMBIGUOUS_TENANT, which blocked the
        // customer app outright: a phone gets a projection per tenant, and buying
        // an event ticket mints one under the ticketing tenant, so anyone who has
        // also used a loyalty merchant has two. Refusing was disproportionate
        // because the choice does not move different money — TransferService
        // resolves both wallets by PHONE and the wallet is global, so only the
        // ledger attribution differs.
        //
        // ACTIVE wins over PENDING because registration is a property of the
        // PHONE (the promote webhook flips every row at once). Picking the
        // PENDING row would refuse a customer who is demonstrably registered.
        LoyaltyUser pending = user(UUID.randomUUID());
        pending.setTenantId(UUID.randomUUID());
        pending.setStatus(LoyaltyUser.Status.PENDING);
        pending.setCreatedAt(java.time.Instant.parse("2020-01-01T00:00:00Z"));  // older

        UUID activeTenant = UUID.randomUUID();
        UUID activeId = UUID.randomUUID();
        LoyaltyUser active = user(activeId);
        active.setTenantId(activeTenant);
        active.setStatus(LoyaltyUser.Status.ACTIVE);
        active.setCreatedAt(java.time.Instant.parse("2026-01-01T00:00:00Z"));   // newer

        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(pending, active));
        when(transfers.transfer(any(), any())).thenReturn(new java.math.BigDecimal("50.00"));

        controller(true).sendPoints(PHONE, new PublicTestController.PublicSendPointsRequest(
                "+263772222222", new java.math.BigDecimal("25"), null));

        var req = org.mockito.ArgumentCaptor.forClass(Dtos.TransferRequest.class);
        verify(transfers).transfer(eq(activeTenant), req.capture());
        assertThat(req.getValue().fromUserId())
                .as("ACTIVE beats PENDING even though PENDING is older")
                .isEqualTo(activeId);
    }

    @Test
    void sendPoints_isDeterministic_whenSeveralProjectionsShareAStatus() {
        // Oldest-then-id is a TOTAL order, so the same request always attributes
        // the ledger to the same tenant. Without the id tie-break the outcome
        // would depend on row order, which is not something a caller could
        // reproduce or an auditor could explain.
        UUID oldestTenant = UUID.randomUUID();
        UUID oldestId = UUID.randomUUID();
        LoyaltyUser oldest = user(oldestId);
        oldest.setTenantId(oldestTenant);
        oldest.setStatus(LoyaltyUser.Status.PENDING);
        oldest.setCreatedAt(java.time.Instant.parse("2024-01-01T00:00:00Z"));

        LoyaltyUser newer = user(UUID.randomUUID());
        newer.setTenantId(UUID.randomUUID());
        newer.setStatus(LoyaltyUser.Status.PENDING);
        newer.setCreatedAt(java.time.Instant.parse("2025-01-01T00:00:00Z"));

        // Same inputs, opposite row order — must resolve identically.
        for (List<LoyaltyUser> order : List.of(List.of(oldest, newer), List.of(newer, oldest))) {
            reset(transfers);
            when(users.findByPhoneNumber(PHONE)).thenReturn(order);
            when(transfers.transfer(any(), any())).thenReturn(new java.math.BigDecimal("10.00"));

            controller(true).sendPoints(PHONE, new PublicTestController.PublicSendPointsRequest(
                    "+263772222222", new java.math.BigDecimal("5"), null));

            verify(transfers).transfer(eq(oldestTenant), any());
        }
    }

    @Test
    void sendPoints_stillRefuses_whenThePinnedTenantHasNoProjection() {
        // The configured pin still FILTERS rather than prefers — an operator who
        // named a tenant meant it, so a phone with no row there is a 404, not a
        // silent fallback to some other tenant.
        LoyaltyUser elsewhere = user(UUID.randomUUID());
        elsewhere.setTenantId(UUID.randomUUID());
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(elsewhere));

        PublicTestController c = controller(true, UUID.randomUUID().toString(), null);

        assertThatThrownBy(() -> c.sendPoints(PHONE,
                new PublicTestController.PublicSendPointsRequest(
                        "+263772222222", new java.math.BigDecimal("25"), null)))
                .isInstanceOf(LoyaltyException.class);

        verify(transfers, never()).transfer(any(), any());
    }

    @Test
    void redeemPoints_fallsBackToTheTenantsOnlyMerchant() {
        // A single-tenant test cell should need no config at all.
        UUID tenant = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        LoyaltyUser customer = user(UUID.randomUUID());
        customer.setTenantId(tenant);
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(customer));
        com.innbucks.loyaltyservice.entity.Merchant m =
                new com.innbucks.loyaltyservice.entity.Merchant();
        m.setId(merchantId);
        when(merchants.findByTenantId(tenant)).thenReturn(List.of(m));
        when(redemptions.redeemPointsIdempotent(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new com.innbucks.loyaltyservice.service.RedemptionService.RedemptionResult(
                        UUID.randomUUID(), new java.math.BigDecimal("25.00")));

        controller(true).redeemPoints(PHONE, new PublicTestController.PublicRedeemPointsRequest(
                new java.math.BigDecimal("500"), null, null, "ORDER-1"));

        verify(redemptions).redeemPointsIdempotent(eq(tenant), eq(merchantId), any(),
                org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void redeemPoints_refusesWhenTheTenantHasSeveralMerchants() {
        UUID tenant = UUID.randomUUID();
        LoyaltyUser customer = user(UUID.randomUUID());
        customer.setTenantId(tenant);
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(customer));
        var m1 = new com.innbucks.loyaltyservice.entity.Merchant();
        m1.setId(UUID.randomUUID());
        var m2 = new com.innbucks.loyaltyservice.entity.Merchant();
        m2.setId(UUID.randomUUID());
        when(merchants.findByTenantId(tenant)).thenReturn(List.of(m1, m2));
        PublicTestController c = controller(true);

        assertThatThrownBy(() -> c.redeemPoints(PHONE,
                new PublicTestController.PublicRedeemPointsRequest(
                        new java.math.BigDecimal("500"), null, null, null)))
                .isInstanceOf(LoyaltyException.class)
                .hasMessageContaining("Supply merchantId");
    }

    @Test
    void voucherTransfer_takesTheTenantFromTheVoucherItself() {
        // No pin and no phone needed — the voucher row already knows.
        UUID tenant = UUID.randomUUID();
        UUID voucherId = UUID.randomUUID();
        UUID holderId = UUID.randomUUID();
        com.innbucks.loyaltyservice.entity.Voucher v =
                new com.innbucks.loyaltyservice.entity.Voucher();
        v.setId(voucherId);
        v.setTenantId(tenant);
        v.setAssignedUserId(holderId);
        when(vouchers.findById(voucherId)).thenReturn(java.util.Optional.of(v));
        when(users.findById(holderId)).thenReturn(java.util.Optional.of(user(holderId)));

        controller(true).transferVoucher(voucherId,
                new PublicTestController.PublicVoucherTransferRequest("+263772222222", null));

        verify(voucherService).transfer(eq(tenant), eq(voucherId), any());
    }

    // ---- the switch still governs the writes ----

    @Test
    void everyWriteIsAlsoDeadWhenDisabled() {
        PublicTestController c = controller(false);

        assertThatThrownBy(() -> c.sendPoints(PHONE,
                new PublicTestController.PublicSendPointsRequest(
                        "+263772222222", new java.math.BigDecimal("1"), null)))
                .isInstanceOf(LoyaltyException.class).hasMessage(GlobalExceptionHandler.NOT_FOUND_MESSAGE);
        assertThatThrownBy(() -> c.redeemPoints(PHONE,
                new PublicTestController.PublicRedeemPointsRequest(
                        new java.math.BigDecimal("1"), null, null, null)))
                .isInstanceOf(LoyaltyException.class).hasMessage(GlobalExceptionHandler.NOT_FOUND_MESSAGE);
        assertThatThrownBy(() -> c.transferVoucher(UUID.randomUUID(),
                new PublicTestController.PublicVoucherTransferRequest("+263772222222", null)))
                .isInstanceOf(LoyaltyException.class).hasMessage(GlobalExceptionHandler.NOT_FOUND_MESSAGE);
        assertThatThrownBy(() -> c.redeemVoucher(
                new PublicTestController.PublicRedeemVoucherRequest("VCH-1", null)))
                .isInstanceOf(LoyaltyException.class).hasMessage(GlobalExceptionHandler.NOT_FOUND_MESSAGE);

        // Nothing reached the database or any service.
        verify(users, never()).findByPhoneNumber(any());
        verify(vouchers, never()).findById(any());
        verify(transfers, never()).transfer(any(), any());
    }

    // ---- voucher codes are typed by people ----

    @Test
    void redeemVoucher_acceptsTheCodeGrouped_andRedeemsTheStoredCode() {
        UUID tenant = UUID.randomUUID();
        UUID merchant = UUID.randomUUID();
        com.innbucks.loyaltyservice.entity.Voucher v = new com.innbucks.loyaltyservice.entity.Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(tenant);
        v.setMerchantId(merchant);
        v.setCode("9087876598764566");
        // This lookup runs BEFORE voucherService.redeem and 404s on a miss, so it
        // must be the typed-code lookup, not an exact repository match.
        when(voucherService.findByTypedCode("9087 8765 9876 4566")).thenReturn(java.util.Optional.of(v));

        controller(true).redeemVoucher(
                new PublicTestController.PublicRedeemVoucherRequest("9087 8765 9876 4566", null));

        org.mockito.ArgumentCaptor<com.innbucks.loyaltyservice.dto.Dtos.RedeemVoucherRequest> req =
                org.mockito.ArgumentCaptor.forClass(com.innbucks.loyaltyservice.dto.Dtos.RedeemVoucherRequest.class);
        verify(voucherService).redeemIdempotent(eq(tenant), eq(merchant), req.capture());
        assertThat(req.getValue().code()).isEqualTo("9087876598764566");
        verify(vouchers, never()).findByCode(any());
    }

    @Test
    void redeemVoucher_unknownCode_is404() {
        when(voucherService.findByTypedCode(any())).thenReturn(java.util.Optional.empty());

        assertThatThrownBy(() -> controller(true).redeemVoucher(
                new PublicTestController.PublicRedeemVoucherRequest("1234 5678 9012 3456", null)))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(ex -> assertThat(((LoyaltyException) ex).getStatus())
                        .isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND));
        verify(voucherService, never()).redeemIdempotent(any(), any(), any());
    }

    @Test
    void vouchersByPhone_aPartnerVoucher_carriesNeitherItsCodeNorItsLast4() {
        // Nothing on this unauthenticated surface proves who is asking, and no caller
        // here is the partner merchant's own staff (FC-79 follow-up, 2026-12-08). The
        // holder reads the code on /loyalty/users/me/vouchers.
        UUID userId = UUID.randomUUID();
        when(users.findByPhoneNumber(PHONE)).thenReturn(List.of(user(userId)));
        Voucher partner = voucher("4829137605128368", UUID.randomUUID());
        Voucher ordinary = voucher("5630219487361501", null);
        when(vouchers.findByAssignedUserIdInAndStatusIn(eq(List.of(userId)), any(), any()))
                .thenReturn(new PageImpl<>(List.of(partner, ordinary), PageRequest.of(0, 20), 2));

        List<Dtos.VoucherResponse> listed =
                controller(true).vouchersByPhone(PHONE, PageRequest.of(0, 20)).getBody().getData().getContent();

        assertThat(listed.get(0).code()).isNull();
        assertThat(listed.get(0).codeLast4()).isNull();
        assertThat(listed.get(1).code()).isEqualTo("5630219487361501");
    }

    private static Voucher voucher(String code, UUID partnerId) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(UUID.randomUUID());
        v.setMerchantId(UUID.randomUUID());
        v.setPartnerId(partnerId);
        v.setCode(code);
        v.setStatus(Voucher.Status.ISSUED);
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setAssigneePhone(PHONE);
        v.setValue(new BigDecimal("20.00"));
        v.setCurrency("USD");
        v.setRemainingBalance(new BigDecimal("20.00"));
        v.setUsesRemaining(1);
        v.setIssuedAt(Instant.now());
        return v;
    }

    private static LoyaltyUser user(UUID id) {
        LoyaltyUser u = new LoyaltyUser();
        u.setId(id);
        u.setPhoneNumber(PHONE);
        return u;
    }

    private static Page<Dtos.TransactionResponse> oneRow() {
        Dtos.TransactionResponse row = new Dtos.TransactionResponse(
                UUID.randomUUID(), TransactionType.PURCHASE, new BigDecimal("100.00"),
                new BigDecimal("10.00"), null, null, null, null,
                null, null, "ORDER-4471", Instant.parse("2026-08-24T09:15:00Z"), null,
                "USD", new BigDecimal("100.00"));
        return new PageImpl<>(List.of(row), PageRequest.of(0, 20), 1);
    }
}

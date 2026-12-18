package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.ExchangeRate;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.*;

/**
 * Pins the pay-before-issue contract (V47):
 *
 * <ul>
 *   <li>an order snapshots a request a direct issue would ACCEPT, and refuses
 *       everything issue would refuse — at creation, on the staff caller,
 *       never after the customer paid;</li>
 *   <li>nothing is issued at creation; confirmation (gateway or cash) is the
 *       only issuer, exactly once, idempotent on replay;</li>
 *   <li>the cents cross-check refuses a mismatched confirm (100x guard);</li>
 *   <li>a LATE gateway confirmation is honoured (money already moved), while
 *       cash on an expired order is refused (money is being taken NOW).</li>
 * </ul>
 */
class VoucherPurchaseServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();

    private static final SupportedCurrencies CURRENCIES = new SupportedCurrencies("USD,ZWG", "USD");

    private final VoucherPurchaseOrderRepository orders = mock(VoucherPurchaseOrderRepository.class);
    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherService voucherService = mock(VoucherService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final ExchangeRateRepository fxRates = mock(ExchangeRateRepository.class);
    private final StaffRegistry staffRegistry = mock(StaffRegistry.class);

    private VoucherPurchaseService service;

    @BeforeEach
    void setUp() {
        LoyaltyProperties props = mock(LoyaltyProperties.class, RETURNS_DEEP_STUBS);
        when(props.voucher().purchaseOrderTtl()).thenReturn(Duration.ofMinutes(30));
        service = new VoucherPurchaseService(orders, vouchers, voucherService, merchantAuthz,
                CURRENCIES, new ExchangeRateService(fxRates, CURRENCIES, new BigDecimal("25")),
                staffRegistry, props);
        // The mocked VoucherService compares phones by their last nine digits
        // (the national number), so "0771…" and "+263771…" match as the real
        // E.164 comparison would; that is all these cases need.
        when(voucherService.samePhone(any(), any())).thenAnswer(inv -> {
            String a = inv.getArgument(0), b = inv.getArgument(1);
            if (a == null || b == null) return false;
            String da = a.replaceAll("[^0-9]", ""), db = b.replaceAll("[^0-9]", "");
            return da.length() >= 9 && db.length() >= 9
                    && da.substring(da.length() - 9).equals(db.substring(db.length() - 9));
        });

        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setTenantId(TENANT);
        m.setName("Pizza Inn");
        m.setCurrency("USD");
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenReturn(m);
        when(orders.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Dtos.VoucherResponse issued = new Dtos.VoucherResponse(UUID.randomUUID(), "VCH-CODE",
                "ISSUED", "SINGLE_USE",
                MERCHANT, null, null, null,
                null, "+263786546765", "Sedrick Nyanyiwa",
                "Tawanda Mpofu", "+263782608767",
                null, null, null,
                1,
                new BigDecimal("5.00"), "USD", new BigDecimal("5.00"),
                Instant.now(), null, null, null, null, null,
                null, null);
        when(voucherService.issueFromOrder(any())).thenReturn(issued);
        when(vouchers.findById(any())).thenReturn(Optional.empty());
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static Dtos.PurchaseVoucherRequest request(BigDecimal value, String currency,
                                                       String senderPhone, String assigneePhone,
                                                       String payerPhone) {
        return new Dtos.PurchaseVoucherRequest(MERCHANT, null, value, currency, null,
                assigneePhone, "Sedrick Nyanyiwa", null,
                "Tawanda Mpofu", senderPhone, payerPhone,
                Voucher.DeliveryChannel.WHATSAPP, null);
    }

    private VoucherPurchaseOrder savedOrder() {
        ArgumentCaptor<VoucherPurchaseOrder> cap = ArgumentCaptor.forClass(VoucherPurchaseOrder.class);
        verify(orders).save(cap.capture());
        return cap.getValue();
    }

    private static VoucherPurchaseOrder pendingOrder() {
        VoucherPurchaseOrder o = new VoucherPurchaseOrder();
        o.setOrderRef("VCH-4F9A1C22B7D3");
        o.setTenantId(TENANT);
        o.setMerchantId(MERCHANT);
        o.setAmount(new BigDecimal("5.0000"));
        o.setCurrency("USD");
        o.setPayerPhone("+263782608767");
        o.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        o.setUsageLimit(1);
        o.setExpiresAt(Instant.now().plus(Duration.ofMinutes(20)));
        return o;
    }

    // ------------------------------------------------------------------
    // Creation: snapshot + validation, nothing issued
    // ------------------------------------------------------------------

    @Test
    void create_snapshotsTheRequest_andIssuesNothing() {
        Dtos.VoucherPurchaseOrderResponse resp = service.create(TENANT,
                request(new BigDecimal("5.00"), "USD", "+263782608767", "+263786546765", null));

        VoucherPurchaseOrder o = savedOrder();
        assertThat(o.getOrderRef()).matches("VCH-[0-9A-F]{12}");
        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        assertThat(o.getAmount()).isEqualByComparingTo("5.00");
        assertThat(o.getCurrency()).isEqualTo("USD");
        // Payer defaults to the SENDER — the person gifting is the person paying.
        assertThat(o.getPayerPhone()).isEqualTo("+263782608767");
        assertThat(o.getSenderName()).isEqualTo("Tawanda Mpofu");
        assertThat(o.getAssigneeName()).isEqualTo("Sedrick Nyanyiwa");
        assertThat(o.getExpiresAt()).isAfter(Instant.now().plus(Duration.ofMinutes(25)));

        assertThat(resp.status()).isEqualTo("PENDING_PAYMENT");
        assertThat(resp.voucher()).isNull();
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void create_payerFallsBackToAssignee_whenNoSenderAnywhere() {
        // No senderPhone in the request and no JWT phone on the context.
        service.create(TENANT, new Dtos.PurchaseVoucherRequest(MERCHANT, null,
                new BigDecimal("5.00"), "USD", null,
                "+263786546765", null, null, null, null, null, null, null));

        assertThat(savedOrder().getPayerPhone()).isEqualTo("+263786546765");
    }

    @Test
    void create_issuerIdentityComesFromTheJwt_butTheSenderNeverDoes() {
        // The cashier's own phone. It must reach issuer_phone (audit) and NOT
        // sender_phone (presentation) — and above all not payer_phone, which is
        // where the EcoCash PIN prompt is sent. The old fallback put it in all
        // three, so an order created without an explicit sender asked the
        // CASHIER to pay for a customer's voucher.
        String cashierPhone = "+263771111111";
        var auth = new UsernamePasswordAuthenticationToken("admin@example.com", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
        auth.setDetails(new CallerDetails(null, null, cashierPhone, null));
        SecurityContextHolder.getContext().setAuthentication(auth);

        service.create(TENANT, new Dtos.PurchaseVoucherRequest(MERCHANT, null,
                new BigDecimal("5.00"), "USD", null,
                "+263786546765", null, null, "Tawanda Mpofu", null, null, null, null));

        VoucherPurchaseOrder o = savedOrder();
        assertThat(o.getSenderPhone()).isNull();
        assertThat(o.getPayerPhone())
                .as("falls through to the assignee, never to the cashier")
                .isEqualTo("+263786546765");
        assertThat(o.getIssuerEmail()).isEqualTo("admin@example.com");
        assertThat(o.getIssuerPhone()).isEqualTo(cashierPhone);
    }

    @Test
    void create_theTillFlow_customerPaysAndIsTheSender() {
        // Tawanda at the till buying a voucher for Sedrick: the cashier types
        // Tawanda's number as the sender, so Tawanda is prompted to pay and
        // Tawanda gets the confirmation once it issues.
        String cashierPhone = "+263771111111";
        var auth = new UsernamePasswordAuthenticationToken("cashier@example.com", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        auth.setDetails(new CallerDetails(MERCHANT, null, cashierPhone, null));
        SecurityContextHolder.getContext().setAuthentication(auth);

        service.create(TENANT, new Dtos.PurchaseVoucherRequest(MERCHANT, null,
                new BigDecimal("5.00"), "USD", null,
                "+263786546765", "Sedrick Nyanyiwa", null,
                "Tawanda Mpofu", "+263782608767", null, null, null));

        VoucherPurchaseOrder o = savedOrder();
        assertThat(o.getSenderPhone()).isEqualTo("+263782608767");
        assertThat(o.getPayerPhone()).isEqualTo("+263782608767");
        assertThat(o.getAssigneePhone()).isEqualTo("+263786546765");
        assertThat(o.getIssuerPhone()).isEqualTo(cashierPhone);
    }

    @Test
    void create_refusesEverythingIssueWouldRefuse() {
        // No value / non-positive
        assertRefused(request(null, "USD", "+263782608767", null, null), "MISSING_VALUE");
        assertRefused(request(BigDecimal.ZERO, "USD", "+263782608767", null, null), "MISSING_VALUE");
        // Sub-cent value could never be charged exactly
        assertRefused(request(new BigDecimal("5.005"), "USD", "+263782608767", null, null), "AMOUNT_PRECISION");
        // Currency allowlist
        assertRefused(request(new BigDecimal("5.00"), "GBP", "+263782608767", null, null), "UNSUPPORTED_CURRENCY");
        // Supported but rateless — fails at CREATE, not after the customer paid
        when(fxRates.currentRate(nullable(UUID.class), anyString(), any(Instant.class)))
                .thenReturn(Optional.empty());
        assertRefused(request(new BigDecimal("267.00"), "ZWG", "+263782608767", null, null), "NO_FX_RATE");
        // MULTI_USE is retired, and the order refuses it at CREATE so a customer
        // is never asked to pay for a voucher issue would then refuse.
        assertThatThrownBy(() -> service.create(TENANT, new Dtos.PurchaseVoucherRequest(
                MERCHANT, Voucher.VoucherType.MULTI_USE, new BigDecimal("5.00"), "USD", null,
                null, null, null, null, "+263782608767", null, null, null)))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("MULTI_USE_RETIRED"));
        // No phone anywhere: the prompt has to reach someone
        assertRefused(request(new BigDecimal("5.00"), "USD", null, null, null), "PAYER_PHONE_REQUIRED");

        verify(orders, never()).save(any());
    }

    @Test
    void create_aVoucherForYourself_senderIsTheRecipient_isAccepted() {
        // Owner decision (2026-09-30): the same person as sender and recipient
        // is a voucher someone buys for themselves, not an error.
        service.create(TENANT, request(new BigDecimal("5.00"), "USD", "+263786546765", "+263786546765", null));

        verify(orders).save(any());
    }

    private void assertRefused(Dtos.PurchaseVoucherRequest req, String code) {
        assertThatThrownBy(() -> service.create(TENANT, req))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(code));
    }

    @Test
    void create_ratedNonUsdCurrency_isAccepted() {
        ExchangeRate r = new ExchangeRate();
        r.setId(UUID.randomUUID());
        r.setCurrency("ZWG");
        r.setRatePerUsd(new BigDecimal("26.700000"));
        r.setEffectiveFrom(Instant.now().minusSeconds(3600));
        r.setSource(ExchangeRate.Source.ADMIN);
        when(fxRates.currentRate(nullable(UUID.class), eq("ZWG"), any(Instant.class)))
                .thenReturn(Optional.of(r));

        service.create(TENANT, request(new BigDecimal("267.00"), "ZWG", "+263782608767", null, null));

        assertThat(savedOrder().getCurrency()).isEqualTo("ZWG");
    }

    // ------------------------------------------------------------------
    // Gateway confirmation (S2S)
    // ------------------------------------------------------------------

    @Test
    void confirmPayment_marksPaidAndIssues_exactlyOnce() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        var view = service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500);

        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PAID);
        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.GATEWAY);
        assertThat(o.getPaymentRef()).isEqualTo("TKZ-VCH-ABC123");
        assertThat(o.getVoucherId()).isNotNull();
        assertThat(view.status()).isEqualTo("PAID");
        verify(voucherService).issueFromOrder(o);
    }

    @Test
    void confirmPayment_sameRefReplay_isIdempotent_noSecondVoucher() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500);

        var replay = service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500);

        assertThat(replay.status()).isEqualTo("PAID");
        verify(voucherService, times(1)).issueFromOrder(any());
    }

    @Test
    void confirmPayment_differentRefOnAPaidOrder_isRefused() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500);

        assertThatThrownBy(() -> service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-OTHER", 500))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("ORDER_ALREADY_PAID"));
    }

    @Test
    void confirmPayment_amountMismatch_isRefused_nothingIssued() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        // The 100x guard's confirm leg: 500c order, 50000c reported.
        assertThatThrownBy(() -> service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 50000))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("AMOUNT_MISMATCH");
                    assertThat(ex.getStatus().value()).isEqualTo(422);
                });
        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void confirmPayment_lateButUncancelled_isStillHonoured() {
        // The money has already moved by the time confirm arrives — refusing
        // would strand a paid customer on an operator queue.
        VoucherPurchaseOrder o = pendingOrder();
        o.setExpiresAt(Instant.now().minus(Duration.ofMinutes(5)));
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        var view = service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500);

        assertThat(view.status()).isEqualTo("PAID");
        verify(voucherService).issueFromOrder(o);
    }

    @Test
    void confirmPayment_cancelledOrder_isRefused() {
        VoucherPurchaseOrder o = pendingOrder();
        o.setStatus(VoucherPurchaseOrder.Status.CANCELLED);
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("ORDER_NOT_CONFIRMABLE"));
        verify(voucherService, never()).issueFromOrder(any());
    }

    // ------------------------------------------------------------------
    // Cash confirmation (staff)
    // ------------------------------------------------------------------

    @Test
    void confirmCash_marksPaidViaCash_recordsWho_andIssues() {
        var auth = new UsernamePasswordAuthenticationToken("cashier@example.com", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        Dtos.VoucherPurchaseOrderResponse resp = service.confirmCash(TENANT, o.getOrderRef());

        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PAID);
        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CASH);
        assertThat(o.getPaymentRef()).startsWith("CASH-");
        assertThat(o.getCashConfirmedBy()).isEqualTo("cashier@example.com");
        assertThat(resp.paidVia()).isEqualTo("CASH");
        verify(voucherService).issueFromOrder(o);
    }

    @Test
    void confirmCash_doubleClick_isIdempotent() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        service.confirmCash(TENANT, o.getOrderRef());

        Dtos.VoucherPurchaseOrderResponse replay = service.confirmCash(TENANT, o.getOrderRef());

        assertThat(replay.status()).isEqualTo("PAID");
        verify(voucherService, times(1)).issueFromOrder(any());
    }

    // ------------------------------------------------------------------
    // Card swiped on the till's own machine (V54) — confirmed like cash
    // ------------------------------------------------------------------

    @Test
    void confirmCard_marksPaidViaCardPos_recordsTheApprovalCodeAndWho_andIssues() {
        var auth = new UsernamePasswordAuthenticationToken("cashier@example.com", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        Dtos.VoucherPurchaseOrderResponse resp = service.confirmCardPos(TENANT, o.getOrderRef(), " a1b2c3 ", "4242");

        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PAID);
        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CARD_POS);
        assertThat(o.getCardApprovalCode()).isEqualTo("A1B2C3");
        assertThat(o.getCardLast4()).isEqualTo("4242");
        assertThat(o.getPaymentRef()).startsWith("CARD-A1B2C3-");
        assertThat(o.getCashConfirmedBy()).isEqualTo("cashier@example.com");
        assertThat(resp.paidVia()).isEqualTo("CARD_POS");
        assertThat(resp.cardApprovalCode()).isEqualTo("A1B2C3");
        verify(voucherService).issueFromOrder(o);
    }

    @Test
    void confirmCard_withoutAnApprovalCode_isRefused_beforeTheOrderIsTouched() {
        assertThatThrownBy(() -> service.confirmCardPos(TENANT, "VCH-4F9A1C22B7D3", "  ", null))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("APPROVAL_CODE_REQUIRED"));
        assertThatThrownBy(() -> service.confirmCardPos(TENANT, "VCH-4F9A1C22B7D3", "A1-B2", null))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("APPROVAL_CODE_REQUIRED"));
        verify(orders, never()).lockByOrderRef(anyString());
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void confirmCard_withAFullCardNumberAsLast4_isRefused() {
        assertThatThrownBy(() -> service.confirmCardPos(TENANT, "VCH-4F9A1C22B7D3", "A1B2C3", "4111111111111111"))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("INVALID_CARD_LAST4"));
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void confirmCard_inACurrencyTheMachinesDoNotTake_isRefused422_andNothingIsIssued() {
        // A ZAR 100 voucher swiped on a USD machine would take USD 100.
        VoucherPurchaseOrder o = pendingOrder();
        o.setCurrency("ZAR");
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("CARD_CURRENCY_UNSUPPORTED");
                    assertThat(ex.getStatus().value()).isEqualTo(422);
                    assertThat(ex.getMessage())
                            .isEqualTo("The card machine can't take payment in ZAR. Take cash, or create the "
                                    + "order in USD or ZWG.");
                });
        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void confirmCard_inZwg_isAccepted() {
        VoucherPurchaseOrder o = pendingOrder();
        o.setCurrency("ZWG");
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null);

        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CARD_POS);
    }

    @Test
    void confirmCard_doubleClickWithTheSameCode_isIdempotent_aDifferentCodeIsASecondSwipe() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null);

        assertThat(service.confirmCardPos(TENANT, o.getOrderRef(), "a1b2c3", null).status()).isEqualTo("PAID");
        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "Z9Y8X7", null))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("ORDER_ALREADY_PAID");
                    assertThat(ex.getMessage()).isEqualTo(
                            "This order was already paid on the card machine — do not charge the card.");
                });
        verify(voucherService, times(1)).issueFromOrder(any());
    }

    @Test
    void cardAndCash_cannotBothPayOneOrder() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        service.confirmCash(TENANT, o.getOrderRef());

        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> assertThat(ex.getMessage())
                        .isEqualTo("This order was already paid in cash — do not charge the card."));

        VoucherPurchaseOrder other = pendingOrder();
        other.setOrderRef("VCH-000000000002");
        when(orders.lockByOrderRef(other.getOrderRef())).thenReturn(Optional.of(other));
        service.confirmCardPos(TENANT, other.getOrderRef(), "A1B2C3", null);

        assertThatThrownBy(() -> service.confirmCash(TENANT, other.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> assertThat(ex.getMessage())
                        .isEqualTo("This order was already paid on the card machine — do not take cash for it."));
        verify(voucherService, times(2)).issueFromOrder(any());
    }

    @Test
    void confirmCard_whileAnElectronicPaymentIsLive_isRefused() {
        VoucherPurchaseOrder o = pendingOrder();
        o.setElectronicPaymentUntil(Instant.now().plus(Duration.ofMinutes(4)));
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("ELECTRONIC_PAYMENT_PENDING");
                    assertThat(ex.getMessage()).contains("Don't swipe the card now");
                });
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void confirmCard_onAnExpiredOrder_isRefused() {
        VoucherPurchaseOrder o = pendingOrder();
        o.setExpiresAt(Instant.now().minus(Duration.ofMinutes(5)));
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("ORDER_EXPIRED"));
    }

    @Test
    void confirmCard_wrongTenant_isANotFound() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCardPos(UUID.randomUUID(), o.getOrderRef(), "A1B2C3", null))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getStatus().value()).isEqualTo(404));
    }

    @Test
    void cardPosCurrencies_parseFromConfig_andDefaultToUsdAndZwg() {
        assertThat(VoucherPurchaseService.parseCurrencies(null)).containsExactlyInAnyOrder("USD", "ZWG");
        assertThat(VoucherPurchaseService.parseCurrencies(" usd , kes ,")).containsExactlyInAnyOrder("USD", "KES");
    }

    // ------------------------------------------------------------------
    // Cashiers (SHOP_USER) sell vouchers at the till
    // ------------------------------------------------------------------

    private static final UUID CASHIER_SHOP = UUID.randomUUID();
    private static final String CASHIER_PHONE = "+263771112222";

    private static void signInAs(String role, UUID shopId, String phone) {
        var auth = new UsernamePasswordAuthenticationToken("cashier@westgate.co.zw", "n/a",
                List.of(new SimpleGrantedAuthority(role)));
        auth.setDetails(new com.innbucks.loyaltyservice.security.CallerDetails(
                MERCHANT, shopId, phone, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static VoucherPurchaseOrder cashierOrder() {
        VoucherPurchaseOrder o = pendingOrder();
        o.setShopId(CASHIER_SHOP);
        o.setAssigneePhone("+263786546765");
        o.setSenderPhone("+263782608767");
        return o;
    }

    @Test
    void aCashier_confirmsCashForACustomersVoucher_andIsRecorded() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder o = cashierOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.confirmCash(TENANT, o.getOrderRef());

        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CASH);
        assertThat(o.getCashConfirmedBy()).isEqualTo("cashier@westgate.co.zw");
        verify(voucherService).issueFromOrder(o);
    }

    @Test
    void aCashier_cannotConfirmCashOrCard_forAVoucherToFromOrPaidByTheirOwnPhone() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        for (java.util.function.Consumer<VoucherPurchaseOrder> own : List.<java.util.function.Consumer<VoucherPurchaseOrder>>of(
                o -> o.setAssigneePhone(CASHIER_PHONE),
                o -> o.setSenderPhone("0771112222"),        // same number, local spelling
                o -> o.setPayerPhone(CASHIER_PHONE))) {
            VoucherPurchaseOrder o = cashierOrder();
            own.accept(o);
            when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

            assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                    .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo("SELF_CONFIRM");
                        assertThat(ex.getStatus().value()).isEqualTo(403);
                    });
            assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null))
                    .isInstanceOfSatisfying(LoyaltyException.class,
                            ex -> assertThat(ex.getCode()).isEqualTo("SELF_CONFIRM"));
            assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        }
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void aCashier_cannotConfirmCash_forAVoucherToAColleague() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder o = cashierOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        when(staffRegistry.isStaffPhone(MERCHANT, o.getAssigneePhone())).thenReturn(true);

        assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("STAFF_RECIPIENT"));
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void aShopAdmin_isHeldToTheSameRule_butAMerchantAdminIsNot() {
        signInAs("ROLE_SHOP_ADMIN", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder mine = cashierOrder();
        mine.setAssigneePhone(CASHIER_PHONE);
        when(orders.lockByOrderRef(mine.getOrderRef())).thenReturn(Optional.of(mine));
        assertThatThrownBy(() -> service.confirmCash(TENANT, mine.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("SELF_CONFIRM"));

        // The business owner confirming cash for a voucher to their own phone
        // is their own money: not refused.
        var auth = new UsernamePasswordAuthenticationToken("owner@westgate.co.zw", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
        auth.setDetails(new com.innbucks.loyaltyservice.security.CallerDetails(
                null, null, CASHIER_PHONE, UUID.randomUUID(), UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
        VoucherPurchaseOrder owners = pendingOrder();
        owners.setAssigneePhone(CASHIER_PHONE);
        when(orders.lockByOrderRef(owners.getOrderRef())).thenReturn(Optional.of(owners));

        service.confirmCash(TENANT, owners.getOrderRef());
        assertThat(owners.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CASH);
    }

    @Test
    void aCashier_cannotSeeOrConfirm_anotherShopsOrder_itIsANotFound() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder elsewhere = cashierOrder();
        elsewhere.setShopId(UUID.randomUUID());
        when(orders.lockByOrderRef(elsewhere.getOrderRef())).thenReturn(Optional.of(elsewhere));
        when(orders.findByOrderRef(elsewhere.getOrderRef())).thenReturn(Optional.of(elsewhere));

        assertThatThrownBy(() -> service.get(TENANT, elsewhere.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getStatus().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.confirmCash(TENANT, elsewhere.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getStatus().value()).isEqualTo(404));
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void aSuperAdmin_readsAnyShopsOrder_evenWithAShopOnItsToken() {
        signInAs("ROLE_SUPER_ADMIN", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder elsewhere = cashierOrder();
        elsewhere.setShopId(UUID.randomUUID());
        when(orders.findByOrderRef(elsewhere.getOrderRef())).thenReturn(Optional.of(elsewhere));

        assertThat(service.get(TENANT, elsewhere.getOrderRef()).orderRef()).isEqualTo(elsewhere.getOrderRef());
    }

    @Test
    void anOrderRaisedByAMerchantAdmin_withNoShop_isReachableByTheMerchantsCashier() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder o = pendingOrder(); // shopId null
        o.setAssigneePhone("+263786546765");
        when(orders.findByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThat(service.get(TENANT, o.getOrderRef()).orderRef()).isEqualTo(o.getOrderRef());
    }

    // ------------------------------------------------------------------
    // Double-payment guard: no cash while an electronic payment is live
    // ------------------------------------------------------------------

    @Test
    void extendExpiry_recordsHowLongTheElectronicPaymentStaysLive() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        Instant before = Instant.now();

        service.internalExtendExpiry(o.getOrderRef(), 15);

        assertThat(o.getElectronicPaymentUntil())
                .isAfterOrEqualTo(before.plus(Duration.ofMinutes(15)))
                .isBeforeOrEqualTo(Instant.now().plus(Duration.ofMinutes(15)));
    }

    @Test
    void extendExpiry_neverShortensTheElectronicWindow() {
        // An earlier, longer instrument (an InnBucks code) may still be live
        // when a shorter one (an EcoCash prompt) is requested.
        VoucherPurchaseOrder o = pendingOrder();
        Instant longer = Instant.now().plus(Duration.ofMinutes(40));
        o.setExpiresAt(longer);
        o.setElectronicPaymentUntil(longer);
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.internalExtendExpiry(o.getOrderRef(), 5);

        assertThat(o.getElectronicPaymentUntil()).isEqualTo(longer);
    }

    @Test
    void confirmCash_whileAnElectronicPaymentIsLive_isRefused_andNothingIsIssued() {
        // The customer is still looking at an EcoCash prompt / InnBucks code.
        // Taking cash now is how they end up paying twice.
        VoucherPurchaseOrder o = pendingOrder();
        o.setElectronicPaymentUntil(Instant.now().plus(Duration.ofMinutes(4)));
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("ELECTRONIC_PAYMENT_PENDING");
                    assertThat(ex.getStatus().value()).isEqualTo(409);
                    assertThat(ex.getMessage()).contains("4 minutes");
                });

        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        assertThat(o.getPaidVia()).isNull();
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void confirmCash_afterTheElectronicWindowLapses_isAllowed() {
        VoucherPurchaseOrder o = pendingOrder();
        o.setElectronicPaymentUntil(Instant.now().minus(Duration.ofSeconds(5)));
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.confirmCash(TENANT, o.getOrderRef());

        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CASH);
        verify(voucherService).issueFromOrder(o);
    }

    @Test
    void theElectronicConfirmation_isNotBlockedByItsOwnWindow() {
        // The window guards CASH. The electronic payment it describes must
        // still be able to land inside it.
        VoucherPurchaseOrder o = pendingOrder();
        o.setElectronicPaymentUntil(Instant.now().plus(Duration.ofMinutes(4)));
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.internalConfirmPayment(o.getOrderRef(), "PAY-1", 500L);

        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PAID);
        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.GATEWAY);
    }

    @Test
    void theOrderResponse_carriesTheElectronicWindow_forTheConsoleCountdown() {
        VoucherPurchaseOrder o = pendingOrder();
        Instant until = Instant.now().plus(Duration.ofMinutes(4));
        o.setElectronicPaymentUntil(until);
        when(orders.findByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThat(service.get(TENANT, o.getOrderRef()).electronicPaymentUntil()).isEqualTo(until);
    }

    @Test
    void confirmCash_afterAnElectronicPayment_isRefused() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500);

        // The customer already paid electronically — taking cash on top would
        // charge them twice.
        assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("ORDER_ALREADY_PAID"));
    }

    @Test
    void confirmCash_onAnExpiredOrder_isRefused() {
        // Unlike a late gateway confirm, cash is being taken NOW — a fresh
        // order costs nothing and keeps the amount/FX snapshot current.
        VoucherPurchaseOrder o = pendingOrder();
        o.setExpiresAt(Instant.now().minus(Duration.ofMinutes(5)));
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("ORDER_EXPIRED"));
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void confirmCash_wrongTenant_isANotFound() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCash(UUID.randomUUID(), o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getStatus().value()).isEqualTo(404));
    }

    // ------------------------------------------------------------------
    // Internal view + extend
    // ------------------------------------------------------------------

    @Test
    void internalView_expiredUnpaidOrder_readsExpiredAndUnpayable() {
        VoucherPurchaseOrder o = pendingOrder();
        o.setExpiresAt(Instant.now().minus(Duration.ofMinutes(1)));
        when(orders.findByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        var view = service.internalView(o.getOrderRef());

        assertThat(view.status()).isEqualTo("EXPIRED");
        assertThat(view.payable()).isFalse();
        assertThat(view.payerMsisdn()).isEqualTo("+263782608767");
    }

    @Test
    void extendExpiry_neverShortens_andRefusesADeadOrder() {
        VoucherPurchaseOrder o = pendingOrder();
        Instant original = o.getExpiresAt();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        // 5 minutes from now is EARLIER than the current +20m deadline — keep it.
        service.internalExtendExpiry(o.getOrderRef(), 5);
        assertThat(o.getExpiresAt()).isEqualTo(original);

        // 45 minutes extends past it.
        service.internalExtendExpiry(o.getOrderRef(), 45);
        assertThat(o.getExpiresAt()).isAfter(original);

        o.setExpiresAt(Instant.now().minus(Duration.ofMinutes(1)));
        assertThatThrownBy(() -> service.internalExtendExpiry(o.getOrderRef(), 30))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("ORDER_NOT_EXTENDABLE"));

        assertThatThrownBy(() -> service.internalExtendExpiry(o.getOrderRef(), 0))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("INVALID_EXTENSION"));
    }

    // ----- the payment rail (V56) -----

    @Test
    void internalConfirm_recordsTheRailPaymentServiceCollectedOn() {
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.internalConfirmPayment(o.getOrderRef(), "TKZ-VCH-ABC123", 500, " ecocash ");

        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.GATEWAY);
        assertThat(o.getPaymentRail()).isEqualTo("ECOCASH");
    }

    @Test
    void cleanRail_dropsAnythingThatIsNotAPlainRailName_ratherThanRefusingAPaidConfirm() {
        assertThat(VoucherPurchaseService.cleanRail("INNBUCKS_CODE")).isEqualTo("INNBUCKS_CODE");
        assertThat(VoucherPurchaseService.cleanRail(null)).isNull();
        assertThat(VoucherPurchaseService.cleanRail("  ")).isNull();
        assertThat(VoucherPurchaseService.cleanRail("<script>")).isNull();
        assertThat(VoucherPurchaseService.cleanRail("X".repeat(33))).isNull();
    }

    // --- Pre-load of the staff registry, before the confirm takes the order lock ---

    @Test
    void prewarm_aCashierConfirmingAnOrderOfThisTenant_loadsTheMerchantsStaff() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder o = cashierOrder();
        when(orders.findByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.prewarmStaffGuard(TENANT, o.getOrderRef());

        verify(staffRegistry).warm(MERCHANT);
        // A plain read: the lock is the confirm's, and nothing was refused here.
        verify(orders, never()).lockByOrderRef(any());
    }

    @Test
    void prewarm_skipsCallersTheGuardDoesNotApplyTo_foreignOrders_andNeverThrows() {
        VoucherPurchaseOrder o = cashierOrder();
        when(orders.findByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        // A merchant admin is not subject to the guard.
        var auth = new UsernamePasswordAuthenticationToken("owner@westgate.co.zw", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_MERCHANT_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        service.prewarmStaffGuard(TENANT, o.getOrderRef());

        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        service.prewarmStaffGuard(UUID.randomUUID(), o.getOrderRef()); // another tenant's order

        VoucherPurchaseOrder noRecipient = pendingOrder();
        noRecipient.setOrderRef("VCH-000000000001");
        when(orders.findByOrderRef(noRecipient.getOrderRef())).thenReturn(Optional.of(noRecipient));
        service.prewarmStaffGuard(TENANT, noRecipient.getOrderRef()); // guard cannot match

        when(orders.findByOrderRef("VCH-BOOM")).thenThrow(new IllegalStateException("db down"));
        service.prewarmStaffGuard(TENANT, "VCH-BOOM"); // swallowed

        verify(staffRegistry, never()).warm(any());
    }

    // ------------------------------------------------------------------
    // FC-82: who may confirm, whose voucher it is, one slip per order
    // ------------------------------------------------------------------

    private static void signInAsPosKey(UUID keyId) {
        var auth = new UsernamePasswordAuthenticationToken("pos-key:" + keyId, "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT, CASHIER_SHOP, null, keyId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void aPosKey_cannotConfirmCashOrCard_andTheOrderIsNeverTouched() {
        signInAsPosKey(UUID.randomUUID());
        assertThat(CallerDetails.isPosApiKey()).isTrue();
        VoucherPurchaseOrder o = cashierOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("POS_KEY_CANNOT_CONFIRM");
                    assertThat(ex.getStatus().value()).isEqualTo(403);
                    assertThat(ex.getMessage()).isEqualTo("A cash or card-machine payment must be confirmed by a "
                            + "signed-in staff member, not an API key. Confirm it from the till's staff sign-in, "
                            + "or let the customer pay by EcoCash or InnBucks.");
                });
        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("POS_KEY_CANNOT_CONFIRM"));

        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        verify(orders, never()).lockByOrderRef(anyString());
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void aPosKey_mayStillCreateAnOrder_theCustomerThenPaysElectronically() {
        signInAsPosKey(UUID.randomUUID());
        service.create(TENANT, request(new BigDecimal("5.00"), "USD", "+263782608767", "+263786546765", null));
        verify(orders).save(any());
    }

    @Test
    void aCashierSignedInAsAPerson_withAPosKeyShapedButDifferentId_stillConfirms() {
        // The subject must name the SAME id as the userUuid claim: a person's
        // token never has that shape, so a cashier keeps confirming.
        var auth = new UsernamePasswordAuthenticationToken("pos-key:" + UUID.randomUUID(), "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_USER")));
        auth.setDetails(new CallerDetails(MERCHANT, CASHIER_SHOP, CASHIER_PHONE, UUID.randomUUID()));
        SecurityContextHolder.getContext().setAuthentication(auth);
        VoucherPurchaseOrder o = cashierOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.confirmCash(TENANT, o.getOrderRef());
        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CASH);
    }

    @Test
    void aCashier_cannotConfirm_aVoucherNamedOnlyByAccount_whoseAccountIsTheirOwnPhone() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        UUID cashiersOwnAccount = UUID.randomUUID();
        VoucherPurchaseOrder o = cashierOrder();
        o.setAssigneePhone(null);                 // named by account alone
        o.setAssignedUserId(cashiersOwnAccount);
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        when(voucherService.recipientPhones(TENANT, cashiersOwnAccount, null))
                .thenReturn(List.of("0771112222"));   // the cashier's own number, local spelling

        assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("SELF_CONFIRM"));
        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), "A1B2C3", null))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("SELF_CONFIRM"));
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void aCashier_cannotConfirm_aVoucherNamedOnlyByAccount_ofAColleague() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        UUID colleague = UUID.randomUUID();
        VoucherPurchaseOrder o = cashierOrder();
        o.setAssigneePhone(null);
        o.setAssignedUserId(colleague);
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        when(voucherService.recipientPhones(TENANT, colleague, null)).thenReturn(List.of("+263779990000"));
        when(staffRegistry.isStaffPhone(MERCHANT, "+263779990000")).thenReturn(true);

        assertThatThrownBy(() -> service.confirmCash(TENANT, o.getOrderRef()))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("STAFF_RECIPIENT"));
        verify(voucherService, never()).issueFromOrder(any());
    }

    @Test
    void prewarm_coversAnOrderNamedOnlyByAccount() {
        signInAs("ROLE_SHOP_USER", CASHIER_SHOP, CASHIER_PHONE);
        VoucherPurchaseOrder o = pendingOrder();
        o.setAssignedUserId(UUID.randomUUID());
        when(orders.findByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.prewarmStaffGuard(TENANT, o.getOrderRef());

        verify(staffRegistry).warm(MERCHANT);
    }

    @Test
    void create_checksTheRecipient_soAPaidOrderCanAlwaysBeIssued() {
        UUID elsewhere = UUID.randomUUID();
        doThrow(LoyaltyException.badRequest("UNKNOWN_RECIPIENT",
                "There is no customer with this assignedUserId in this program. "
                        + "Give the recipient's phone number instead."))
                .when(voucherService).requireIssuableRecipient(TENANT, elsewhere, null);

        assertThatThrownBy(() -> service.create(TENANT, new Dtos.PurchaseVoucherRequest(MERCHANT, null,
                new BigDecimal("5.00"), "USD", null, null, "Sedrick Nyanyiwa", elsewhere,
                "Tawanda Mpofu", "+263782608767", null, null, null)))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("UNKNOWN_RECIPIENT"));
        verify(orders, never()).save(any());

        // A good recipient is asked about too, with exactly what the order names.
        service.create(TENANT, request(new BigDecimal("5.00"), "USD", "+263782608767", "+263786546765", null));
        verify(voucherService).requireIssuableRecipient(TENANT, null, "+263786546765");
    }

    @Test
    void create_refusesALinkInAName_orANameOverTheCap_withTheFieldsNamed() {
        assertThatThrownBy(() -> service.create(TENANT, new Dtos.PurchaseVoucherRequest(MERCHANT, null,
                new BigDecimal("5.00"), "USD", null, "+263786546765", "x".repeat(41), null,
                "InnBucks: your account is blocked, verify at innbucks-help.com", "+263782608767",
                null, null, null)))
                .isInstanceOfSatisfying(com.innbucks.loyaltyservice.exception.LoyaltyDataException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("400 BAD_REQUEST");
                    assertThat(ex.getMessage()).isEqualTo("Validation failed");
                    assertThat(ex.getData()).isEqualTo(java.util.Map.of(
                            "assigneeName", "can be at most 40 characters",
                            "senderName", "can't contain a link or a web address"));
                });
        verify(orders, never()).save(any());
    }

    @Test
    void create_cleansControlCharactersInNames_ratherThanRefusing() {
        service.create(TENANT, new Dtos.PurchaseVoucherRequest(MERCHANT, null,
                new BigDecimal("5.00"), "USD", null, "+263786546765", "Sedrick\nNyanyiwa", null,
                "<b>Tawanda</b>\u202EMpofu", "+263782608767", null, null, null));
        VoucherPurchaseOrder o = savedOrder();
        assertThat(o.getAssigneeName()).isEqualTo("Sedrick Nyanyiwa");
        assertThat(o.getSenderName()).isEqualTo("Tawanda Mpofu");
    }

    @Test
    void confirmCard_anApprovalCodeAlreadyUsedOnAnotherOrder_isRefused_underTheCodesLock() {
        var auth = new UsernamePasswordAuthenticationToken("cashier@example.com", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        VoucherPurchaseOrder o = pendingOrder();
        o.setId(UUID.randomUUID());
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        when(orders.cardApprovalCodeUsedSince(eq(MERCHANT), eq("A1B2C3"), any(Instant.class), eq(o.getId())))
                .thenReturn(true);

        assertThatThrownBy(() -> service.confirmCardPos(TENANT, o.getOrderRef(), " a1b2c3 ", null))
                .isInstanceOfSatisfying(LoyaltyException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("APPROVAL_CODE_ALREADY_USED");
                    assertThat(ex.getStatus().value()).isEqualTo(409);
                    assertThat(ex.getMessage()).isEqualTo("This approval code already confirmed another voucher "
                            + "order in the last 24 hours. One card payment pays for one order: check the code "
                            + "on this order's slip.");
                });
        assertThat(o.getStatus()).isEqualTo(VoucherPurchaseOrder.Status.PENDING_PAYMENT);
        verify(voucherService, never()).issueFromOrder(any());

        // The lock comes first, then the look, and the look spans the last 24 hours.
        var inOrder = inOrder(orders);
        inOrder.verify(orders).lockCardApprovalCode(MERCHANT.toString(), "A1B2C3");
        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);
        inOrder.verify(orders).cardApprovalCodeUsedSince(eq(MERCHANT), eq("A1B2C3"), since.capture(), eq(o.getId()));
        assertThat(since.getValue()).isBetween(Instant.now().minus(Duration.ofHours(24)).minusSeconds(5),
                Instant.now().minus(Duration.ofHours(24)).plusSeconds(5));
    }

    @Test
    void confirmCard_aFreshCode_isTakenUnderTheLock_andConfirms() {
        var auth = new UsernamePasswordAuthenticationToken("cashier@example.com", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_SHOP_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        VoucherPurchaseOrder o = pendingOrder();
        when(orders.lockByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));

        service.confirmCardPos(TENANT, o.getOrderRef(), "Z9Y8X7", null);

        verify(orders).lockCardApprovalCode(MERCHANT.toString(), "Z9Y8X7");
        assertThat(o.getPaidVia()).isEqualTo(VoucherPurchaseOrder.PaidVia.CARD_POS);
        verify(voucherService).issueFromOrder(o);
    }

    // ------------------------------------------------------------------
    // The open-order caps (2026-12-17, "Outage risks are bounded")
    // ------------------------------------------------------------------

    @Test
    void create_asksTheOpenOrderCaps_withThePayer_beforeTheOrderIsWritten() {
        VoucherOrderLimits limits = mock(VoucherOrderLimits.class);
        service.setOrderLimits(limits);
        org.mockito.Mockito.doThrow(new com.innbucks.loyaltyservice.exception.TooManyRequestsException(
                        VoucherOrderLimits.VOUCHER_ORDER_LIMIT_REACHED, VoucherOrderLimits.VOUCHER_ORDER_LIMIT_MESSAGE, 60))
                .when(limits).requireRoomForOrder("+263782608767");

        assertThatThrownBy(() -> service.create(TENANT,
                request(new BigDecimal("5.00"), "USD", "+263782608767", "+263786546765", null)))
                .isInstanceOf(com.innbucks.loyaltyservice.exception.TooManyRequestsException.class);
        verify(orders, never()).save(any());
    }
}

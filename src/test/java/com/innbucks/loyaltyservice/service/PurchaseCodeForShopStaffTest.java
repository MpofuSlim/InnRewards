package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.config.SupportedCurrencies;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder;
import com.innbucks.loyaltyservice.repository.ExchangeRateRepository;
import com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who sees the issued voucher's code on a purchase order's response (FC-79,
 * owner decision 2026-12-08: "hide the code when it went to the phone").
 *
 * <p>Shop staff (a cashier, a shop admin, a POS key) do not get the code of a
 * voucher that was SENT to its holder's phone: the buyer has it on WhatsApp or
 * SMS, and a code a cashier can read is a voucher the cashier can spend. With
 * channel NONE (POS printing) or no holder phone nothing is sent, so the code
 * stays: the till prints it or hands it over. Merchant admins and SUPER_ADMIN
 * are unchanged. Decided from the STORED voucher.
 *
 * <p>Once the voucher has been TRANSFERRED (FC-79 follow-up, 2026-12-08) shop
 * staff lose the code whatever the channel: a transfer gives the new holder a
 * new code, and a cashier re-polling a printed voucher's order must never read
 * it.
 */
class PurchaseCodeForShopStaffTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String CODE = "4829137605128368";
    private static final String RECIPIENT = "+263786546765";

    private final VoucherPurchaseOrderRepository orders = mock(VoucherPurchaseOrderRepository.class);
    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final VoucherService voucherService = mock(VoucherService.class);
    private final MerchantAuthz merchantAuthz = mock(MerchantAuthz.class);
    private final StaffRegistry staffRegistry = mock(StaffRegistry.class);
    private VoucherPurchaseService service;

    @BeforeEach
    void setUp() {
        LoyaltyProperties props = mock(LoyaltyProperties.class, RETURNS_DEEP_STUBS);
        when(props.voucher().purchaseOrderTtl()).thenReturn(Duration.ofMinutes(30));
        SupportedCurrencies currencies = new SupportedCurrencies("USD", "USD");
        service = new VoucherPurchaseService(orders, vouchers, voucherService, merchantAuthz, currencies,
                new ExchangeRateService(mock(ExchangeRateRepository.class), currencies, new BigDecimal("25")),
                staffRegistry, props);
        Merchant m = new Merchant();
        m.setId(MERCHANT);
        m.setTenantId(TENANT);
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenReturn(m);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aCashier_doesNotGetTheCode_ofAVoucherSentToTheRecipientsPhone() {
        for (Voucher.DeliveryChannel sent : new Voucher.DeliveryChannel[] {
                Voucher.DeliveryChannel.WHATSAPP, Voucher.DeliveryChannel.SMS, null}) {
            paidOrder(sent, RECIPIENT);
            asCashier("ROLE_SHOP_USER");
            Dtos.VoucherResponse seen = poll();
            assertThat(seen.code()).as("channel " + sent).isNull();
            // Everything else of the voucher is still there for the receipt screen.
            assertThat(seen.assigneePhone()).isEqualTo(RECIPIENT);
            assertThat(seen.value()).isEqualByComparingTo("5.00");
            assertThat(seen.codeLast4()).isNull();
        }
    }

    @Test
    void aShopAdmin_andAPosKey_doNotGetIt_either() {
        paidOrder(Voucher.DeliveryChannel.WHATSAPP, RECIPIENT);
        asCashier("ROLE_SHOP_ADMIN");
        assertThat(poll().code()).isNull();

        UUID keyId = UUID.randomUUID();
        as("pos-key:" + keyId, keyId, "ROLE_SHOP_USER");
        assertThat(CallerDetails.isPosApiKey()).isTrue();
        assertThat(poll().code()).isNull();
    }

    @Test
    void aCashier_keepsTheCode_whenNothingWasSent() {
        // POS printing: the till prints the code on the slip.
        paidOrder(Voucher.DeliveryChannel.NONE, RECIPIENT);
        asCashier("ROLE_SHOP_USER");
        assertThat(poll().code()).isEqualTo(CODE);

        // No recipient phone: this response is the only way the code reaches the buyer.
        paidOrder(Voucher.DeliveryChannel.WHATSAPP, null);
        assertThat(poll().code()).isEqualTo(CODE);
        paidOrder(Voucher.DeliveryChannel.WHATSAPP, "  ");
        assertThat(poll().code()).isEqualTo(CODE);
    }

    @Test
    void merchantAdminsAndSuperAdmin_keepTheCode() {
        paidOrder(Voucher.DeliveryChannel.WHATSAPP, RECIPIENT);
        for (String[] roles : new String[][] {{"ROLE_MERCHANT_ADMIN"}, {"ROLE_SUPER_ADMIN"},
                {"ROLE_SHOP_ADMIN", "ROLE_MERCHANT_ADMIN"}, {"ROLE_SHOP_USER", "ROLE_SUPER_ADMIN"}}) {
            as("admin@test.local", UUID.randomUUID(), roles);
            assertThat(poll().code()).as(String.join("+", roles)).isEqualTo(CODE);
        }
    }

    @Test
    void theCashConfirmation_doesNotHandTheCashierTheCode_either() {
        VoucherPurchaseOrder order = pendingOrder(Voucher.DeliveryChannel.WHATSAPP, RECIPIENT);
        when(orders.lockByOrderRef(order.getOrderRef())).thenReturn(Optional.of(order));
        Voucher issued = voucher(Voucher.DeliveryChannel.WHATSAPP, RECIPIENT);
        when(voucherService.issueFromOrder(any())).thenReturn(VoucherService.toResponse(issued));
        when(vouchers.findById(issued.getId())).thenReturn(Optional.of(issued));
        asCashier("ROLE_SHOP_USER");

        Dtos.VoucherPurchaseOrderResponse confirmed = service.confirmCash(TENANT, order.getOrderRef());

        assertThat(confirmed.status()).isEqualTo("PAID");
        assertThat(confirmed.voucher().id()).isEqualTo(issued.getId());
        assertThat(confirmed.voucher().code()).isNull();
        // ...and a double-click replay answers the same way.
        assertThat(service.confirmCash(TENANT, order.getOrderRef()).voucher().code()).isNull();
    }

    @Test
    void theCardConfirmation_keepsAPrintedVouchersCodeForTheTill() {
        VoucherPurchaseOrder order = pendingOrder(Voucher.DeliveryChannel.NONE, null);
        when(orders.lockByOrderRef(order.getOrderRef())).thenReturn(Optional.of(order));
        Voucher issued = voucher(Voucher.DeliveryChannel.NONE, null);
        when(voucherService.issueFromOrder(any())).thenReturn(VoucherService.toResponse(issued));
        when(vouchers.findById(issued.getId())).thenReturn(Optional.of(issued));
        asCashier("ROLE_SHOP_USER");

        assertThat(service.confirmCardPos(TENANT, order.getOrderRef(), "A1B2C3", null).voucher().code())
                .isEqualTo(CODE);
    }

    @Test
    void aCashier_andAPosKey_doNotGetTheCode_ofAPrintedVoucherOnceItWasTransferred() {
        // Printed at the till (NONE), then transferred: the stored code is the NEW
        // holder's, and the order still points at the voucher.
        Voucher transferred = voucher(Voucher.DeliveryChannel.NONE, "+263779876543");
        transferred.setTransferredAt(Instant.now());
        transferred.setTransferredFromPhone(RECIPIENT);
        paidOrder(transferred);

        asCashier("ROLE_SHOP_USER");
        Dtos.VoucherResponse seen = poll();
        assertThat(seen.code()).isNull();
        assertThat(seen.codeLast4()).isNull();
        assertThat(seen.id()).isEqualTo(transferred.getId());

        asCashier("ROLE_SHOP_ADMIN");
        assertThat(poll().code()).isNull();

        UUID keyId = UUID.randomUUID();
        as("pos-key:" + keyId, keyId, "ROLE_SHOP_USER");
        assertThat(poll().code()).isNull();

        // Not transferred, the same printed voucher still hands the till its code.
        paidOrder(Voucher.DeliveryChannel.NONE, RECIPIENT);
        asCashier("ROLE_SHOP_USER");
        assertThat(poll().code()).isEqualTo(CODE);
    }

    @Test
    void merchantAdminsAndSuperAdmin_keepTheCode_ofATransferredVoucher() {
        Voucher transferred = voucher(Voucher.DeliveryChannel.NONE, "+263779876543");
        transferred.setTransferredAt(Instant.now());
        paidOrder(transferred);
        for (String role : new String[] {"ROLE_MERCHANT_ADMIN", "ROLE_SUPER_ADMIN"}) {
            as("admin@test.local", UUID.randomUUID(), role);
            assertThat(poll().code()).as(role).isEqualTo(CODE);
        }
    }

    // ------------------------------------------------------------ helpers

    private Dtos.VoucherResponse poll() {
        return service.get(TENANT, "VCH-4F9A1C22B7D3").voucher();
    }

    /** A PAID order whose voucher was issued with this channel and recipient phone. */
    private void paidOrder(Voucher.DeliveryChannel channel, String assigneePhone) {
        paidOrder(voucher(channel, assigneePhone));
    }

    /** A PAID order for this stored voucher. */
    private void paidOrder(Voucher v) {
        VoucherPurchaseOrder o = pendingOrder(v.getDeliveryChannel(), v.getAssigneePhone());
        o.setStatus(VoucherPurchaseOrder.Status.PAID);
        o.setPaidVia(VoucherPurchaseOrder.PaidVia.CASH);
        o.setPaidAt(Instant.now());
        o.setVoucherId(v.getId());
        when(orders.findByOrderRef(o.getOrderRef())).thenReturn(Optional.of(o));
        when(vouchers.findById(v.getId())).thenReturn(Optional.of(v));
    }

    private static VoucherPurchaseOrder pendingOrder(Voucher.DeliveryChannel channel, String assigneePhone) {
        VoucherPurchaseOrder o = new VoucherPurchaseOrder();
        o.setOrderRef("VCH-4F9A1C22B7D3");
        o.setTenantId(TENANT);
        o.setMerchantId(MERCHANT);
        o.setAmount(new BigDecimal("5.00"));
        o.setCurrency("USD");
        o.setPayerPhone("+263782608767");
        o.setAssigneePhone(assigneePhone);
        o.setDeliveryChannel(channel);
        o.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        o.setUsageLimit(1);
        o.setExpiresAt(Instant.now().plus(Duration.ofMinutes(20)));
        return o;
    }

    private static Voucher voucher(Voucher.DeliveryChannel channel, String assigneePhone) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(MERCHANT);
        v.setCode(CODE);
        v.setStatus(Voucher.Status.ISSUED);
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setAssigneePhone(assigneePhone);
        v.setDeliveryChannel(channel);
        v.setValue(new BigDecimal("5.00"));
        v.setCurrency("USD");
        v.setRemainingBalance(new BigDecimal("5.00"));
        v.setUsesRemaining(1);
        v.setIssuedAt(Instant.now());
        return v;
    }

    private static void asCashier(String role) {
        as("cashier@test.local", UUID.randomUUID(), role);
    }

    private static void as(String subject, UUID userId, String... roles) {
        var auth = new UsernamePasswordAuthenticationToken(subject, null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
        auth.setDetails(new CallerDetails(MERCHANT, null, null, userId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}

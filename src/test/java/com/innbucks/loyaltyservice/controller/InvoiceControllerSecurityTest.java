package com.innbucks.loyaltyservice.controller;

import com.innbucks.loyaltyservice.entity.Invoice;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.repository.InvoiceRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.FeesPermissions;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import com.innbucks.loyaltyservice.testsupport.TestJwtFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-80 through the real chain (minted JWT, {@code JwtFilter},
 * {@code @PreAuthorize}, {@code TenantContext}, the controller and service):
 * an invoice is what a merchant owes InnBucks, so only InnBucks generates one
 * or marks one paid. Before the fix the merchant's own MERCHANT_ADMIN and
 * SHOP_ADMIN were admitted to both, so a merchant could mark its own fee
 * invoice PAID with no payment, or invoice the period still running and leave
 * the rest of it unbilled. The merchant keeps reading its invoices.
 */
class InvoiceControllerSecurityTest extends ControllerSecurityTestBase {

    @Autowired MerchantRepository merchantRepository;
    @Autowired InvoiceRepository invoiceRepository;
    @Autowired VoucherRepository voucherRepository;

    private UUID tenant;
    private UUID merchant;
    private Invoice invoice;

    /** Two months ago, whole: over, and clear of the invoice seeded for last month. */
    private final LocalDate closedStart = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).minusMonths(2);
    private final LocalDate closedEnd = closedStart.plusMonths(1).minusDays(1);

    @BeforeEach
    void seed() {
        Tenant t = new Tenant();
        t.setCode("inv-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("Simbisa");
        t.setOrganizationId(TestJwtFactory.DEFAULT_ORGANIZATION);
        tenant = tenantRepository.save(t).getId();

        Merchant m = new Merchant();
        m.setTenantId(tenant);
        m.setName("Chicken Inn " + UUID.randomUUID());
        m.setOrganizationId(TestJwtFactory.DEFAULT_ORGANIZATION);
        m.setFeeIssuedType(Merchant.FeeType.FIXED);
        m.setFeeIssuedFixed(new BigDecimal("0.50"));
        merchant = merchantRepository.save(m).getId();

        LocalDate lastMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).minusMonths(1);
        Invoice inv = new Invoice();
        inv.setTenantId(tenant);
        inv.setMerchantId(merchant);
        inv.setInvoiceNumber("INV-SEC-" + ThreadLocalRandom.current().nextInt(100_000, 999_999));
        inv.setPeriodStart(lastMonth);
        inv.setPeriodEnd(lastMonth.plusMonths(1).minusDays(1));
        inv.setTotalAmount(new BigDecimal("82.40"));
        invoice = invoiceRepository.save(inv);
    }

    private String merchantAdmin() {
        return TestJwtFactory.merchantAdmin("owner@simbisa.example", jwtSecret);
    }

    private String shopAdmin() {
        return TestJwtFactory.shopAdmin("supervisor@simbisa.example", merchant, UUID.randomUUID(), jwtSecret);
    }

    /** InnBucks finance: a member of no tenant, holding the fee authority. */
    private String finance() {
        return TestJwtFactory.builder("finance@innbucks.co.zw").role("PRODUCT_OFFICER")
                .userId(UUID.randomUUID()).permissions(List.of(FeesPermissions.MANAGE)).sign(jwtSecret);
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder req, String token) {
        return req.header("Authorization", bearer(token)).header("X-Tenant-Id", tenant.toString());
    }

    private MockHttpServletRequestBuilder pay() {
        return post("/loyalty/invoices/{id}/pay", invoice.getId());
    }

    private MockHttpServletRequestBuilder generate(LocalDate start, LocalDate end) {
        return post("/loyalty/invoices/generate").contentType(MediaType.APPLICATION_JSON).content("""
                {"merchantId":"%s","periodStart":"%s","periodEnd":"%s"}""".formatted(merchant, start, end));
    }

    private Invoice.Status invoiceStatus() {
        return invoiceRepository.findById(invoice.getId()).orElseThrow().getStatus();
    }

    // ── the merchant ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("a merchant's own admin may not mark its own invoice paid")
    void merchantAdmin_mayNotMarkItsOwnInvoicePaid() throws Exception {
        mockMvc.perform(as(pay(), merchantAdmin()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("403 FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("You don't have permission to do that."));
        mockMvc.perform(as(pay(), shopAdmin())).andExpect(status().isForbidden());

        assertThat(invoiceStatus()).isEqualTo(Invoice.Status.PENDING);
        assertThat(invoiceRepository.findById(invoice.getId()).orElseThrow().getPaidAt()).isNull();
    }

    @Test
    @DisplayName("a merchant's own admin may not generate an invoice, closed period or not")
    void merchantAdmin_mayNotGenerate() throws Exception {
        LocalDate thisMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
        for (String token : List.of(merchantAdmin(), shopAdmin())) {
            mockMvc.perform(as(generate(thisMonth, thisMonth.plusMonths(1).minusDays(1)), token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("403 FORBIDDEN"));
            mockMvc.perform(as(generate(closedStart, closedEnd), token)).andExpect(status().isForbidden());
        }
        assertThat(invoiceRepository.findByMerchantIdOrderByPeriodEndDesc(merchant)).hasSize(1);
    }

    @Test
    @DisplayName("the merchant still reads its own invoices")
    void merchantAdmin_stillReadsItsInvoices() throws Exception {
        mockMvc.perform(as(get("/loyalty/invoices/merchant/{id}", merchant), merchantAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].id").value(invoice.getId().toString()));
        mockMvc.perform(as(get("/loyalty/invoices/merchant/{id}", merchant), shopAdmin()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("read-only platform access and a staff role without the code are refused")
    void readersAndStaffWithoutTheCode_areRefused() throws Exception {
        String reader = TestJwtFactory.builder("dev@innbucks.co.zw").role("PRODUCT_OFFICER")
                .userId(UUID.randomUUID()).permissions(List.of(ReportsPermissions.READ)).sign(jwtSecret);
        String officer = TestJwtFactory.builder("po@innbucks.co.zw").role("PRODUCT_OFFICER")
                .userId(UUID.randomUUID()).sign(jwtSecret);
        for (String token : List.of(reader, officer)) {
            mockMvc.perform(as(pay(), token)).andExpect(status().isForbidden());
            mockMvc.perform(as(generate(closedStart, closedEnd), token)).andExpect(status().isForbidden());
        }
        assertThat(invoiceStatus()).isEqualTo(Invoice.Status.PENDING);
    }

    // ── InnBucks ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("SUPER_ADMIN marks an invoice paid")
    void superAdmin_marksPaid() throws Exception {
        mockMvc.perform(as(pay(), TestJwtFactory.superAdmin(jwtSecret)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PAID"));
        assertThat(invoiceStatus()).isEqualTo(Invoice.Status.PAID);
    }

    @Test
    @DisplayName("a finance role holding loyalty-fees:manage marks paid in a tenant it is no member of")
    void finance_marksPaid_withoutMembership() throws Exception {
        mockMvc.perform(as(pay(), finance()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("200 OK"))
                .andExpect(jsonPath("$.message").value("Invoice marked as paid"));
        assertThat(invoiceStatus()).isEqualTo(Invoice.Status.PAID);
    }

    @Test
    @DisplayName("an invoice of another tenant is CROSS_TENANT, even for InnBucks")
    void finance_anotherTenantsInvoice_isCrossTenant() throws Exception {
        UUID other = newTenant("other");
        mockMvc.perform(pay().header("Authorization", bearer(finance())).header("X-Tenant-Id", other.toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CROSS_TENANT"));
        assertThat(invoiceStatus()).isEqualTo(Invoice.Status.PENDING);
    }

    @Test
    @DisplayName("the period still running is refused, even for InnBucks")
    void finance_mayNotGenerateAPeriodThatHasNotEnded() throws Exception {
        LocalDate thisMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
        LocalDate end = thisMonth.plusMonths(1).minusDays(1);
        mockMvc.perform(as(generate(thisMonth, end), finance()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVOICE_PERIOD_NOT_ENDED"))
                .andExpect(jsonPath("$.message").value("This billing period ends on " + end
                        + " and has not ended yet. Invoice it from " + end.plusDays(1) + "."));
    }

    @Test
    @DisplayName("InnBucks generates a closed period once; again is INVOICE_EXISTS, a part of it OVERLAPS")
    void finance_generatesAClosedPeriodOnce() throws Exception {
        Voucher v = new Voucher();
        v.setTenantId(tenant);
        v.setMerchantId(merchant);
        v.setCode("9" + String.format("%015d", ThreadLocalRandom.current().nextLong(1_000_000_000_000_000L)));
        v.setSignature("test-signature");
        v.setAssigneePhone("+263771234567");
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setValue(new BigDecimal("5.00"));
        v.setCurrency("USD");
        v.setStatus(Voucher.Status.ISSUED);
        v.setIssuedAt(closedStart.plusDays(3).atStartOfDay().toInstant(ZoneOffset.UTC));
        v.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        voucherRepository.save(v);

        mockMvc.perform(as(generate(closedStart, closedEnd), finance()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.periodStart").value(closedStart.toString()))
                .andExpect(jsonPath("$.data.totalAmount").value(0.5));
        mockMvc.perform(as(generate(closedStart, closedEnd), finance()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVOICE_EXISTS"));
        mockMvc.perform(as(generate(closedStart.plusDays(10), closedEnd.plusDays(5)), finance()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVOICE_PERIOD_OVERLAPS"));
    }
}

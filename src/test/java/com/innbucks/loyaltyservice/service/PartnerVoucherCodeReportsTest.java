package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.VoucherReportDtos.VoucherDetail;
import com.innbucks.loyaltyservice.dto.VoucherReportFilters;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.repository.CampaignRepository;
import com.innbucks.loyaltyservice.repository.FraudAttemptRepository;
import com.innbucks.loyaltyservice.repository.InvoiceRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.repository.VoucherTemplateRepository;
import com.innbucks.loyaltyservice.security.ReportsPermissions;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A PARTNER voucher's code in the reports (FC-79, owner decisions 2026-12-08:
 * "hide them, show the last 4", then the last 4 for the escrow merchant's own
 * staff only): the report rows, the single-voucher detail, the CSV export and
 * the fraud feed withhold it from everyone but SUPER_ADMIN, and the report
 * search never matches it for them. The mapper sets the last 4 wherever the
 * code is withheld; the CSV and the fraud feed keep it only for a merchant
 * scope holding the voucher's merchant (the report rows and detail are scoped
 * by the controller: {@code PartnerVoucherCodeReportControllerTest}). An
 * ordinary voucher is unaffected.
 */
class PartnerVoucherCodeReportsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID ESCROW = UUID.randomUUID();
    private static final UUID ORDINARY = UUID.randomUUID();
    private static final UUID PARTNER = UUID.randomUUID();
    private static final String PARTNER_CODE = "4829137605128368";
    private static final String ORDINARY_CODE = "5630219487361501";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final FraudAttemptRepository fraud = mock(FraudAttemptRepository.class);
    private final ReportingService reporting = new ReportingService(
            mock(TenantRepository.class), mock(MerchantRepository.class), mock(LoyaltyUserRepository.class),
            mock(LoyaltyTransactionRepository.class), vouchers, mock(InvoiceRepository.class), fraud,
            mock(CampaignRepository.class), mock(MerchantService.class), mock(UserService.class),
            mock(ShopService.class), mock(ShopRepository.class), mock(VoucherTemplateRepository.class),
            mock(VoucherRedemptionRepository.class), mock(LoyaltyRuleRepository.class));

    private final Voucher partnerVoucher = voucher(PARTNER_CODE, ESCROW, PARTNER);
    private final Voucher ordinaryVoucher = voucher(ORDINARY_CODE, ORDINARY, null);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(vouchers.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(partnerVoucher, ordinaryVoucher)));
        // The CSV export reads through the keyset exportPage (2026-12-17): the
        // first page (offset 0) holds both; the row-cap probe finds nothing.
        when(vouchers.exportPage(any(), any(), any(), org.mockito.ArgumentMatchers.eq(0),
                org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(partnerVoucher, ordinaryVoucher));
        when(vouchers.findById(partnerVoucher.getId())).thenReturn(Optional.of(partnerVoucher));
        when(vouchers.findById(ordinaryVoucher.getId())).thenReturn(Optional.of(ordinaryVoucher));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------ report rows and detail

    @Test
    void reportRows_theEscrowMerchantsAdmin_getsTheLast4_andAnOrdinaryVoucherIsUnaffected() {
        as("ROLE_MERCHANT_ADMIN");
        List<VoucherDetail> rows = rows();

        assertThat(rows.get(0).code()).isNull();
        assertThat(rows.get(0).codeLast4()).isEqualTo("8368");
        assertThat(rows.get(0).faceValue()).isEqualByComparingTo("20.00");
        assertThat(rows.get(1).code()).isEqualTo(ORDINARY_CODE);
        assertThat(rows.get(1).codeLast4()).isNull();
    }

    @Test
    void reportRows_superAdmin_getsEveryCode() {
        as("ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        List<VoucherDetail> rows = rows();

        assertThat(rows.get(0).code()).isEqualTo(PARTNER_CODE);
        assertThat(rows.get(0).codeLast4()).isNull();
        assertThat(rows.get(1).code()).isEqualTo(ORDINARY_CODE);
    }

    @Test
    void theDetail_theEscrowMerchantsAdmin_getsTheLast4_superAdminTheCode() {
        as("ROLE_SHOP_ADMIN");
        VoucherDetail asStaff = reporting.voucherDetail(TENANT, partnerVoucher.getId());
        assertThat(asStaff.code()).isNull();
        assertThat(asStaff.codeLast4()).isEqualTo("8368");
        assertThat(reporting.voucherDetail(TENANT, ordinaryVoucher.getId()).code()).isEqualTo(ORDINARY_CODE);

        as("ROLE_SUPER_ADMIN");
        VoucherDetail asOwner = reporting.voucherDetail(TENANT, partnerVoucher.getId());
        assertThat(asOwner.code()).isEqualTo(PARTNER_CODE);
        assertThat(asOwner.codeLast4()).isNull();
    }

    // ------------------------------------------------------------ CSV

    @Test
    void theCsv_appendsCodeLast4AtTheEnd_andGivesItToTheEscrowMerchantsStaff() {
        as("ROLE_MERCHANT_ADMIN");
        List<String> lines = csv(false, Set.of(ESCROW, ORDINARY));

        assertThat(lines.get(0)).endsWith(",redeemScope,codeLast4");
        String partnerRow = row(lines, partnerVoucher);
        assertThat(partnerRow).doesNotContain(PARTNER_CODE).doesNotContain("4829-1376")
                .endsWith(",****8368");
        assertThat(column(partnerRow, 1)).isEmpty();
        String ordinaryRow = row(lines, ordinaryVoucher);
        assertThat(column(ordinaryRow, 1)).isEqualTo("5630-2194-8736-1501");
        assertThat(ordinaryRow).endsWith(",");   // blank last column
    }

    @Test
    void theCsv_forAnotherMerchantOrTheWholeTenant_hasNoLast4() {
        // FC-79 follow-up: the last 4 are the escrow merchant's own staff's alone.
        as("ROLE_MERCHANT_ADMIN");
        assertThat(row(csv(false, Set.of(ORDINARY)), partnerVoucher)).endsWith(",").doesNotContain("8368");
        as("ROLE_TENANT_ADMIN");
        assertThat(row(csv(false, null), partnerVoucher)).endsWith(",").doesNotContain("8368");
        // The overload without a scope gives nobody the last 4.
        as("ROLE_MERCHANT_ADMIN");
        StringWriter out = new StringWriter();
        reporting.writeVoucherCsv(out, "TENANT", TENANT, null, null, null, null, null, null, false);
        assertThat(row(out.toString().lines().toList(), partnerVoucher)).doesNotContain("8368");
    }

    @Test
    void theCsv_forReadOnlyAccess_hasNoCodeAndNoLast4() {
        as("ROLE_PRODUCT_OFFICER", ReportsPermissions.READ);
        List<String> lines = csv(true, null);

        assertThat(column(row(lines, partnerVoucher), 1)).isEmpty();
        assertThat(row(lines, partnerVoucher)).endsWith(",").doesNotContain("8368");
        assertThat(column(row(lines, ordinaryVoucher), 1)).isEmpty();
        assertThat(row(lines, ordinaryVoucher)).endsWith(",");
    }

    @Test
    void theCsv_forSuperAdmin_carriesEveryCode_andABlankLastColumn() {
        as("ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        List<String> lines = csv(false, null);

        assertThat(column(row(lines, partnerVoucher), 1)).isEqualTo("4829-1376-0512-8368");
        assertThat(row(lines, partnerVoucher)).endsWith(",");
    }

    // ------------------------------------------------------------ fraud feed

    @Test
    void fraud_aScopedEscrowAdmin_getsThePartnerCodesLast4() {
        as("ROLE_MERCHANT_ADMIN");
        Set<UUID> scope = Set.of(ESCROW);
        when(fraud.findTop100ByTenantIdAndMerchantIdInOrderByCreatedAtDesc(TENANT, scope)).thenReturn(List.of(
                attempt(PARTNER_CODE, ESCROW, FraudAttempt.Reason.INVALID_CODE)));
        owners();

        Dtos.FraudAttemptResponse row = reporting.recentFraud(TENANT, scope).get(0);
        assertThat(row.voucherCode()).isNull();
        assertThat(row.voucherCodeLast4()).isEqualTo("8368");
        assertThat(row.reason()).isEqualTo("INVALID_CODE");
    }

    @Test
    void fraud_theWholeTenant_withholdsThePartnerCode_withNoLast4_inOneLookup() {
        as("ROLE_TENANT_ADMIN");
        when(fraud.findTop100ByTenantIdOrderByCreatedAtDesc(TENANT)).thenReturn(List.of(
                attempt(PARTNER_CODE, ORDINARY, FraudAttempt.Reason.INVALID_CODE),
                attempt(ORDINARY_CODE, ESCROW, FraudAttempt.Reason.WRONG_MERCHANT)));
        owners();

        List<Dtos.FraudAttemptResponse> rows = reporting.recentFraud(TENANT, null);
        assertThat(rows).extracting(Dtos.FraudAttemptResponse::voucherCode).containsExactly(null, ORDINARY_CODE);
        assertThat(rows).extracting(Dtos.FraudAttemptResponse::voucherCodeLast4).containsOnlyNulls();
        verify(vouchers).findOwnersByCodeIn(anyCollection());
    }

    @Test
    void fraud_anotherMerchantsAdmin_getsNoLast4_ofAPartnerCodeRefusedAtItsTill() {
        // A partner voucher presented at ANOTHER merchant's till: filed under that
        // merchant, whose admin is not the partner merchant's staff.
        as("ROLE_MERCHANT_ADMIN");
        Set<UUID> scope = Set.of(ORDINARY);
        when(fraud.findTop100ByTenantIdAndMerchantIdInOrderByCreatedAtDesc(TENANT, scope)).thenReturn(List.of(
                attempt(PARTNER_CODE, ORDINARY, FraudAttempt.Reason.INVALID_CODE)));
        owners();

        Dtos.FraudAttemptResponse row = reporting.recentFraud(TENANT, scope).get(0);
        assertThat(row.voucherCode()).isNull();
        assertThat(row.voucherCodeLast4()).isNull();
    }

    @Test
    void fraud_superAdmin_seesEveryCode_andAsksNothing() {
        as("ROLE_SUPER_ADMIN");
        when(fraud.findTop100ByTenantIdOrderByCreatedAtDesc(TENANT)).thenReturn(List.of(
                attempt(PARTNER_CODE, ORDINARY, FraudAttempt.Reason.INVALID_CODE)));

        Dtos.FraudAttemptResponse row = reporting.recentFraud(TENANT, null).get(0);
        assertThat(row.voucherCode()).isEqualTo(PARTNER_CODE);
        assertThat(row.voucherCodeLast4()).isNull();
        verify(vouchers, never()).findOwnersByCodeIn(anyCollection());
    }

    // ------------------------------------------------------------ search

    @Test
    void search_aMerchantAdminsCodeSearch_neverMatchesAPartnerVoucher() {
        as("ROLE_MERCHANT_ADMIN");
        Root<Voucher> root = searchedRoot();

        verify(root).get("code");
        verify(root).get("partnerId");   // ...and partner_id IS NULL beside it
    }

    @Test
    void search_superAdminsCodeSearch_matchesEveryVoucher() {
        as("ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        Root<Voucher> root = searchedRoot();

        verify(root).get("code");
        verify(root, never()).get("partnerId");
    }

    // ------------------------------------------------------------ helpers

    private List<VoucherDetail> rows() {
        return reporting.vouchersForTenant(TENANT, null, null, null, null, VoucherReportFilters.none(),
                PageRequest.of(0, 20)).vouchers().getContent();
    }

    private List<String> csv(boolean withholdCodes, Set<UUID> last4Merchants) {
        StringWriter out = new StringWriter();
        reporting.writeVoucherCsv(out, "TENANT", TENANT, null, null, null, null, null, null, withholdCodes,
                last4Merchants);
        return out.toString().lines().toList();
    }

    private static String row(List<String> lines, Voucher v) {
        return lines.stream().filter(l -> l.startsWith(v.getId().toString())).findFirst().orElseThrow();
    }

    /** The n-th comma-separated column (no quoted commas in these fixtures). */
    private static String column(String row, int n) {
        return row.split(",", -1)[n];
    }

    private void owners() {
        when(vouchers.findOwnersByCodeIn(anyCollection())).thenReturn(List.of(
                new Object[] {PARTNER_CODE, ESCROW, PARTNER},
                new Object[] {ORDINARY_CODE, ORDINARY, null}));
    }

    @SuppressWarnings("unchecked")
    private Root<Voucher> searchedRoot() {
        reset(vouchers);
        when(vouchers.findAll(any(Specification.class), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));
        reporting.vouchersForTenant(TENANT, null, null, null, null,
                new VoucherReportFilters.Builder().q(PARTNER_CODE.substring(8)).build(), PageRequest.of(0, 20));
        ArgumentCaptor<Specification<Voucher>> spec = ArgumentCaptor.forClass(Specification.class);
        verify(vouchers).findAll(spec.capture(), any(Pageable.class));

        Root<Voucher> root = mock(Root.class);
        doReturn(mock(Path.class)).when(root).get(anyString());
        spec.getValue().toPredicate(root, mock(CriteriaQuery.class), mock(CriteriaBuilder.class));
        return root;
    }

    private static Voucher voucher(String code, UUID merchant, UUID partner) {
        Voucher v = new Voucher();
        v.setId(UUID.randomUUID());
        v.setTenantId(TENANT);
        v.setMerchantId(merchant);
        v.setPartnerId(partner);
        v.setCode(code);
        v.setStatus(Voucher.Status.ISSUED);
        v.setVoucherType(Voucher.VoucherType.SINGLE_USE);
        v.setAssigneePhone("+263771234567");
        v.setValue(new BigDecimal("20.00"));
        v.setCurrency("USD");
        v.setRemainingBalance(new BigDecimal("20.00"));
        v.setUsesRemaining(1);
        v.setIssuedAt(Instant.parse("2026-12-01T08:00:00Z"));
        return v;
    }

    private static FraudAttempt attempt(String code, UUID merchant, FraudAttempt.Reason reason) {
        FraudAttempt f = new FraudAttempt();
        f.setId(UUID.randomUUID());
        f.setTenantId(TENANT);
        f.setMerchantId(merchant);
        f.setVoucherCode(code);
        f.setReason(reason);
        f.setDetail("refused at the till");
        f.setCreatedAt(Instant.parse("2026-12-08T09:00:00Z"));
        return f;
    }

    private static void as(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "caller@test.local", null, Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }
}

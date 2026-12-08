package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.VoucherReportFilters;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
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
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Voucher codes in the reports (FC-79).
 *
 * <ul>
 *   <li>The fraud feed is filed under the merchant whose till REFUSED a code,
 *       but the code can be another merchant's live voucher (shown at the wrong
 *       till, presented by someone who is not its holder). A scoped caller now
 *       sees a row's code only when it is a voucher of one of its merchants.</li>
 *   <li>Read-only platform access ({@code loyalty-reports:read}) gets every code
 *       null, but the voucher report's search matched the code column and the
 *       rows could be sorted by it: a code came back in about a thousand
 *       requests. Now the search skips the code and {@code sort=code} is a 400.</li>
 * </ul>
 */
class VoucherCodeReportExposureTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MINE = UUID.randomUUID();
    private static final UUID SIBLING = UUID.randomUUID();
    private static final String MY_CODE = "4829137605128368";
    private static final String SIBLING_CODE = "5630219487361501";
    private static final String GUESS = "1234567890123452";

    private final VoucherRepository vouchers = mock(VoucherRepository.class);
    private final FraudAttemptRepository fraud = mock(FraudAttemptRepository.class);
    private final TenantRepository tenants = mock(TenantRepository.class);
    private final ReportingService reporting = new ReportingService(
            tenants, mock(MerchantRepository.class), mock(LoyaltyUserRepository.class),
            mock(LoyaltyTransactionRepository.class), vouchers, mock(InvoiceRepository.class), fraud,
            mock(CampaignRepository.class), mock(MerchantService.class), mock(UserService.class),
            mock(ShopService.class), mock(ShopRepository.class), mock(VoucherTemplateRepository.class),
            mock(VoucherRedemptionRepository.class), mock(LoyaltyRuleRepository.class));

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------ fraud feed

    @Test
    void aScopedCaller_seesAFraudRowsCode_onlyWhenItIsAVoucherOfItsOwnMerchant() {
        as("ROLE_SHOP_ADMIN");
        Set<UUID> scope = Set.of(MINE);
        when(fraud.findTop100ByTenantIdAndMerchantIdInOrderByCreatedAtDesc(TENANT, scope)).thenReturn(List.of(
                attempt(MY_CODE, FraudAttempt.Reason.NOT_ASSIGNEE),
                // The sibling's live voucher, shown at MY till: filed under me.
                attempt(SIBLING_CODE, FraudAttempt.Reason.WRONG_MERCHANT),
                // A typed code that is no voucher at all: nothing says whose it is.
                attempt(GUESS, FraudAttempt.Reason.INVALID_CODE),
                attempt(null, FraudAttempt.Reason.BLOCKED_DEVICE)));
        when(vouchers.findOwnersByCodeIn(anyCollection())).thenReturn(List.of(
                new Object[] {MY_CODE, MINE, null},
                new Object[] {SIBLING_CODE, SIBLING, null}));

        List<Dtos.FraudAttemptResponse> rows = reporting.recentFraud(TENANT, scope);

        assertThat(rows).extracting(Dtos.FraudAttemptResponse::voucherCode)
                .containsExactly(MY_CODE, null, null, null);
        assertThat(rows).extracting(Dtos.FraudAttemptResponse::reason)
                .containsExactly("NOT_ASSIGNEE", "WRONG_MERCHANT", "INVALID_CODE", "BLOCKED_DEVICE");
        assertThat(rows).allSatisfy(r -> assertThat(r.merchantId()).isEqualTo(MINE));
    }

    @Test
    void theFraudCodes_areResolvedInOneQuery_andAPageWithoutCodesAsksNothing() {
        as("ROLE_SHOP_ADMIN");
        Set<UUID> scope = Set.of(MINE);
        when(fraud.findTop100ByTenantIdAndMerchantIdInOrderByCreatedAtDesc(TENANT, scope)).thenReturn(List.of(
                attempt(MY_CODE, FraudAttempt.Reason.EXPIRED), attempt(MY_CODE, FraudAttempt.Reason.EXPIRED)));
        when(vouchers.findOwnersByCodeIn(anyCollection())).thenReturn(List.<Object[]>of(new Object[] {MY_CODE, MINE, null}));

        reporting.recentFraud(TENANT, scope);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<String>> asked = ArgumentCaptor.forClass(Collection.class);
        verify(vouchers).findOwnersByCodeIn(asked.capture());
        assertThat(asked.getValue()).containsExactly(MY_CODE);

        when(fraud.findTop100ByTenantIdAndMerchantIdInOrderByCreatedAtDesc(TENANT, scope))
                .thenReturn(List.of(attempt(null, FraudAttempt.Reason.BLOCKED_DEVICE)));
        reporting.recentFraud(TENANT, scope);
        verify(vouchers).findOwnersByCodeIn(anyCollection());   // still the one call above
    }

    @Test
    void superAdmin_keepsEveryFraudCode_asBefore_andAsksNothing() {
        as("ROLE_SUPER_ADMIN");
        when(fraud.findTop100ByTenantIdOrderByCreatedAtDesc(TENANT)).thenReturn(List.of(
                attempt(SIBLING_CODE, FraudAttempt.Reason.WRONG_MERCHANT)));

        assertThat(reporting.recentFraud(TENANT, null))
                .extracting(Dtos.FraudAttemptResponse::voucherCode).containsExactly(SIBLING_CODE);
        verify(vouchers, never()).findOwnersByCodeIn(anyCollection());
    }

    // ------------------------------------------------------------ voucher report search and sort

    @Test
    void readOnlyAccess_searchNeverMatchesTheCodeColumn() {
        asReader();
        Root<Voucher> root = searchedRoot(filtersQ(MY_CODE));

        verify(root, never()).get("code");
        verify(root).get("assigneeName");   // the rest of the search still runs
    }

    @Test
    void aMerchantAdmin_searchStillMatchesItsOwnCodes() {
        as("ROLE_MERCHANT_ADMIN");
        Root<Voucher> root = searchedRoot(filtersQ(MY_CODE));

        verify(root).get("code");
    }

    @Test
    void superAdmin_searchStillMatchesCodes_althoughItsTokenCarriesThePermission() {
        as("ROLE_SUPER_ADMIN", ReportsPermissions.READ);
        Root<Voucher> root = searchedRoot(filtersQ(MY_CODE));

        verify(root).get("code");
    }

    @Test
    void readOnlyAccess_sortByCode_isRefusedBeforeAnythingIsRead() {
        asReader();
        for (Sort sort : List.of(Sort.by("code"), Sort.by(Sort.Direction.DESC, "issuedAt").and(Sort.by("CODE")))) {
            assertThatThrownBy(() -> reporting.vouchersForTenant(TENANT, null, null, null, null,
                    VoucherReportFilters.none(), PageRequest.of(0, 20, sort)))
                    .isInstanceOfSatisfying(LoyaltyDataException.class, e -> {
                        assertThat(e.getStatus().value()).isEqualTo(400);
                        assertThat(e.getCode()).isEqualTo("400 BAD_REQUEST");
                        assertThat(e.getMessage()).isEqualTo("Validation failed");
                        assertThat(e.getData()).isEqualTo(Map.of("sort", ReportsPermissions.CODE_SORT_REFUSED));
                    });
        }
        verify(vouchers, never()).findAll(any(Specification.class), any(Pageable.class));
        verify(vouchers, never()).reportSummaryByStatus(any(), any(), any(), any(), any(), any());
    }

    @Test
    void readOnlyAccess_mayStillSortByAnythingElse_andAnAdminMaySortByCode() {
        stubEmptyReport();
        asReader();
        reporting.vouchersForTenant(TENANT, null, null, null, null, VoucherReportFilters.none(),
                PageRequest.of(0, 20, Sort.by("value")));

        as("ROLE_MERCHANT_ADMIN");
        reporting.vouchersForTenant(TENANT, Set.of(MINE), null, null, null, VoucherReportFilters.none(),
                PageRequest.of(0, 20, Sort.by("code")));

        verify(vouchers, org.mockito.Mockito.times(2)).findAll(any(Specification.class), any(Pageable.class));
    }

    // ------------------------------------------------------------ helpers

    /** Runs a filtered tenant report and builds its row predicate over a mock root. */
    @SuppressWarnings("unchecked")
    private Root<Voucher> searchedRoot(VoucherReportFilters filters) {
        stubEmptyReport();
        reporting.vouchersForTenant(TENANT, null, null, null, null, filters, PageRequest.of(0, 20));
        ArgumentCaptor<Specification<Voucher>> spec = ArgumentCaptor.forClass(Specification.class);
        verify(vouchers).findAll(spec.capture(), any(Pageable.class));

        Root<Voucher> root = mock(Root.class);
        doReturn(mock(Path.class)).when(root).get(anyString());
        spec.getValue().toPredicate(root, mock(CriteriaQuery.class), mock(CriteriaBuilder.class));
        return root;
    }

    @SuppressWarnings("unchecked")
    private void stubEmptyReport() {
        when(vouchers.findAll(any(Specification.class), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));
    }

    private static VoucherReportFilters filtersQ(String q) {
        return new VoucherReportFilters.Builder().q(q).build();
    }

    private static FraudAttempt attempt(String code, FraudAttempt.Reason reason) {
        FraudAttempt f = new FraudAttempt();
        f.setId(UUID.randomUUID());
        f.setTenantId(TENANT);
        f.setMerchantId(MINE);
        f.setVoucherCode(code);
        f.setReason(reason);
        f.setDetail("refused at the till");
        f.setCreatedAt(Instant.parse("2026-12-08T09:00:00Z"));
        return f;
    }

    private static void asReader() {
        as("ROLE_PRODUCT_OFFICER", ReportsPermissions.READ);
    }

    private static void as(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "caller@test.local", null, Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.VoucherListDtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherList;
import com.innbucks.loyaltyservice.entity.VoucherListRow;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.VoucherListRepository;
import com.innbucks.loyaltyservice.repository.VoucherListRowRepository;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.util.MsisdnValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The order and the all-or-nothing rule of a voucher-list upload (V73, FC-64):
 * authority first, the reference and its replay next, the money terms, every
 * line, and only then holders, vouchers and queued lines.
 */
class VoucherListServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final String CSV = "phone,amount,name\n0771234567,25,Tendai Moyo\n0772345678,20.50,\n";

    private VoucherListRepository lists;
    private VoucherListRowRepository rows;
    private VoucherService voucherService;
    private UserService userService;
    private MerchantAuthz merchantAuthz;
    private VoucherListService service;
    private Merchant merchant;
    private final List<VoucherListRow> savedRows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        lists = mock(VoucherListRepository.class);
        rows = mock(VoucherListRowRepository.class);
        voucherService = mock(VoucherService.class);
        userService = mock(UserService.class);
        merchantAuthz = mock(MerchantAuthz.class);
        service = new VoucherListService(lists, rows, voucherService, userService, merchantAuthz, 0);

        merchant = new Merchant();
        merchant.setId(MERCHANT);
        merchant.setTenantId(TENANT);
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT)).thenReturn(merchant);
        when(lists.findByTenantIdAndMerchantIdAndReference(any(), any(), anyString())).thenReturn(Optional.empty());
        when(userService.normalizePhone(anyString())).thenAnswer(inv -> MsisdnValidator
                .normalizeToE164(inv.getArgument(0), "ZW")
                .orElseThrow(() -> LoyaltyException.badRequest("BAD_PHONE", "Invalid phone number")));
        when(userService.isLocalMobile(anyString()))
                .thenAnswer(inv -> MsisdnValidator.isLocalMobile(inv.getArgument(0), "ZW"));
        when(voucherService.prepareListTerms(eq(TENANT), eq(merchant), any())).thenReturn(
                new VoucherService.ListTerms("USD", a -> null, null, null, List.of()));
        when(userService.findOrCreatePendingAll(eq(TENANT), any(), eq(MERCHANT))).thenAnswer(inv -> {
            Map<String, LoyaltyUser> m = new HashMap<>();
            for (String phone : inv.<Collection<String>>getArgument(1)) {
                LoyaltyUser u = new LoyaltyUser();
                u.setId(UUID.randomUUID());
                u.setPhoneNumber(phone);
                m.put(phone, u);
            }
            return m;
        });
        when(voucherService.issueForList(eq(TENANT), eq(merchant), any(), any(), any(), any())).thenAnswer(inv -> {
            List<Voucher> out = new ArrayList<>();
            for (VoucherService.ListRecipient r : inv.<List<VoucherService.ListRecipient>>getArgument(5)) {
                Voucher v = new Voucher();
                v.setId(UUID.randomUUID());
                v.setAssigneePhone(r.phone());
                v.setAssigneeName(r.name());
                v.setSenderName(inv.getArgument(3));
                out.add(v);
            }
            return out;
        });
        when(lists.save(any(VoucherList.class))).thenAnswer(inv -> {
            VoucherList l = inv.getArgument(0);
            l.setId(UUID.randomUUID());
            return l;
        });
        when(rows.save(any(VoucherListRow.class))).thenAnswer(inv -> {
            savedRows.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
    }

    private static VoucherListDtos.ListTermsRequest terms(String reference) {
        return new VoucherListDtos.ListTermsRequest(MERCHANT, reference, null, "Head Office", null);
    }

    /** How many times any upload was read: the file is read only after authz, replay and terms. */
    private final java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();

    private VoucherListService.Upload bytes(String csv) {
        return () -> {
            reads.incrementAndGet();
            return csv.getBytes(StandardCharsets.UTF_8);
        };
    }

    private void nothingWasIssued() {
        verify(userService, never()).findOrCreatePendingAll(any(), any(), any());
        verify(voucherService, never()).issueForList(any(), any(), any(), any(), any(), any());
        verify(lists, never()).save(any());
        verify(rows, never()).save(any());
    }

    @Test
    void aListIsIssuedInLineOrder_andEveryLineIsQueued() {
        VoucherListService.Created created = service.create(TENANT, terms("bonus-dec"), bytes(CSV));

        assertThat(created.replayed()).isFalse();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<VoucherService.ListRecipient>> recipients = ArgumentCaptor.forClass(List.class);
        verify(voucherService).issueForList(eq(TENANT), eq(merchant), any(), eq("Head Office"), eq(null),
                recipients.capture());
        assertThat(recipients.getValue()).extracting(VoucherService.ListRecipient::phone,
                        VoucherService.ListRecipient::name)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("+263771234567", "Tendai Moyo"),
                        org.assertj.core.groups.Tuple.tuple("+263772345678", null));
        assertThat(recipients.getValue()).allMatch(r -> r.assignedUserId() != null);

        assertThat(savedRows).hasSize(2);
        assertThat(savedRows).allSatisfy(r -> {
            assertThat(r.getStatus()).isEqualTo(VoucherListRow.Status.QUEUED);
            assertThat(r.getNextAttemptAt()).isNotNull();
            assertThat(r.getVoucherId()).isNotNull();
            assertThat(r.getAttempts()).isZero();
        });
        assertThat(savedRows).extracting(VoucherListRow::getLineNumber).containsExactly(2, 3);

        VoucherListDtos.VoucherListResponse list = created.list();
        assertThat(list.rowCount()).isEqualTo(2);
        assertThat(list.totalValue()).isEqualByComparingTo("45.50");
        assertThat(list.counts()).isEqualTo(new VoucherListDtos.Counts(2, 0, 0));
        assertThat(list.reference()).isEqualTo("bonus-dec");
    }

    @Test
    void theAuthorityIsCheckedFirst_beforeTheReferenceIsEvenRead() {
        when(merchantAuthz.requireCallerAdministersMerchant(TENANT, MERCHANT))
                .thenThrow(LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "You can only act on merchants you administer."));
        assertThatThrownBy(() -> service.create(TENANT, terms("bonus-dec"), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "NOT_MERCHANT_OWNER");
        verifyNoInteractions(lists);
        nothingWasIssued();
        assertThat(reads).as("an unauthorised caller's file is never read").hasValue(0);
    }

    @Test
    void anEscrowMerchant_isRefusedLikeIssue() {
        merchant.setEscrowMode(true);
        assertThatThrownBy(() -> service.create(TENANT, terms("bonus-dec"), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", VoucherService.ESCROW_MERCHANT);
        nothingWasIssued();
    }

    @Test
    void theReferenceIsRequired_andBounded() {
        assertThatThrownBy(() -> service.create(TENANT, terms("  "), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "LIST_REFERENCE_REQUIRED");
        assertThatThrownBy(() -> service.create(TENANT, terms(null), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "LIST_REFERENCE_REQUIRED");
        assertThatThrownBy(() -> service.create(TENANT, terms("x".repeat(101)), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "LIST_REFERENCE_INVALID");
        assertThatThrownBy(() -> service.create(TENANT, terms("two\nlines"), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "LIST_REFERENCE_INVALID");
        nothingWasIssued();
        verify(lists, never()).lockReference(any(), any(), any());
    }

    @Test
    void aRepeatedReference_returnsTheFirstList_andIssuesNothing_whateverTheFileHolds() {
        VoucherList first = new VoucherList();
        first.setId(UUID.randomUUID());
        first.setTenantId(TENANT);
        first.setMerchantId(MERCHANT);
        first.setReference("bonus-dec");
        first.setCurrency("USD");
        first.setRowCount(1);
        first.setTotalValue(new BigDecimal("25.0000"));
        VoucherListRow row = new VoucherListRow();
        row.setLineNumber(2);
        row.setPhone("+263771234567");
        row.setAmount(new BigDecimal("25.0000"));
        row.setVoucherId(UUID.randomUUID());
        row.setStatus(VoucherListRow.Status.SENT);
        row.setChannel(VoucherListRow.Channel.WHATSAPP);
        row.setSentAt(Instant.now());
        when(lists.findByTenantIdAndMerchantIdAndReference(TENANT, MERCHANT, "bonus-dec"))
                .thenReturn(Optional.of(first));
        when(rows.findByListIdOrderByLineNumberAsc(first.getId())).thenReturn(List.of(row));

        // a different file, and even none at all: the reference decides
        for (VoucherListService.Upload file : java.util.Arrays.asList(bytes("phone,amount\n0779999999,999\n"), null)) {
            VoucherListService.Created again = service.create(TENANT, terms(" bonus-dec "), file);
            assertThat(again.replayed()).isTrue();
            assertThat(again.list().id()).isEqualTo(first.getId());
            assertThat(again.list().replayed()).isTrue();
            assertThat(again.list().counts()).isEqualTo(new VoucherListDtos.Counts(0, 1, 0));
        }
        verify(voucherService, never()).prepareListTerms(any(), any(), any());
        nothingWasIssued();
        assertThat(reads).as("a replay never reads the file").hasValue(0);

        var order = inOrder(lists);
        order.verify(lists).lockReference(TENANT.toString(), MERCHANT.toString(), "bonus-dec");
        order.verify(lists).findByTenantIdAndMerchantIdAndReference(TENANT, MERCHANT, "bonus-dec");
    }

    @Test
    void anUnsupportedCurrency_isRefusedBeforeTheFileIsRead() {
        when(voucherService.prepareListTerms(eq(TENANT), eq(merchant), any()))
                .thenThrow(LoyaltyException.badRequest("UNSUPPORTED_CURRENCY", "Currency GBP is not supported"));
        // no file at all: the currency answers first
        assertThatThrownBy(() -> service.create(TENANT, terms("bonus-dec"), null))
                .hasFieldOrPropertyWithValue("code", "UNSUPPORTED_CURRENCY");
        assertThatThrownBy(() -> service.create(TENANT, terms("bonus-dec"), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "UNSUPPORTED_CURRENCY");
        assertThat(reads).hasValue(0);
        nothingWasIssued();
    }

    @Test
    void oneBadLine_issuesNothingAtAll() {
        String csv = CSV + "0779,5,\n";
        assertThatThrownBy(() -> service.create(TENANT, terms("bonus-dec"), bytes(csv)))
                .isInstanceOf(LoyaltyDataException.class)
                .hasFieldOrPropertyWithValue("code", "LIST_INVALID");
        nothingWasIssued();
    }

    @Test
    void theRowCap_isTheConfiguredOne() {
        VoucherListService capped = new VoucherListService(lists, rows, voucherService, userService, merchantAuthz, 1);
        assertThatThrownBy(() -> capped.create(TENANT, terms("bonus-dec"), bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "LIST_TOO_MANY_ROWS");
        nothingWasIssued();
    }

    @Test
    void theCapDefaultsTo200_andNeverExceeds1000() {
        assertThat(VoucherListService.effectiveMaxRows(0)).isEqualTo(200);
        assertThat(VoucherListService.effectiveMaxRows(-5)).isEqualTo(200);
        assertThat(VoucherListService.effectiveMaxRows(350)).isEqualTo(350);
        assertThat(VoucherListService.effectiveMaxRows(1000)).isEqualTo(1000);
        assertThat(VoucherListService.effectiveMaxRows(5000)).isEqualTo(1000);
        assertThat(service.maxRows()).isEqualTo(200);
    }

    @Test
    void aSenderNameOverTheLimit_isRefused() {
        // FC-82: the cap is the partner API's name rule, 40 characters.
        VoucherListDtos.ListTermsRequest req = new VoucherListDtos.ListTermsRequest(
                MERCHANT, "bonus-dec", null, "x".repeat(41), null);
        assertThatThrownBy(() -> service.create(TENANT, req, bytes(CSV)))
                .hasFieldOrPropertyWithValue("code", "LIST_SENDER_NAME_TOO_LONG")
                .hasMessage("The sender name can be at most 40 characters.");
        nothingWasIssued();
    }

    @Test
    void aSenderNameWithALink_isRefused_asValidationFailedOnTheField() {
        VoucherListDtos.ListTermsRequest req = new VoucherListDtos.ListTermsRequest(
                MERCHANT, "bonus-dec", null, "Claim at www.innbucks-prize.com", null);
        assertThatThrownBy(() -> service.create(TENANT, req, bytes(CSV)))
                .isInstanceOfSatisfying(com.innbucks.loyaltyservice.exception.LoyaltyDataException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo("400 BAD_REQUEST");
                    assertThat(ex.getMessage()).isEqualTo("Validation failed");
                    assertThat(ex.getData()).isEqualTo(
                            java.util.Map.of("senderName", "can't contain a link or a web address"));
                });
        nothingWasIssued();
    }

    @Test
    void aSenderPhoneThatCannotBeStored_isRefused_beforeTheTermsOrTheFile() {
        for (String bad : List.of("0".repeat(33), "0771\n234567", "0771234567\u202E")) {
            VoucherListDtos.ListTermsRequest req = new VoucherListDtos.ListTermsRequest(
                    MERCHANT, "bonus-dec", null, null, bad);
            assertThatThrownBy(() -> service.create(TENANT, req, bytes(CSV)))
                    .hasFieldOrPropertyWithValue("code", "LIST_SENDER_PHONE_INVALID")
                    .hasMessage("The sender phone must be at most 32 characters, on one line.");
        }
        verify(voucherService, never()).prepareListTerms(any(), any(), any());
        assertThat(reads).hasValue(0);
        nothingWasIssued();
    }

    @Test
    void aSenderPhone_isStrippedAndHandedOn_evenWhenItIsNotAValidNumber() {
        VoucherListDtos.ListTermsRequest req = new VoucherListDtos.ListTermsRequest(
                MERCHANT, "bonus-dec", null, null, "  " + "1".repeat(32) + " ");
        service.create(TENANT, req, bytes(CSV));
        verify(voucherService).issueForList(eq(TENANT), eq(merchant), any(), eq(null), eq("1".repeat(32)), any());
    }

    @Test
    void anUnreadableUpload_isRefusedAsUnreadable() {
        VoucherListService.Upload broken = () -> {
            throw new java.io.IOException("connection reset");
        };
        assertThatThrownBy(() -> service.create(TENANT, terms("bonus-dec"), broken))
                .hasFieldOrPropertyWithValue("code", "LIST_FILE_UNREADABLE");
        nothingWasIssued();
    }

    @Test
    void resend_queuesOnlyThroughTheRepository_andReportsTheCount() {
        VoucherList l = new VoucherList();
        l.setId(UUID.randomUUID());
        l.setTenantId(TENANT);
        l.setMerchantId(MERCHANT);
        l.setReference("bonus-dec");
        l.setCurrency("USD");
        l.setRowCount(2);
        l.setTotalValue(BigDecimal.TEN);
        when(lists.findById(l.getId())).thenReturn(Optional.of(l));
        when(rows.requeueFailedDeliveries(eq(l.getId()), any())).thenReturn(1);

        VoucherListDtos.ResendResponse out = service.resend(TENANT, l.getId());
        assertThat(out.requeued()).isEqualTo(1);
        verify(merchantAuthz).requireCallerAdministersMerchant(TENANT, MERCHANT);
        verify(rows, times(1)).requeueFailedDeliveries(eq(l.getId()), any());
    }

    @Test
    void anotherTenantsList_isNotFound() {
        VoucherList l = new VoucherList();
        l.setId(UUID.randomUUID());
        l.setTenantId(UUID.randomUUID());
        l.setMerchantId(MERCHANT);
        when(lists.findById(l.getId())).thenReturn(Optional.of(l));
        assertThatThrownBy(() -> service.get(TENANT, l.getId()))
                .hasFieldOrPropertyWithValue("code", "404 NOT_FOUND")
                .hasMessage("voucher list not found");
        assertThatThrownBy(() -> service.resend(TENANT, l.getId()))
                .hasFieldOrPropertyWithValue("code", "404 NOT_FOUND");
        verify(rows, never()).requeueFailedDeliveries(any(), any());
    }

    @Test
    void onlyAFailedDelivery_isMarkedResendable() {
        VoucherList l = new VoucherList();
        l.setTotalValue(BigDecimal.ONE);
        VoucherListRow delivery = failed(VoucherListRow.DELIVERY_FAILED);
        VoucherListRow moved = failed(VoucherListRow.VOUCHER_MOVED);
        VoucherListDtos.VoucherListResponse out = VoucherListService.toResponse(l, List.of(delivery, moved), false);
        assertThat(out.rows()).extracting(VoucherListDtos.Row::resendable).containsExactly(true, false);
        assertThat(out.counts()).isEqualTo(new VoucherListDtos.Counts(0, 0, 2));
    }

    private static VoucherListRow failed(String code) {
        VoucherListRow r = new VoucherListRow();
        r.setStatus(VoucherListRow.Status.FAILED);
        r.setFailureCode(code);
        r.setAmount(BigDecimal.ONE);
        return r;
    }
}

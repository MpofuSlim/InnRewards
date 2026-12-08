package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.dto.VoucherListDtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherListRow;
import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import com.innbucks.loyaltyservice.integration.NotificationDeliveryException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.integration.SmsNotificationClient;
import com.innbucks.loyaltyservice.integration.WhatsAppNotificationClient;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.TenantRepository;
import com.innbucks.loyaltyservice.repository.VoucherListRowRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.scheduler.VoucherListDeliveryJob;
import com.innbucks.loyaltyservice.service.VoucherListService;
import com.innbucks.loyaltyservice.testsupport.PostgresIntegrationTestBase;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

/**
 * Voucher lists (V73, FC-64) against REAL Postgres: the issue, the queue, the
 * per-line status and the resend, through the real services, repositories,
 * constraints and the sender, with only the WhatsApp and SMS clients standing
 * in. The test drives the sender itself (its tick is off in tests).
 *
 * <p><b>Only {@code UserServiceClient} is a {@code @MockitoBean}, exactly as in
 * {@code BulkVoucherIssueIT} and the other Postgres ITs, so this class shares
 * their cached application context.</b> Every distinct mock set is a context of
 * its own, with its own connection pool, and one more took CI's Postgres past
 * {@code max_connections}. The WhatsApp and SMS clients are therefore plain
 * mocks behind a {@link NotificationGateway} and a {@link VoucherListDeliveryJob}
 * built here, over the real repositories and transaction manager.
 */
class VoucherListPostgresIT extends PostgresIntegrationTestBase {

    @Autowired TenantRepository tenants;
    @Autowired MerchantRepository merchants;
    @Autowired VoucherRepository vouchers;
    @Autowired LoyaltyUserRepository users;
    @Autowired VoucherListRowRepository rows;
    @Autowired VoucherListService lists;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory emf;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @MockitoBean UserServiceClient userServiceClient;

    private final WhatsAppNotificationClient whatsApp = org.mockito.Mockito.mock(WhatsAppNotificationClient.class);
    private final SmsNotificationClient sms = org.mockito.Mockito.mock(SmsNotificationClient.class);
    private VoucherListDeliveryJob job;

    private UUID tenantId;
    private UUID merchantId;

    @BeforeEach
    void seed() {
        reset(whatsApp, sms);
        // The cell's defaults: 5 attempts, 1 min doubling to 30 min, a 5 min lease.
        job = new VoucherListDeliveryJob(rows, vouchers, new NotificationGateway(sms, whatsApp, merchants),
                transactionManager, new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), true, 20, 5,
                java.time.Duration.ofMinutes(1), java.time.Duration.ofMinutes(30), java.time.Duration.ofMinutes(5),
                java.time.Duration.ofMinutes(2));
        // Lines left due by another test would be picked up by this test's sends.
        jdbc.update("UPDATE voucher_list_rows SET status = 'FAILED', failure_code = 'VOUCHER_NOT_LIVE', "
                + "next_attempt_at = NULL WHERE status = 'QUEUED'");
        Tenant t = new Tenant();
        t.setCode("vl-" + UUID.randomUUID().toString().substring(0, 8));
        t.setName("Voucher Lists");
        tenantId = tenants.save(t).getId();
        Merchant m = new Merchant();
        m.setTenantId(tenantId);
        m.setName("Pizza Inn");
        m.setCurrency("USD");
        merchantId = merchants.save(m).getId();
    }

    private VoucherListService.Created upload(String reference, String csv) {
        return lists.create(tenantId, new VoucherListDtos.ListTermsRequest(merchantId, reference, null,
                "Head Office", null), () -> csv.getBytes(StandardCharsets.UTF_8));
    }

    private Map<Integer, VoucherListDtos.Row> byLine(UUID listId) {
        return lists.get(tenantId, listId).rows().stream()
                .collect(Collectors.toMap(VoucherListDtos.Row::line, Function.identity()));
    }

    /** Makes every queued line of this list due now, standing in for the wait between retries. */
    private void makeDue(UUID listId) {
        jdbc.update("UPDATE voucher_list_rows SET next_attempt_at = now() - interval '1 second' "
                + "WHERE list_id = ? AND status = 'QUEUED'", listId);
    }

    @Test
    void aListIsIssued_oneVoucherPerPerson_queued_thenSent_andFollowedLineByLine() {
        VoucherListService.Created created = upload("bonus-dec", """
                phone,amount,name
                0771234567,25,Tendai Moyo
                0772345678,20.50,Rudo Chikwanha
                0773456789,5,
                """);
        VoucherListDtos.VoucherListResponse list = created.list();
        assertThat(created.replayed()).isFalse();
        assertThat(list.counts()).isEqualTo(new VoucherListDtos.Counts(3, 0, 0));
        assertThat(list.totalValue()).isEqualByComparingTo("50.50");

        // One voucher per line, to that person, with /issue's terms, and NOT bulk stock.
        for (VoucherListDtos.Row row : list.rows()) {
            Voucher v = vouchers.findById(row.voucherId()).orElseThrow();
            assertThat(v.getAssigneePhone()).isEqualTo(row.phone());
            assertThat(v.getValue()).isEqualByComparingTo(row.amount());
            assertThat(v.getBaseValue()).isEqualByComparingTo(row.amount());
            assertThat(v.getRemainingBalance()).isEqualByComparingTo(row.amount());
            assertThat(v.getCurrency()).isEqualTo("USD");
            assertThat(v.getStatus()).isEqualTo(Voucher.Status.ISSUED);
            assertThat(v.getVoucherType()).isEqualTo(Voucher.VoucherType.SINGLE_USE);
            assertThat(v.getBatchId()).as("a list voucher is not /issue-bulk stock").isNull();
            assertThat(v.getSignature()).isNotBlank();
            assertThat(v.getExpiresAt()).isNotNull();
            assertThat(v.getSenderName()).isEqualTo("Head Office");
            assertThat(v.getAssignedUserId()).isNotNull();
            assertThat(v.getDeliveredAt()).as("stamped at the first send attempt, not at issue").isNull();
            assertThat(users.findById(v.getAssignedUserId()).orElseThrow().getPhoneNumber()).isEqualTo(row.phone());
        }
        assertThat(vouchers.findById(byLine(list.id()).get(2).voucherId()).orElseThrow().getAssigneeName())
                .isEqualTo("Tendai Moyo");

        // Line 2 by WhatsApp; line 3 WhatsApp fails, SMS takes it; line 4 both fail.
        doThrow(new NotificationDeliveryException("WhatsApp gateway rejected the message: HTTP 429"))
                .when(whatsApp).sendCustomNotification(eq("+263772345678"), anyString());
        doThrow(new NotificationDeliveryException("WhatsApp gateway rejected the message: HTTP 429"))
                .when(whatsApp).sendCustomNotification(eq("+263773456789"), anyString());
        doThrow(new NotificationDeliveryException("Notification API rejected SMS: HTTP 503"))
                .when(sms).sendSms(eq("+263773456789"), anyString(), anyString());

        assertThat(job.sendDue()).isEqualTo(3);

        Map<Integer, VoucherListDtos.Row> lines = byLine(list.id());
        assertThat(lines.get(2).status()).isEqualTo("SENT");
        assertThat(lines.get(2).channel()).isEqualTo("WHATSAPP");
        assertThat(lines.get(3).status()).isEqualTo("SENT");
        assertThat(lines.get(3).channel()).isEqualTo("SMS");
        assertThat(lines.get(4).status()).isEqualTo("QUEUED");
        assertThat(lines.get(4).attempts()).isEqualTo(1);
        assertThat(lines.get(4).failureReason()).contains("HTTP 503");
        assertThat(lines.get(4).nextAttemptAt()).isAfter(java.time.Instant.now());

        // The message carries the code the holder needs; it is sent, never stored on the line.
        String code = vouchers.findById(lines.get(2).voucherId()).orElseThrow().getCode();
        verify(whatsApp).sendCustomNotification(eq("+263771234567"), contains(code.substring(12)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM voucher_list_rows WHERE list_id = ? "
                + "AND (failure_reason LIKE '%' || ? || '%')", Integer.class, list.id(), code)).isZero();
        assertThat(vouchers.findById(lines.get(2).voucherId()).orElseThrow().getDeliveredAt()).isNotNull();

        // Not due yet: nothing is retried early.
        assertThat(job.sendDue()).isZero();

        // Retried until max-attempts (5), then FAILED and resendable.
        for (int attempt = 2; attempt <= 5; attempt++) {
            makeDue(list.id());
            assertThat(job.sendDue()).isEqualTo(1);
        }
        VoucherListDtos.Row failed = byLine(list.id()).get(4);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.failureCode()).isEqualTo(VoucherListRow.DELIVERY_FAILED);
        assertThat(failed.attempts()).isEqualTo(5);
        assertThat(failed.resendable()).isTrue();
        assertThat(lists.get(tenantId, list.id()).counts()).isEqualTo(new VoucherListDtos.Counts(0, 2, 1));
        makeDue(list.id());
        assertThat(job.sendDue()).as("a FAILED line is never retried on its own").isZero();

        // Resend: only the failed delivery goes back, with fresh attempts, and is sent.
        reset(whatsApp, sms);
        VoucherListDtos.ResendResponse resent = lists.resend(tenantId, list.id());
        assertThat(resent.requeued()).isEqualTo(1);
        assertThat(resent.list().counts()).isEqualTo(new VoucherListDtos.Counts(1, 2, 0));
        assertThat(lists.resend(tenantId, list.id()).requeued()).as("nothing left to resend").isZero();
        assertThat(job.sendDue()).isEqualTo(1);
        VoucherListDtos.Row again = byLine(list.id()).get(4);
        assertThat(again.status()).isEqualTo("SENT");
        assertThat(again.channel()).isEqualTo("WHATSAPP");
        assertThat(again.attempts()).isEqualTo(1);
        verify(whatsApp, never()).sendCustomNotification(eq("+263771234567"), anyString());
    }

    @Test
    void theSameReferenceAgain_returnsTheFirstList_andIssuesNothing() {
        VoucherListService.Created first = upload("bonus-ref", "phone,amount\n0771234567,10\n");
        long before = vouchers.count();

        VoucherListService.Created again = upload("bonus-ref", "phone,amount\n0779876543,999\n0778765432,1\n");

        assertThat(again.replayed()).isTrue();
        assertThat(again.list().id()).isEqualTo(first.list().id());
        assertThat(again.list().rowCount()).isEqualTo(1);
        assertThat(vouchers.count()).isEqualTo(before);
    }

    @Test
    void oneBadLine_issuesNothing_noVoucherNoHolderNoList() {
        long vouchersBefore = vouchers.count();
        long usersBefore = users.count();
        assertThatThrownBy(() -> upload("bad-list", """
                phone,amount
                0771234567,10
                0772345678,0
                0771234567,5
                """))
                .isInstanceOf(LoyaltyDataException.class)
                .hasFieldOrPropertyWithValue("code", "LIST_INVALID");
        assertThat(vouchers.count()).isEqualTo(vouchersBefore);
        assertThat(users.count()).isEqualTo(usersBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM voucher_lists WHERE reference = 'bad-list' "
                + "AND tenant_id = ?", Integer.class, tenantId)).isZero();
        // The reference is still free: the corrected list goes through under it.
        assertThat(upload("bad-list", "phone,amount\n0771234567,10\n").replayed()).isFalse();
    }

    @Test
    void aVoucherTransferredBeforeItsMessage_isNotSentToTheOldHolder() {
        VoucherListService.Created created = upload("moved", "phone,amount\n0771234567,10\n");
        UUID voucherId = created.list().rows().get(0).voucherId();
        jdbc.update("UPDATE vouchers SET assignee_phone = '+263779999999' WHERE id = ?", voucherId);

        assertThat(job.sendDue()).isZero();

        VoucherListDtos.Row row = byLine(created.list().id()).get(2);
        assertThat(row.status()).isEqualTo("FAILED");
        assertThat(row.failureCode()).isEqualTo(VoucherListRow.VOUCHER_MOVED);
        assertThat(row.resendable()).isFalse();
        verify(whatsApp, never()).sendCustomNotification(anyString(), anyString());
        assertThat(lists.resend(tenantId, created.list().id()).requeued()).isZero();
    }

    @Test
    void theIssueLookups_doNotGrowWithTheList() {
        // Issue to every phone once, so their holders exist; then compare a list of
        // 5 with a list of 40 to the same people: no query per line.
        StringBuilder all = new StringBuilder("phone,amount\n");
        for (int i = 0; i < 40; i++) {
            all.append(String.format("07712%05d,1%n", i));
        }
        upload("warm", all.toString());

        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            String five = all.toString().lines().limit(6).collect(Collectors.joining("\n"));
            upload("five", five);
            long small = stats.getQueryExecutionCount();
            stats.clear();
            upload("forty", all.toString());
            long large = stats.getQueryExecutionCount();
            assertThat(large).as("queries for 40 lines vs 5").isEqualTo(small);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    @Test
    void theRowStateIsPinnedByTheDatabase() {
        VoucherListService.Created created = upload("checks", "phone,amount\n0771234567,10\n");
        UUID listId = created.list().id();
        assertThatThrownBy(() -> jdbc.update("UPDATE voucher_list_rows SET status = 'SENT' WHERE list_id = ?", listId))
                .as("SENT needs sent_at").isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE voucher_list_rows SET status = 'DELIVERED' WHERE list_id = ?", listId))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        List<String> phones = rows.findByListIdOrderByLineNumberAsc(listId).stream()
                .map(VoucherListRow::getPhone).toList();
        assertThat(phones).containsExactly("+263771234567");
    }
}

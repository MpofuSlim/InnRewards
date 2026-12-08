package com.innbucks.loyaltyservice.scheduler;

import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherListRow;
import com.innbucks.loyaltyservice.integration.NotificationDeliveryException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.VoucherListRowRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The delivery queue of voucher lists (V73): claim, guard, send, record — and the retries. */
class VoucherListDeliveryJobTest {

    private static final String PHONE = "+263771234567";

    private VoucherListRowRepository rows;
    private VoucherRepository vouchers;
    private NotificationGateway notifications;
    private VoucherListDeliveryJob job;
    private VoucherListRow row;
    private Voucher voucher;
    private SimpleMeterRegistry meters;

    @BeforeEach
    void setUp() {
        rows = mock(VoucherListRowRepository.class);
        vouchers = mock(VoucherRepository.class);
        notifications = mock(NotificationGateway.class);
        meters = new SimpleMeterRegistry();
        job = new VoucherListDeliveryJob(rows, vouchers, notifications, mock(PlatformTransactionManager.class),
                meters, true, 20, 3, Duration.ofMinutes(1), Duration.ofMinutes(30), Duration.ofMinutes(5),
                Duration.ofMinutes(2));

        voucher = new Voucher();
        voucher.setId(UUID.randomUUID());
        voucher.setAssigneePhone(PHONE);
        voucher.setStatus(Voucher.Status.ISSUED);
        row = new VoucherListRow();
        row.setId(UUID.randomUUID());
        row.setPhone(PHONE);
        row.setVoucherId(voucher.getId());
        row.setStatus(VoucherListRow.Status.QUEUED);
        row.setAttempts(1);

        when(rows.findDueIds(any(), any())).thenReturn(List.of(row.getId()));
        when(rows.claim(eq(row.getId()), any(), any())).thenReturn(1);
        when(rows.findById(row.getId())).thenReturn(Optional.of(row));
        when(vouchers.findById(voucher.getId())).thenReturn(Optional.of(voucher));
        when(notifications.issueMessage(voucher)).thenReturn("Hi Tendai, your voucher...");
    }

    @Test
    void aDueLine_isSent_andTheChannelRecorded() {
        when(notifications.sendNow(eq(PHONE), anyString(), anyString())).thenReturn(NotificationGateway.SentVia.SMS);

        assertThat(job.sendDue()).isEqualTo(1);

        verify(notifications).sendNow(PHONE, "Hi Tendai, your voucher...", "VOUCHER-LIST-" + voucher.getId());
        verify(rows).markSent(eq(row.getId()), eq(VoucherListRow.Channel.SMS), any());
        verify(vouchers).stampDeliveredIfUnset(eq(voucher.getId()), any());
        verify(rows, never()).retryLater(any(), any(), any(), any());
    }

    @Test
    void theClaimLeasesTheLine_soADeadSenderLeavesItToBeRetried() {
        when(notifications.sendNow(any(), any(), any())).thenReturn(NotificationGateway.SentVia.WHATSAPP);
        ArgumentCaptor<Instant> now = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> lease = ArgumentCaptor.forClass(Instant.class);
        job.sendDue();
        verify(rows).claim(eq(row.getId()), now.capture(), lease.capture());
        assertThat(Duration.between(now.getValue(), lease.getValue())).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aFailedAttempt_withAttemptsLeft_staysQueued_withALaterTry() {
        when(notifications.sendNow(any(), any(), any()))
                .thenThrow(new NotificationDeliveryException("WhatsApp: HTTP 429; SMS: HTTP 503"));

        job.sendDue();

        ArgumentCaptor<Instant> next = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
        verify(rows).retryLater(eq(row.getId()), eq("WhatsApp: HTTP 429; SMS: HTTP 503"), next.capture(),
                at.capture());
        assertThat(Duration.between(at.getValue(), next.getValue())).isEqualTo(Duration.ofMinutes(1));
        verify(rows, never()).markFailed(any(), any(), any(), any());
        verify(rows, never()).markSent(any(), any(), any());
    }

    @Test
    void theLastAttempt_failsTheLine_asAResendableDeliveryFailure() {
        row.setAttempts(3);   // max-attempts is 3 here
        when(notifications.sendNow(any(), any(), any()))
                .thenThrow(new NotificationDeliveryException("WhatsApp: HTTP 429; SMS: HTTP 503"));

        job.sendDue();

        verify(rows).markFailed(eq(row.getId()), eq(VoucherListRow.DELIVERY_FAILED),
                eq("Not delivered after 3 attempts. Last error: WhatsApp: HTTP 429; SMS: HTTP 503"), any());
        verify(rows, never()).retryLater(any(), any(), any(), any());
    }

    @Test
    void aVoucherTransferredSinceIssue_isNotSentToTheOldHolder() {
        voucher.setAssigneePhone("+263779999999");

        assertThat(job.sendDue()).isZero();

        verify(notifications, never()).sendNow(any(), any(), any());
        verify(notifications, never()).issueMessage(any());
        verify(rows).markFailed(eq(row.getId()), eq(VoucherListRow.VOUCHER_MOVED), anyString(), any());
        verify(vouchers, never()).stampDeliveredIfUnset(any(), any());
    }

    @Test
    void aVoucherNoLongerLive_isNotSent() {
        for (Voucher.Status dead : List.of(Voucher.Status.REVOKED, Voucher.Status.REDEEMED, Voucher.Status.EXPIRED)) {
            voucher.setStatus(dead);
            job.sendDue();
        }
        verify(notifications, never()).sendNow(any(), any(), any());
        verify(rows, org.mockito.Mockito.times(3))
                .markFailed(eq(row.getId()), eq(VoucherListRow.VOUCHER_NOT_LIVE), anyString(), any());
    }

    @Test
    void aSentMessageWhoseRecordFails_isNeverCountedAsASendFailure_soTheCodeIsNotResent() {
        when(notifications.sendNow(any(), any(), any())).thenReturn(NotificationGateway.SentVia.WHATSAPP);
        when(rows.markSent(any(), any(), any())).thenThrow(new RuntimeException("connection lost"));

        assertThat(job.sendDue()).isEqualTo(1);

        verify(notifications, org.mockito.Mockito.times(1)).sendNow(any(), any(), any());
        verify(rows, never()).retryLater(any(), any(), any(), any());
        verify(rows, never()).markFailed(any(), any(), any(), any());
        verify(rows, never()).deferAfterError(any(), any(), any(), any());
        assertThat(meters.get("loyalty.voucher_list.delivery.errors").tag("kind", "record_sent").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void aPoisonedLine_isMovedOn_andTheLinesAfterItAreStillSent() {
        UUID poison = UUID.randomUUID();
        when(rows.findDueIds(any(), any())).thenReturn(List.of(poison, row.getId()));
        when(rows.claim(eq(poison), any(), any())).thenThrow(new IllegalStateException("cannot hydrate row"));
        when(rows.findAttempts(poison)).thenReturn(0);
        when(notifications.sendNow(any(), any(), any())).thenReturn(NotificationGateway.SentVia.WHATSAPP);

        assertThat(job.sendDue()).isEqualTo(1);

        ArgumentCaptor<Instant> next = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
        verify(rows).deferAfterError(eq(poison), eq("cannot hydrate row"), next.capture(), at.capture());
        assertThat(Duration.between(at.getValue(), next.getValue())).isEqualTo(Duration.ofMinutes(1));
        verify(rows).markSent(eq(row.getId()), eq(VoucherListRow.Channel.WHATSAPP), any());
        assertThat(meters.get("loyalty.voucher_list.delivery.errors").tag("kind", "line").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void aPoisonedLine_onItsLastAttempt_isFailed() {
        UUID poison = UUID.randomUUID();
        when(rows.findDueIds(any(), any())).thenReturn(List.of(poison));
        when(rows.claim(eq(poison), any(), any())).thenThrow(new IllegalStateException("cannot hydrate row"));
        when(rows.findAttempts(poison)).thenReturn(2);   // max-attempts is 3 here

        job.sendDue();

        verify(rows).failAfterError(eq(poison), eq(VoucherListRow.DELIVERY_FAILED),
                eq("Not delivered after 3 attempts. Last error: cannot hydrate row"), any());
        verify(rows, never()).deferAfterError(any(), any(), any(), any());
    }

    @Test
    void aLineThatCannotEvenBeMovedOn_stillDoesNotStopTheRest() {
        UUID poison = UUID.randomUUID();
        when(rows.findDueIds(any(), any())).thenReturn(List.of(poison, row.getId()));
        when(rows.claim(eq(poison), any(), any())).thenThrow(new IllegalStateException("bad row"));
        when(rows.findAttempts(poison)).thenThrow(new IllegalStateException("database down"));
        when(notifications.sendNow(any(), any(), any())).thenReturn(NotificationGateway.SentVia.SMS);

        assertThat(job.sendDue()).isEqualTo(1);
        verify(rows).markSent(eq(row.getId()), eq(VoucherListRow.Channel.SMS), any());
    }

    @Test
    void aVoucherPastItsExpiry_isNotSent_evenBeforeTheSweepMarksIt() {
        voucher.setExpiresAt(Instant.now().minusSeconds(60));   // still ISSUED

        assertThat(job.sendDue()).isZero();

        verify(notifications, never()).sendNow(any(), any(), any());
        verify(rows).markFailed(eq(row.getId()), eq(VoucherListRow.VOUCHER_NOT_LIVE),
                eq("The voucher is no longer usable (EXPIRED), so its message was not sent."), any());
    }

    @Test
    void aLineAnotherRunnerAlreadyTook_isNotSent() {
        when(rows.claim(eq(row.getId()), any(), any())).thenReturn(0);
        assertThat(job.sendDue()).isZero();
        verify(notifications, never()).sendNow(any(), any(), any());
    }

    @Test
    void aSwitchedOffQueue_sendsNothing() {
        VoucherListDeliveryJob off = new VoucherListDeliveryJob(rows, vouchers, notifications,
                mock(PlatformTransactionManager.class), new SimpleMeterRegistry(), false, 20, 3, null, null, null, null);
        off.tick();
        verify(rows, never()).findDueIds(any(), any());
    }

    @Test
    void theWaitDoublesFromFirstRetry_upToMaxRetry() {
        assertThat(job.backoff(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(job.backoff(2)).isEqualTo(Duration.ofMinutes(2));
        assertThat(job.backoff(3)).isEqualTo(Duration.ofMinutes(4));
        assertThat(job.backoff(5)).isEqualTo(Duration.ofMinutes(16));
        assertThat(job.backoff(6)).isEqualTo(Duration.ofMinutes(30));
        assertThat(job.backoff(40)).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void aRecordedReason_neverCarriesAPhoneNumber_andIsBounded() {
        String reason = VoucherListDeliveryJob.reason(
                new NotificationDeliveryException("WhatsApp gateway is unreachable: refused to=263771234567 " + "x".repeat(400)));
        assertThat(reason).doesNotContain("263771234567").contains("****");
        assertThat(reason.length()).isLessThanOrEqualTo(200);
    }
}

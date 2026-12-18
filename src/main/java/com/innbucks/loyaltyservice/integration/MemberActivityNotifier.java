package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.util.MsisdnMasking;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Best-effort activity alerts to an ONBOARDED loyalty customer for the money
 * events on their wallet: points earned, redeemed, transferred (in / out),
 * adjusted, and the one-time "your points are now active" unlock when a
 * previously phone-keyed (PENDING) account finishes registration.
 *
 * <p>Channel order is SMS-primary, WhatsApp-fallback (product decision:
 * SMS reaches every handset, WhatsApp catches SMS delivery failures — same
 * order as {@link GuestCheckoutNotifier}). Brand is InnBucks.
 * Every method except {@link #notifyPointsExpiring} is {@link Async @Async} on
 * the {@code notificationExecutor} so it never delays the caller (callers submit
 * after their transaction commits — {@code util.AfterCommit}), and is strictly
 * best-effort: all failures are logged and swallowed — a notification never
 * affects the (already-applied) ledger/wallet change.
 */
@Slf4j
@Component
public class MemberActivityNotifier {

    private final SmsNotificationClient sms;
    private final WhatsAppNotificationClient whatsApp;

    public MemberActivityNotifier(SmsNotificationClient sms, WhatsAppNotificationClient whatsApp) {
        this.sms = sms;
        this.whatsApp = whatsApp;
    }

    /**
     * Every message here asks it first (2026-12-16). Setter-injected: a notifier
     * built by hand in a unit test lets every message through.
     */
    private CustomerMessageGuard guard = CustomerMessageGuard.permitAll();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGuard(CustomerMessageGuard guard) {
        this.guard = guard == null ? CustomerMessageGuard.permitAll() : guard;
    }

    @Async("notificationExecutor")
    public void notifyPointsEarned(String phone, BigDecimal earned, BigDecimal balance) {
        notifyPointsEarnedAt(null, phone, earned, balance);
    }

    /**
     * {@link #notifyPointsEarned}, counted against {@code merchantId}'s message
     * budget too (2026-12-16): the merchant whose till or QR issued the points.
     */
    @Async("notificationExecutor")
    public void notifyPointsEarnedAt(java.util.UUID merchantId, String phone, BigDecimal earned, BigDecimal balance) {
        if (isBlank(phone) || isNonPositive(earned)) return;
        dispatch(merchantId, phone,
                "You earned " + fmt(earned) + " InnBucks loyalty points. New balance " + fmt(balance) + ".");
    }

    @Async("notificationExecutor")
    public void notifyPointsRedeemed(String phone, BigDecimal redeemed, BigDecimal balance) {
        notifyPointsRedeemedAt(null, phone, redeemed, balance);
    }

    /** {@link #notifyPointsRedeemed}, counted against {@code merchantId}'s budget too. */
    @Async("notificationExecutor")
    public void notifyPointsRedeemedAt(java.util.UUID merchantId, String phone, BigDecimal redeemed,
                                       BigDecimal balance) {
        if (isBlank(phone) || isNonPositive(redeemed)) return;
        dispatch(merchantId, phone,
                "You redeemed " + fmt(redeemed) + " InnBucks loyalty points. New balance " + fmt(balance) + ".");
    }

    @Async("notificationExecutor")
    public void notifyTransferSent(String phone, BigDecimal amount, BigDecimal balance) {
        if (isBlank(phone) || isNonPositive(amount)) return;
        dispatch(phone, "You sent " + fmt(amount) + " InnBucks loyalty points. New balance " + fmt(balance) + ".");
    }

    @Async("notificationExecutor")
    public void notifyTransferReceived(String phone, BigDecimal amount, BigDecimal balance) {
        if (isBlank(phone) || isNonPositive(amount)) return;
        dispatch(phone, "You received " + fmt(amount) + " InnBucks loyalty points. New balance " + fmt(balance) + ".");
    }

    @Async("notificationExecutor")
    public void notifyPointsAdjusted(String phone, BigDecimal delta, BigDecimal balance) {
        notifyPointsAdjustedAt(null, phone, delta, balance);
    }

    /** {@link #notifyPointsAdjusted}, counted against {@code merchantId}'s budget too. */
    @Async("notificationExecutor")
    public void notifyPointsAdjustedAt(java.util.UUID merchantId, String phone, BigDecimal delta,
                                       BigDecimal balance) {
        if (isBlank(phone) || delta == null || delta.signum() == 0) return;
        String body = delta.signum() > 0
                ? "Your InnBucks loyalty balance was credited " + fmt(delta) + " points."
                : "Your InnBucks loyalty balance was reduced by " + fmt(delta.abs()) + " points.";
        dispatch(merchantId, phone, body + " New balance " + fmt(balance) + ".");
    }

    /**
     * Retention nudge from the daily expiry-warning sweep: {@code amount}
     * points across the member's soon-to-expire lots lapse on
     * {@code expiresOn} unless spent.
     *
     * <p><b>Synchronous, unlike every other method here.</b> The sweep has its
     * own executor ({@code expiryWarningExecutor}, caller-runs) and calls this
     * from it: the warning is stamped before it is sent, so it must never be
     * handed to the drop-and-count {@code notificationExecutor}, where a busy
     * pool would lose a warning that is never retried.
     */
    public void notifyPointsExpiring(String phone, BigDecimal amount, LocalDate expiresOn) {
        if (isBlank(phone) || isNonPositive(amount) || expiresOn == null) return;
        dispatch(phone, fmt(amount) + " of your InnBucks loyalty points expire on " + expiresOn
                + ". Redeem them before then so they do not go to waste.");
    }

    @Async("notificationExecutor")
    public void notifyPointsUnlocked(String phone) {
        if (isBlank(phone)) return;
        dispatch(phone, "Good news. Your InnBucks loyalty points are now active and ready to spend.");
    }

    /**
     * Someone handed the recipient a voucher (single-hop p2p transfer).
     *
     * <p><b>The redeemable code is deliberately NOT in this message.</b> The
     * recipient's phone number was typed by the SENDER, so a mistyped digit
     * sends this to a stranger — and a stranger holding the code could walk
     * into the merchant and redeem it. The voucher itself is already sitting in
     * the recipient's wallet (see the by-phone vouchers endpoint), so the app
     * is the safe place to reveal the code; this message only needs to make
     * them open it.
     *
     * <p>Contrast with issue-time delivery through {@code NotificationGateway},
     * which DOES carry the code — there the destination phone was chosen by the
     * merchant issuing the voucher, not by another customer.
     */
    @Async("notificationExecutor")
    public void notifyVoucherReceived(String phone, BigDecimal value,
                                      String currency, LocalDate expiresOn) {
        if (isBlank(phone)) return;
        StringBuilder body = new StringBuilder("Someone sent you ")
                .append(describeVoucher(value, currency))
                .append(" on InnBucks.");
        if (expiresOn != null) {
            body.append(" It expires on ").append(expiresOn).append('.');
        }
        body.append(" Open the app to view and use it.");
        dispatch(phone, body.toString(), CustomerMessageGuard.Kind.VOUCHER_NOTICE);
    }

    /** Confirms to the sender that the voucher left their wallet. */
    @Async("notificationExecutor")
    public void notifyVoucherSent(String phone, BigDecimal value, String currency) {
        if (isBlank(phone)) return;
        dispatch(phone, "You sent " + describeVoucher(value, currency)
                + " from your InnBucks wallet. It can't be sent on again.", CustomerMessageGuard.Kind.VOUCHER_NOTICE);
    }

    /**
     * A PAID voucher the holder still held was revoked by staff (2026-12-18).
     * The holder bought it, so a silent revoke reads as money taken. The code is
     * never in the message; the voucher is already unusable. No punctuation the
     * notification API refuses ({@code ! : / ? " * ;}).
     */
    @Async("notificationExecutor")
    public void notifyVoucherRevoked(java.util.UUID merchantId, String phone, BigDecimal value, String currency) {
        if (isBlank(phone)) return;
        dispatch(merchantId, phone, yourVoucher(value, currency)
                + " has been cancelled by the business that issued it."
                + " If you did not expect this, please contact them or InnBucks support.",
                CustomerMessageGuard.Kind.VOUCHER_NOTICE);
    }

    /**
     * Staff of the voucher's merchant moved the holder's voucher to another
     * number (2026-12-18). Replaces the "You sent" copy for a staff transfer: the
     * holder did not send it, and must hear that someone else did.
     */
    @Async("notificationExecutor")
    public void notifyVoucherMovedByStaff(java.util.UUID merchantId, String phone, BigDecimal value,
                                          String currency) {
        if (isBlank(phone)) return;
        dispatch(merchantId, phone, yourVoucher(value, currency)
                + " was moved to another number by the business that issued it."
                + " If you did not ask for this, please contact them or InnBucks support.",
                CustomerMessageGuard.Kind.VOUCHER_NOTICE);
    }

    /** "Your USD 10 off InnBucks voucher", or "Your InnBucks voucher" for a row with no value. */
    private static String yourVoucher(BigDecimal value, String currency) {
        return value == null ? "Your InnBucks voucher"
                : "Your " + describeVoucher(value, currency) + " InnBucks voucher";
    }

    /**
     * Human phrasing for a voucher's frozen value snapshot — always a money
     * amount since V45. A row with no value (legacy) degrades to a generic
     * noun rather than printing a bare "null" at a customer.
     */
    private static String describeVoucher(BigDecimal value, String currency) {
        if (value == null) {
            return "a voucher";
        }
        return (isBlank(currency) ? "" : currency + " ") + fmt(value) + " off";
    }

    /** A points message, no merchant: see {@link #dispatch(java.util.UUID, String, String, CustomerMessageGuard.Kind)}. */
    private void dispatch(String phone, String message) {
        dispatch(null, phone, message, CustomerMessageGuard.Kind.POINTS);
    }

    private void dispatch(java.util.UUID merchantId, String phone, String message) {
        dispatch(merchantId, phone, message, CustomerMessageGuard.Kind.POINTS);
    }

    private void dispatch(String phone, String message, CustomerMessageGuard.Kind kind) {
        dispatch(null, phone, message, kind);
    }

    /**
     * SMS-primary, WhatsApp-fallback; best-effort — never throws. The guard is
     * asked once, before the first channel (2026-12-16).
     */
    private void dispatch(java.util.UUID merchantId, String phone, String message, CustomerMessageGuard.Kind kind) {
        if (!guard.permits(phone, kind, merchantId)) {
            return;
        }
        try {
            sms.sendSms(phone, message, null);
            return;
        } catch (RuntimeException e) {
            log.warn("Member-activity SMS failed for {}, falling back to WhatsApp: {}",
                    MsisdnMasking.mask(phone), e.getMessage());
        }
        try {
            whatsApp.sendCustomNotification(phone, message);
        } catch (RuntimeException e) {
            log.warn("Member-activity notification failed on both channels for {}: {}",
                    MsisdnMasking.mask(phone), e.getMessage());
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean isNonPositive(BigDecimal b) {
        return b == null || b.signum() <= 0;
    }

    private static String fmt(BigDecimal b) {
        if (b == null) return "0";
        return b.stripTrailingZeros().toPlainString();
    }
}

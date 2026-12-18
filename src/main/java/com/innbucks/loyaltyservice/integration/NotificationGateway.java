package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import com.innbucks.loyaltyservice.util.VoucherCodes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Delivers an issued voucher to the recipient's phone. Channel order is
 * WhatsApp-primary, SMS-fallback (the onboarded-customer convention; InnBucks
 * brand), {@link Async @Async} on the {@code notificationExecutor} so voucher
 * issuance never blocks on the gateway, and strictly best-effort: a delivery
 * failure is logged and swallowed and never affects the already-issued voucher.
 *
 * <p>The message carries the redeemable CODE — the customer needs it to redeem —
 * but we NEVER log the code (it's a bearer instrument). Logs show only the
 * voucher id and a masked phone, so a leaked log can't be used to redeem or to
 * harvest MSISDNs.
 */
@Slf4j
@Component
public class NotificationGateway {

    private static final DateTimeFormatter EXPIRY_FMT =
            DateTimeFormatter.ofPattern("d MMM yyyy").withZone(ZoneOffset.UTC);

    private final SmsNotificationClient sms;
    private final WhatsAppNotificationClient whatsApp;
    private final MerchantRepository merchants;

    public NotificationGateway(SmsNotificationClient sms, WhatsAppNotificationClient whatsApp,
                               MerchantRepository merchants) {
        this.sms = sms;
        this.whatsApp = whatsApp;
        this.merchants = merchants;
    }

    /**
     * The name of the merchant the voucher is redeemable at, or null. Every
     * message used to say only "show this code at checkout", which tells the
     * holder nothing about WHERE — and a voucher is refused at any other
     * merchant (WRONG_MERCHANT). Redemption is merchant-wide, not shop-bound,
     * so "any Pizza Inn" is accurate. Best-effort: a failed lookup costs the
     * name, never the message.
     */
    private String merchantName(Voucher voucher) {
        return merchantName(voucher.getId(), voucher.getMerchantId());
    }

    /**
     * The other merchants a voucher can be used at (V68), by name, in the order
     * fixed at issue. Best-effort like the issuer's name: a failed lookup drops
     * the names, never the message.
     */
    private java.util.List<String> otherMerchantNames(Voucher voucher) {
        java.util.List<java.util.UUID> ids = voucher.getRedeemableMerchantIds();
        if (ids == null || ids.isEmpty() || merchants == null) {
            return java.util.List.of();
        }
        try {
            java.util.Map<java.util.UUID, String> byId = new java.util.HashMap<>();
            for (Merchant m : merchants.findAllById(ids)) {
                String name = com.innbucks.loyaltyservice.util.MessageNames.forMessage(m.getName());
                if (name != null) {
                    byId.put(m.getId(), name);
                }
            }
            return ids.stream().filter(id -> !id.equals(voucher.getMerchantId()))
                    .map(byId::get).filter(java.util.Objects::nonNull).distinct().toList();
        } catch (RuntimeException e) {
            log.warn("Voucher id={} partner merchant names lookup failed; message sent without them: {}",
                    voucher.getId(), e.getMessage());
            return java.util.List.of();
        }
    }

    /** The issuer's name, then any partner merchant's (V68): "Pizza Inn", or "MWOS or Bola Bet". */
    private String everyMerchant(Voucher voucher, String issuerName) {
        // BRAND-scoped (V72): the voucher spends at every merchant of its brand,
        // and the brand's membership is resolved at redeem — so there is no list
        // to enumerate here, and naming today's merchants would go stale the
        // moment one is onboarded. Name the BRAND instead, which stays true for
        // the voucher's life. Falls back to the issuing merchant when the brand
        // has no usable name, so the message never loses its "where" entirely.
        if (voucher.getRedeemScope() == com.innbucks.loyaltyservice.entity.VoucherRedeemScope.BRAND) {
            String brand = brandName(voucher);
            if (brand != null) {
                return brand;
            }
        }
        java.util.List<String> all = new java.util.ArrayList<>();
        all.add(issuerName);
        otherMerchantNames(voucher).stream().filter(n -> !n.equals(issuerName)).forEach(all::add);
        return joinOr(all);
    }

    /**
     * The brand (tenant) a voucher belongs to, by name. Best-effort exactly like
     * {@link #merchantName}: a failed lookup costs the name, never the message.
     */
    private String brandName(Voucher voucher) {
        if (voucher.getTenantId() == null || tenants == null) {
            return null;
        }
        try {
            return tenants.findById(voucher.getTenantId())
                    .map(com.innbucks.loyaltyservice.entity.Tenant::getName)
                    .map(com.innbucks.loyaltyservice.util.MessageNames::forMessage)
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("Voucher id={} brand name lookup failed; message sent without it: {}",
                    voucher.getId(), e.getMessage());
            return null;
        }
    }

    private com.innbucks.loyaltyservice.repository.TenantRepository tenants;

    /**
     * Every message here asks it first (2026-12-16): local mobiles only, and the
     * recipient and merchant budgets. Setter-injected like the lookups above; a
     * gateway built by hand in a unit test lets every message through.
     */
    private CustomerMessageGuard guard = CustomerMessageGuard.permitAll();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGuard(CustomerMessageGuard guard) {
        this.guard = guard == null ? CustomerMessageGuard.permitAll() : guard;
    }

    /** Whether the message may go out; the guard counts and logs a refusal (never the phone). */
    private boolean allowed(String phone, CustomerMessageGuard.Kind kind, java.util.UUID merchantId) {
        return guard.permits(phone, kind, merchantId);
    }

    /** Setter-injected, like every other best-effort lookup here: a gateway built
     *  by hand in a unit test names the merchant, as before V72. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTenants(com.innbucks.loyaltyservice.repository.TenantRepository tenants) {
        this.tenants = tenants;
    }

    /** "A", "A or B", "A, B or C": read out the way a person lists places. */
    static String joinOr(java.util.List<String> names) {
        if (names.size() <= 1) {
            return names.isEmpty() ? "" : names.get(0);
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.get(names.size() - 1);
    }

    private String merchantName(java.util.UUID voucherId, java.util.UUID merchantId) {
        if (merchantId == null || merchants == null) {
            return null;
        }
        try {
            // As it may be PRINTED (2026-12-16): a name that reads as a link is
            // left out, a long one shortened; the stored name is unchanged.
            return merchants.findById(merchantId)
                    .map(Merchant::getName)
                    .map(com.innbucks.loyaltyservice.util.MessageNames::forMessage)
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("Voucher id={} merchant name lookup failed; message sent without it: {}",
                    voucherId, e.getMessage());
            return null;
        }
    }

    /**
     * Deliver the voucher to {@code recipientPhone}: <b>WhatsApp first, SMS
     * fallback</b>. Never throws — a voucher that could not be sent is still
     * issued.
     *
     * <p><b>The channel is not a routing choice and never was.</b> Every value
     * other than {@code NONE} takes exactly this path, so a voucher issued
     * "by EMAIL" or "by PUSH" was always sent a WhatsApp, and one issued "by
     * SMS" was sent a WhatsApp too and reached SMS only if WhatsApp threw. The
     * enum offered five routes the service cannot perform; the operator picking
     * one was choosing nothing. `NotificationGatewayTest` has always shown this
     * — its fallback case passes {@code SMS} and asserts WhatsApp was tried.
     *
     * <p><b>An ABSENT channel now DELIVERS.</b> It used to suppress, which made
     * "the field was not sent" mean "never contact the customer" — the opposite
     * of what any caller omitting an inert field intends, and a silent one: the
     * voucher issues, the response carries the code, and nothing reaches the
     * person holding it. Only an explicit {@code NONE} suppresses now, which is
     * the single value in the enum that ever described something real.
     */
    @Async("voucherDeliveryExecutor")
    public void deliver(Voucher voucher, String recipientPhone) {
        if (voucher.getDeliveryChannel() == Voucher.DeliveryChannel.NONE) {
            return;
        }
        if (recipientPhone == null || recipientPhone.isBlank()) {
            log.info("Voucher id={} has no deliverable phone — not sent (still issued)", voucher.getId());
            return;
        }
        if (!allowed(recipientPhone, CustomerMessageGuard.Kind.VOUCHER, voucher.getMerchantId())) {
            return;
        }
        String message = buildMessage(voucher);
        String ref = "VOUCHER-" + voucher.getId();
        try {
            whatsApp.sendCustomNotification(recipientPhone, message);
            log.info("Voucher id={} delivered via WhatsApp -> {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone));
            return;
        } catch (RuntimeException e) {
            log.warn("Voucher id={} WhatsApp delivery failed for {}, falling back to SMS: {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone), e.getMessage());
        }
        try {
            sms.sendSms(recipientPhone, message, ref);
            log.info("Voucher id={} delivered via SMS -> {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone));
        } catch (RuntimeException e) {
            log.warn("Voucher id={} delivery failed on both channels for {} (still issued): {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone), e.getMessage());
        }
    }

    /**
     * Expiry-warning nudge from the daily sweep: the voucher lapses soon and is
     * still unredeemed. Same channel order (WhatsApp first, SMS fallback) and
     * best-effort contract as {@link #deliver}. The code itself is NOT resent —
     * it was delivered at issuance; this is only the reminder.
     *
     * <p><b>Synchronous, unlike {@link #deliver}.</b> The sweep runs it on its
     * own caller-runs {@code expiryWarningExecutor}: the warning is stamped
     * before it is sent, so it must never be handed to the drop-and-count
     * {@code notificationExecutor}, where a busy pool would lose it for good.
     */
    public void warnExpiring(Voucher voucher, String recipientPhone, LocalDate expiresOn) {
        if (voucher == null || recipientPhone == null || recipientPhone.isBlank() || expiresOn == null) {
            return;
        }
        if (!allowed(recipientPhone, CustomerMessageGuard.Kind.VOUCHER_NOTICE, voucher.getMerchantId())) {
            return;
        }
        String worth = describeValue(voucher);
        String merchant = merchantName(voucher);
        String message = "Reminder: your InnBucks voucher"
                + (merchant == null ? "" : " for " + merchant)
                + (worth == null ? "" : " (" + worth + ")")
                + " expires on " + expiresOn
                + ". Redeem it" + (merchant == null ? "" : " at any " + everyMerchant(voucher, merchant))
                + " before then so it does not go to waste.";
        String ref = "VOUCHER-EXPIRY-" + voucher.getId();
        try {
            whatsApp.sendCustomNotification(recipientPhone, message);
            log.info("Voucher id={} expiry warning sent via WhatsApp -> {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone));
            return;
        } catch (RuntimeException e) {
            log.warn("Voucher id={} expiry-warning WhatsApp failed for {}, falling back to SMS: {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone), e.getMessage());
        }
        try {
            sms.sendSms(recipientPhone, message, ref);
            log.info("Voucher id={} expiry warning sent via SMS -> {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone));
        } catch (RuntimeException e) {
            log.warn("Voucher id={} expiry warning failed on both channels for {}: {}",
                    voucher.getId(), MsisdnMasking.mask(recipientPhone), e.getMessage());
        }
    }

    /**
     * The sender's own confirmation copy of an issued voucher (V46) — the
     * "both get the WhatsApp messages" half. Same channel order (WhatsApp
     * first, SMS fallback), same explicit-{@code NONE}/blank-phone no-op and
     * same best-effort contract as {@link #deliver} — including that an ABSENT
     * channel delivers rather than suppressing. Includes the code: at issue
     * time the sender is the party who minted it and already holds it in the
     * API response, so nothing new is disclosed. <b>Issue-path only</b> — the
     * transfer path rotates the code away from the sender by design, and a
     * copy there would hand the rotation right back.
     */
    @Async("notificationExecutor")
    public void deliverSenderCopy(Voucher voucher, String senderPhone) {
        if (voucher.getDeliveryChannel() == Voucher.DeliveryChannel.NONE) {
            return;
        }
        if (senderPhone == null || senderPhone.isBlank()) {
            return;
        }
        if (!allowed(senderPhone, CustomerMessageGuard.Kind.VOUCHER, voucher.getMerchantId())) {
            return;
        }
        String message = buildSenderCopyMessage(voucher);
        String ref = "VOUCHER-SENDER-" + voucher.getId();
        try {
            whatsApp.sendCustomNotification(senderPhone, message);
            log.info("Sender copy sent (WhatsApp) voucherId={} to {}",
                    voucher.getId(), MsisdnMasking.mask(senderPhone));
            return;
        } catch (RuntimeException e) {
            log.warn("Sender copy WhatsApp attempt failed voucherId={} to {}, retrying as SMS: {}",
                    voucher.getId(), MsisdnMasking.mask(senderPhone), e.getMessage());
        }
        try {
            sms.sendSms(senderPhone, message, ref);
            log.info("Sender copy sent (SMS) voucherId={} to {}",
                    voucher.getId(), MsisdnMasking.mask(senderPhone));
        } catch (RuntimeException e) {
            log.warn("Sender copy undeliverable on either channel voucherId={} to {} (voucher unaffected): {}",
                    voucher.getId(), MsisdnMasking.mask(senderPhone), e.getMessage());
        }
    }

    /**
     * What one successful voucher use moved, snapshotted by
     * {@code VoucherService} BEFORE it registers the after-commit send, so the
     * message never reads the entity after its transaction (V61).
     *
     * @param used      money taken off the bill by this use, in {@code currency}
     * @param remaining what the voucher has left; zero when it is fully used
     */
    public record VoucherUse(java.util.UUID voucherId, java.util.UUID merchantId, String holderPhone,
                             BigDecimal used, BigDecimal remaining, String currency,
                             java.time.Instant expiresAt, java.util.UUID usedAtMerchantId) {

        /** A use at the voucher's own merchant (every use before V68). */
        public VoucherUse(java.util.UUID voucherId, java.util.UUID merchantId, String holderPhone,
                          BigDecimal used, BigDecimal remaining, String currency, java.time.Instant expiresAt) {
            this(voucherId, merchantId, holderPhone, used, remaining, currency, expiresAt, merchantId);
        }
    }

    /**
     * Tells a voucher's holder that it was just used, and what is left (V61,
     * owner decision 2026-10-21: after EVERY successful use). WhatsApp first,
     * SMS fallback, best-effort — a failed message never affects the redemption,
     * which has already committed (the caller registers this through
     * {@code AfterCommit}).
     *
     * <ul>
     *   <li>Partial: "InnBucks voucher used at Pizza Inn. USD 20.00 used, USD
     *       30.00 left, valid until 20 Oct 2027."</li>
     *   <li>Full: "Your InnBucks voucher for Pizza Inn is now fully used (USD
     *       20.00 this time)."</li>
     * </ul>
     *
     * <p><b>Never the code.</b> The voucher's code is a bearer credential and
     * the holder already has it; a usage notice that repeated it would put it
     * on the screen of anyone glancing at a phone at the till. The text is also
     * SMS-safe as written — no {@code : / $ ! ?}, which {@code SmsTextSanitizer}
     * would rewrite — so both channels carry the same words. A failed merchant
     * lookup drops the name, never the message.
     */
    @Async("notificationExecutor")
    public void notifyVoucherUsed(VoucherUse use) {
        if (use == null || use.holderPhone() == null || use.holderPhone().isBlank()) {
            return;
        }
        // Counted against the merchant where it was USED: that merchant's till caused it.
        if (!allowed(use.holderPhone(), CustomerMessageGuard.Kind.VOUCHER_NOTICE,
                use.usedAtMerchantId() != null ? use.usedAtMerchantId() : use.merchantId())) {
            return;
        }
        String issuer = merchantName(use.voucherId(), use.merchantId());
        String usedAt = use.usedAtMerchantId() == null || use.usedAtMerchantId().equals(use.merchantId())
                ? issuer : merchantName(use.voucherId(), use.usedAtMerchantId());
        String message = usedMessage(use, issuer, usedAt);
        String ref = "VOUCHER-USE-" + use.voucherId();
        try {
            whatsApp.sendCustomNotification(use.holderPhone(), message);
            log.info("Voucher id={} use notice sent via WhatsApp -> {}",
                    use.voucherId(), MsisdnMasking.mask(use.holderPhone()));
            return;
        } catch (RuntimeException e) {
            log.warn("Voucher id={} use notice WhatsApp failed for {}, falling back to SMS: {}",
                    use.voucherId(), MsisdnMasking.mask(use.holderPhone()), e.getMessage());
        }
        try {
            sms.sendSms(use.holderPhone(), message, ref);
            log.info("Voucher id={} use notice sent via SMS -> {}",
                    use.voucherId(), MsisdnMasking.mask(use.holderPhone()));
        } catch (RuntimeException e) {
            log.warn("Voucher id={} use notice failed on both channels for {} (redemption unaffected): {}",
                    use.voucherId(), MsisdnMasking.mask(use.holderPhone()), e.getMessage());
        }
    }

    /**
     * A code paid at the redeem (Flow 2, V69), told to its customer when it is
     * generated: what to pay, where, with which code, and by when. Snapshotted
     * by the caller, so nothing here reads an entity.
     */
    public record PayAtRedeemCode(java.util.UUID orderId, java.util.UUID merchantId, String phone, String code,
                                  BigDecimal amount, String currency, java.time.Instant expiresAt) {}

    /**
     * Sends a Flow 2 code to its customer (V69): WhatsApp first, SMS fallback,
     * best-effort. The code is what the customer gives the agent, so it is in
     * the message, as an issued voucher's is; it is worth nothing until paid.
     * SMS-safe as written (no {@code : / $ ! ?}).
     */
    @Async("voucherDeliveryExecutor")
    public void notifyPayAtRedeemCode(PayAtRedeemCode c) {
        if (c == null || c.phone() == null || c.phone().isBlank()) {
            return;
        }
        if (!allowed(c.phone(), CustomerMessageGuard.Kind.VOUCHER, c.merchantId())) {
            return;
        }
        send(c.phone(), payAtRedeemCodeMessage(c, merchantName(c.orderId(), c.merchantId())),
                "VOUCHER-PAYCODE-" + c.orderId(), "Pay-at-agent code orderId=" + c.orderId());
    }

    /** "To pay MWOS USD 10.00, give code 1716-6153-5690-2976 at any MWOS agent before 12 Dec 2026." */
    static String payAtRedeemCodeMessage(PayAtRedeemCode c, String merchant) {
        String currency = (c.currency() == null || c.currency().isBlank()) ? "" : c.currency() + " ";
        StringBuilder sb = new StringBuilder("To pay ");
        if (merchant != null) {
            sb.append(merchant).append(" ");
        }
        sb.append(currency).append(money(c.amount())).append(", give code ")
                .append(VoucherCodes.display(c.code())).append(" at any ")
                .append(merchant == null ? "" : merchant + " ").append("agent");
        if (c.expiresAt() != null) {
            sb.append(" before ").append(EXPIRY_FMT.format(c.expiresAt()));
        }
        return sb.append(".").toString();
    }

    /** A Flow 2 code that an agent has just been paid for (V69). */
    public record PaidAtRedeem(java.util.UUID orderId, java.util.UUID merchantId, String phone, String code,
                               BigDecimal amount, String currency) {}

    /**
     * Tells the customer their Flow 2 payment arrived (V69). Names the code by
     * its last four digits only: it is spent, but it is still a code.
     */
    @Async("notificationExecutor")
    public void notifyPaidAtRedeem(PaidAtRedeem p) {
        if (p == null || p.phone() == null || p.phone().isBlank()) {
            return;
        }
        if (!allowed(p.phone(), CustomerMessageGuard.Kind.VOUCHER_NOTICE, p.merchantId())) {
            return;
        }
        send(p.phone(), paidAtRedeemMessage(p, merchantName(p.orderId(), p.merchantId())),
                "VOUCHER-PAID-" + p.orderId(), "Pay-at-agent receipt orderId=" + p.orderId());
    }

    /** "We received your payment of USD 10.00 to MWOS for code ending 2976." */
    static String paidAtRedeemMessage(PaidAtRedeem p, String merchant) {
        String currency = (p.currency() == null || p.currency().isBlank()) ? "" : p.currency() + " ";
        String code = p.code() == null ? "" : p.code().replaceAll("[^0-9A-Za-z]", "");
        StringBuilder sb = new StringBuilder("We received your payment of ").append(currency)
                .append(money(p.amount()));
        if (merchant != null) {
            sb.append(" to ").append(merchant);
        }
        if (code.length() >= 4) {
            sb.append(" for code ending ").append(code.substring(code.length() - 4));
        }
        return sb.append(".").toString();
    }

    /** The channel that accepted a message sent through {@link #sendNow}. */
    public enum SentVia { WHATSAPP, SMS }

    /**
     * WhatsApp first, SMS fallback, SYNCHRONOUSLY, and the outcome is RETURNED
     * rather than logged and swallowed: the channel that accepted the message,
     * or a {@link NotificationDeliveryException} naming why both refused. For a
     * caller that records each outcome itself and retries — the voucher-list
     * delivery queue (V73) — never for a request thread, and never for a
     * caller holding a transaction.
     *
     * <p>The exception's message carries the two clients' reasons (an HTTP
     * status, "unreachable"), never the message text or the phone.
     */
    public SentVia sendNow(String phone, String message, String ref) {
        return sendNow(phone, message, ref, null);
    }

    /**
     * {@link #sendNow(String, String, String)}, counted against {@code merchantId}'s
     * message budget too (2026-12-16). A message the guard stops is a
     * {@link NotificationDeliveryException} saying why, sent on no channel, so the
     * caller records it like any failed attempt.
     */
    public SentVia sendNow(String phone, String message, String ref, java.util.UUID merchantId) {
        if (phone == null || phone.isBlank() || message == null || message.isBlank()) {
            throw new NotificationDeliveryException("No phone or no message to send");
        }
        CustomerMessageGuard.Verdict verdict = guard.check(phone, CustomerMessageGuard.Kind.VOUCHER, merchantId);
        if (verdict != CustomerMessageGuard.Verdict.SEND) {
            throw new NotificationDeliveryException(notSentBecause(verdict));
        }
        String whatsAppReason;
        try {
            whatsApp.sendCustomNotification(phone, message);
            return SentVia.WHATSAPP;
        } catch (RuntimeException e) {
            whatsAppReason = e.getMessage();
            log.warn("{} WhatsApp failed for {}, falling back to SMS: {}", ref, MsisdnMasking.mask(phone),
                    e.getMessage());
        }
        try {
            sms.sendSms(phone, message, ref);
            return SentVia.SMS;
        } catch (RuntimeException e) {
            log.warn("{} failed on both channels for {}: {}", ref, MsisdnMasking.mask(phone), e.getMessage());
            throw new NotificationDeliveryException("WhatsApp: " + whatsAppReason + "; SMS: " + e.getMessage(), e);
        }
    }

    /** Why a message the guard stopped was not sent, in words for the portal's delivery report. */
    static String notSentBecause(CustomerMessageGuard.Verdict verdict) {
        return switch (verdict) {
            case NOT_LOCAL_MOBILE -> "Not sent: messages go only to local mobile numbers.";
            case RECIPIENT_BUDGET -> "Not sent: this number has had the most messages allowed for now.";
            case MERCHANT_BUDGET -> "Not sent: this merchant has sent the most messages allowed for now.";
            case PAUSED -> "Not sent: customer messages are paused for now.";
            case SEND -> "Sent.";
        };
    }

    /** WhatsApp first, SMS fallback; logs name {@code what} and a masked phone only, never the text. */
    private void send(String phone, String message, String ref, String what) {
        try {
            whatsApp.sendCustomNotification(phone, message);
            log.info("{} sent via WhatsApp -> {}", what, MsisdnMasking.mask(phone));
            return;
        } catch (RuntimeException e) {
            log.warn("{} WhatsApp failed for {}, falling back to SMS: {}", what, MsisdnMasking.mask(phone),
                    e.getMessage());
        }
        try {
            sms.sendSms(phone, message, ref);
            log.info("{} sent via SMS -> {}", what, MsisdnMasking.mask(phone));
        } catch (RuntimeException e) {
            log.warn("{} failed on both channels for {}: {}", what, MsisdnMasking.mask(phone), e.getMessage());
        }
    }

    /** The holder's usage notice — see {@link #notifyVoucherUsed}. Package-visible for its tests. */
    static String usedMessage(VoucherUse use, String merchant) {
        return usedMessage(use, merchant, merchant);
    }

    /**
     * As {@link #usedMessage(VoucherUse, String)}, for a voucher that may be used
     * at a partner (V68): the partial notice says where it was used; the final
     * one names the issuer and, when it differs, where it was used.
     */
    static String usedMessage(VoucherUse use, String merchant, String usedAt) {
        String currency = (use.currency() == null || use.currency().isBlank()) ? "" : use.currency() + " ";
        BigDecimal left = use.remaining();
        if (left == null || left.signum() <= 0) {
            StringBuilder sb = new StringBuilder("Your InnBucks voucher")
                    .append(merchant == null ? "" : " for " + merchant)
                    .append(" is now fully used");
            if (usedAt != null && !usedAt.equals(merchant)) {
                sb.append(" at ").append(usedAt);
            }
            if (use.used() != null) {
                sb.append(" (").append(currency).append(money(use.used())).append(" this time)");
            }
            return sb.append(".").toString();
        }
        StringBuilder sb = new StringBuilder("InnBucks voucher used")
                .append(usedAt == null ? "" : " at " + usedAt)
                .append(". ");
        if (use.used() != null) {
            sb.append(currency).append(money(use.used())).append(" used, ");
        }
        sb.append(currency).append(money(left)).append(" left");
        if (use.expiresAt() != null) {
            sb.append(", valid until ").append(EXPIRY_FMT.format(use.expiresAt()));
        }
        return sb.append(".").toString();
    }

    /** A money figure as people read it: at least two decimals, never trailing noise beyond them. */
    private static String money(BigDecimal amount) {
        BigDecimal stripped = amount.stripTrailingZeros();
        return stripped.setScale(Math.max(2, stripped.scale()), java.math.RoundingMode.UNNECESSARY)
                .toPlainString();
    }

    /**
     * The exact message a voucher's holder receives at issue — code included —
     * for the customer-support resend, so a resent voucher reads the same as the
     * original and there is one template, not two. The caller sends it only to
     * the holder's own phone and never stores or logs it.
     */
    public String issueMessage(Voucher voucher) {
        return buildMessage(voucher);
    }

    private String buildMessage(Voucher voucher) {
        String name = (voucher.getAssigneeName() != null && !voucher.getAssigneeName().isBlank())
                ? voucher.getAssigneeName() : "there";
        String merchant = merchantName(voucher);
        String forMerchant = merchant == null ? "" : " for " + merchant;
        StringBuilder sb = new StringBuilder("Hi ").append(name).append(", ");
        // A named sender turns the platform's notification into a personal
        // gift: "Tawanda Mpofu sent you an InnBucks voucher for Pizza Inn" (V46).
        // Not when the sender IS the holder (a voucher issued to oneself shows
        // the same person as sender and recipient): "Tawanda sent you" would
        // read as a gift from themselves.
        boolean selfIssued = com.innbucks.loyaltyservice.service.VoucherService.isSelfIssued(
                voucher.getSenderPhone(), voucher.getAssigneePhone());
        if (!selfIssued && voucher.getSenderName() != null && !voucher.getSenderName().isBlank()) {
            sb.append(voucher.getSenderName()).append(" sent you an InnBucks voucher")
                    .append(forMerchant).append(". Code ");
        } else {
            sb.append("your InnBucks voucher").append(forMerchant).append(" is ready. Code ");
        }
        // Grouped in fours for the person reading it — "9087-8765-9876-4566". The
        // till accepts it typed back with the hyphens, or with spaces, or raw
        // (VoucherCodes.normalize strips both).
        sb.append(VoucherCodes.display(voucher.getCode()));
        String worth = describeValue(voucher);
        if (worth != null) {
            sb.append(" (").append(worth).append(")");
        }
        sb.append(".");
        if (voucher.getExpiresAt() != null) {
            sb.append(" Valid until ").append(EXPIRY_FMT.format(voucher.getExpiresAt())).append(".");
        }
        sb.append(merchant == null
                ? " Show this code at checkout to redeem."
                : " Show this code at any " + everyMerchant(voucher, merchant) + " checkout to redeem.");
        return sb.toString();
    }

    /**
     * "Hi Tawanda Mpofu, your InnBucks voucher for Sedrick Nyanyiwa
     * (+263786546765) has been sent. Code 9087 8765 9876 4566 (USD 5 off). Valid until
     * 17 Sep 2027. It can be redeemed at any Pizza Inn." The recipient's full number is fine in the MESSAGE — the
     * sender typed it — but never in logs, which stay masked.
     */
    private String buildSenderCopyMessage(Voucher voucher) {
        StringBuilder sb = new StringBuilder("Hi ");
        sb.append(voucher.getSenderName() != null && !voucher.getSenderName().isBlank()
                ? voucher.getSenderName() : "there");
        sb.append(", your InnBucks voucher");
        boolean hasName = voucher.getAssigneeName() != null && !voucher.getAssigneeName().isBlank();
        boolean hasPhone = voucher.getAssigneePhone() != null && !voucher.getAssigneePhone().isBlank();
        if (hasName || hasPhone) {
            sb.append(" for ");
            if (hasName) {
                sb.append(voucher.getAssigneeName());
                if (hasPhone) {
                    sb.append(" (").append(voucher.getAssigneePhone()).append(")");
                }
            } else {
                sb.append(voucher.getAssigneePhone());
            }
        }
        sb.append(" has been sent. Code ").append(VoucherCodes.display(voucher.getCode()));
        String worth = describeValue(voucher);
        if (worth != null) {
            sb.append(" (").append(worth).append(")");
        }
        sb.append(".");
        if (voucher.getExpiresAt() != null) {
            sb.append(" Valid until ").append(EXPIRY_FMT.format(voucher.getExpiresAt())).append(".");
        }
        String merchant = merchantName(voucher);
        if (merchant != null) {
            sb.append(" It can be redeemed at any ").append(merchant).append(".");
        }
        return sb.toString();
    }

    /**
     * Short human description of the voucher's worth, or null when the row
     * carries no value. Amount-only since V45 — a voucher's value is always
     * money in its currency; the legacy PERCENT/FREE_ITEM/COMBO rows this
     * used to render are historical and no longer delivered.
     *
     * <p><b>A part-used voucher quotes what is LEFT</b> (V61): "USD 30 left of
     * USD 50". This one description feeds the issue message, the support
     * resend and the expiry warning, and a resend or a warning that claimed
     * the full face value of a voucher already half spent would promise the
     * holder money that is gone. A voucher untouched since issue reads as it
     * always did ("USD 5 off").
     */
    private String describeValue(Voucher voucher) {
        BigDecimal v = voucher.getValue();
        if (v == null) {
            return null;
        }
        String currency = (voucher.getCurrency() == null || voucher.getCurrency().isBlank())
                ? "" : voucher.getCurrency() + " ";
        BigDecimal left = voucher.getRemainingBalance();
        if (left != null && left.compareTo(v) < 0) {
            return currency + left.stripTrailingZeros().toPlainString() + " left of "
                    + currency + v.stripTrailingZeros().toPlainString();
        }
        return currency + v.stripTrailingZeros().toPlainString() + " off";
    }
}

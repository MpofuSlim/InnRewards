package com.innbucks.loyaltyservice.integration;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Notifies a user that they've just been attached to a tenant (the first-member
 * attach folded into {@code POST /loyalty/tenants}). loyalty holds only the
 * user's UUID, so it resolves the contact (email + phone) via user-service, then
 * pings them.
 *
 * <p><b>Delivery is email-primary, WhatsApp-fallback, SMS-last.</b> A user
 * attached to a tenant is an onboarded business account whose email is on file,
 * so email is the first hop; WhatsApp catches them if email fails or is missing,
 * and SMS is the final safety net. (Previously this was WhatsApp-primary with no
 * email at all.) It runs on the {@code notificationExecutor} pool via
 * {@link Async @Async} so it never delays the tenant-create 201, and it is
 * strictly best-effort: every failure (no contact, no channels, all channels
 * down) is logged and swallowed — this method never throws.
 */
@Slf4j
@Component
public class TenantMemberNotifier {

    private final UserServiceClient userServiceClient;
    private final EmailNotificationClient email;
    private final WhatsAppNotificationClient whatsApp;
    private final SmsNotificationClient sms;

    public TenantMemberNotifier(UserServiceClient userServiceClient,
                                EmailNotificationClient email,
                                WhatsAppNotificationClient whatsApp,
                                SmsNotificationClient sms) {
        this.userServiceClient = userServiceClient;
        this.email = email;
        this.whatsApp = whatsApp;
        this.sms = sms;
    }

    /**
     * Asked before the phone legs (2026-12-16); the email leg is not a phone
     * message. Setter-injected: a notifier built by hand lets every message through.
     */
    private CustomerMessageGuard guard = CustomerMessageGuard.permitAll();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGuard(CustomerMessageGuard guard) {
        this.guard = guard == null ? CustomerMessageGuard.permitAll() : guard;
    }

    @Async("notificationExecutor")
    public void notifyAddedToTenant(UUID userId, String tenantName) {
        if (userId == null) {
            return;
        }

        Optional<UserServiceClient.UserContact> contact = userServiceClient.getUserContact(userId);
        // getUserContact never returns null in prod (it's best-effort and
        // normalises every failure to Optional.empty), but guard anyway so a
        // stubbed/edge collaborator can't NPE this best-effort path.
        if (contact == null || contact.isEmpty()) {
            log.debug("Tenant-attach notification: no contact for userId={}; skipping", userId);
            return;
        }

        String emailAddress = contact.get().email();
        String phone = contact.get().phoneNumber();
        boolean hasEmail = emailAddress != null && !emailAddress.isBlank();
        boolean hasPhone = phone != null && !phone.isBlank();
        if (!hasEmail && !hasPhone) {
            // No email or phone on file — nothing to notify. Best-effort: skip.
            log.debug("Tenant-attach notification: no email or phone for userId={}; skipping", userId);
            return;
        }

        String message = buildMessage(contact.get().firstName(), tenantName);

        // Primary channel: email (the user is an onboarded business account).
        if (hasEmail) {
            try {
                email.sendEmail(emailAddress, buildSubject(tenantName), message, null);
                return;
            } catch (RuntimeException e) {
                log.warn("Tenant-attach email failed for userId={}, falling back to WhatsApp: {}",
                        userId, e.getMessage());
            }
        }

        if (!hasPhone) {
            // Email was the only channel and it failed — nothing left to try.
            log.warn("Tenant-attach notification: email failed and no phone on file for userId={}", userId);
            return;
        }

        if (!guard.permits(phone, CustomerMessageGuard.Kind.TENANT_MEMBER, null)) {
            return;
        }

        // Fallback channel: WhatsApp.
        try {
            whatsApp.sendCustomNotification(phone, message);
            return;
        } catch (RuntimeException e) {
            log.warn("Tenant-attach WhatsApp failed for {}, falling back to SMS: {}",
                    MsisdnMasking.mask(phone), e.getMessage());
        }

        // Last resort: SMS.
        try {
            sms.sendSms(phone, message, null);
        } catch (RuntimeException e) {
            log.warn("Tenant-attach notification failed on all channels for {}: {}",
                    MsisdnMasking.mask(phone), e.getMessage());
        }
    }

    /**
     * No apostrophe: the notification API charset-validates subjects and the
     * sanitizer can only rescue NON-ASCII characters. "You have been" reads the
     * same and cannot trip a stricter validator than the one we have observed.
     */
    private String buildSubject(String tenantName) {
        return "Your " + tenantLabel(tenantName) + " tenant account has been approved";
    }

    /**
     * Names the tenant and who approved it, rather than the vaguer "you have
     * been added to X". The recipient has just registered a business and is
     * waiting to hear whether it went through, so the message says exactly
     * that. Deliberately free of the characters the SMS gateway rejects
     * (! : / ? " * ;) so it reaches the phone as written.
     */
    private String buildMessage(String firstName, String tenantName) {
        String tenant = tenantLabel(tenantName);
        String greeting = (firstName == null || firstName.isBlank()) ? "" : "Hi " + firstName.trim() + ", ";
        if (greeting.isEmpty()) {
            // No name → capitalised standalone sentence.
            return "Your " + tenant + " tenant account has been created and approved by the "
                    + "InnBucks Foundry team.";
        }
        return greeting + "your " + tenant + " tenant account has been created and approved by the "
                + "InnBucks Foundry team.";
    }

    private String tenantLabel(String tenantName) {
        return (tenantName == null || tenantName.isBlank()) ? "a tenant" : tenantName.trim();
    }
}

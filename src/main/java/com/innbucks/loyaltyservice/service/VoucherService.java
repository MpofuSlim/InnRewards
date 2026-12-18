package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.security.VoucherSignatureCheck;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Tenant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherBatch;
import com.innbucks.loyaltyservice.entity.VoucherRedeemScope;
import com.innbucks.loyaltyservice.entity.VoucherRedemption;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.VoucherCodeGuessException;
import com.innbucks.loyaltyservice.integration.NotificationGateway;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.VoucherBatchRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.security.AccessPolicy;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.CryptoSigner;
import com.innbucks.loyaltyservice.security.PartnerVoucherCodes;
import com.innbucks.loyaltyservice.util.PersonNames;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import com.innbucks.loyaltyservice.util.AfterCommit;
import com.innbucks.loyaltyservice.util.VoucherCodes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional
@Slf4j
public class VoucherService {

    /** Redeem refusal for a code the check digit says was mistyped. Not a guess. */
    public static final String MISTYPED_CODE = "VOUCHER_CODE_MISTYPED";

    private final VoucherRepository vouchers;
    private final VoucherBatchRepository batches;
    private final VoucherRedemptionRepository redemptions;
    private final MerchantService merchants;
    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz;
    private final com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies;
    private final LoyaltyRuleRepository rules;
    private final LoyaltyUserRepository users;
    private final UserService userService;
    private final NotificationGateway notifications;
    private final FraudService fraud;
    private final com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics;
    private final com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier;
    private final CryptoSigner signer;
    private final ExchangeRateService fx;
    /** Platform fallback for voucher expiry when no rule sets one (V45). */
    private final int defaultValidityDays;
    /** Most vouchers one bulk issue may create ({@code loyalty.voucher.bulk-max-quantity}). */
    private final int bulkMaxQuantity;

    /** Bulk issue refusal: the quantity is over {@link #bulkMaxQuantity}. */
    public static final String BULK_QUANTITY_TOO_LARGE = "BULK_QUANTITY_TOO_LARGE";
    /** Codes per collision-check query; far under Postgres' bind-parameter limit. */
    private static final int CODE_CHECK_CHUNK = 1000;
    /** Rounds of regenerating colliding codes before giving up (as {@link #uniqueCode}). */
    private static final int CODE_ALLOCATION_ROUNDS = 8;

    /**
     * Carries REFUSED redemptions out to be recorded after this service's
     * transaction rolls back — see {@code VoucherRedemptionRejectedEvent} for why
     * an in-transaction insert (or a REQUIRES_NEW one) cannot do it.
     */
    private final org.springframework.context.ApplicationEventPublisher events;

    /**
     * This bean through its Spring proxy, so {@link #redeemIdempotent} can run
     * each attempt of a redemption in its OWN transaction. Null when the class is
     * built by hand (unit tests), where there is no proxy and no transaction to
     * start; the retry then calls straight through.
     */
    private final org.springframework.beans.factory.ObjectProvider<VoucherService> self;

    @org.springframework.beans.factory.annotation.Autowired
    public VoucherService(VoucherRepository vouchers,
                          VoucherBatchRepository batches,
                          VoucherRedemptionRepository redemptions,
                          MerchantService merchants,
                          com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz,
                          com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies,
                          LoyaltyRuleRepository rules,
                          LoyaltyUserRepository users,
                          UserService userService,
                          NotificationGateway notifications,
                          FraudService fraud,
                          com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics,
                          com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier,
                          LoyaltyProperties props,
                          ExchangeRateService fx,
                          org.springframework.context.ApplicationEventPublisher events,
                          org.springframework.beans.factory.ObjectProvider<VoucherService> self) {
        this.self = self;
        this.events = events;
        this.vouchers = vouchers;
        this.batches = batches;
        this.redemptions = redemptions;
        this.merchants = merchants;
        this.merchantAuthz = merchantAuthz;
        this.supportedCurrencies = supportedCurrencies;
        this.rules = rules;
        this.users = users;
        this.userService = userService;
        this.notifications = notifications;
        this.fraud = fraud;
        this.metrics = metrics;
        this.memberNotifier = memberNotifier;
        this.signer = new CryptoSigner(props.voucher().secret());
        this.signatureCheck = new VoucherSignatureCheck(props.voucher().secret(), LEGACY_PLACEHOLDER_SECRET, null);
        this.fx = fx;
        this.defaultValidityDays = props.voucher().defaultValidityDays();
        int cap = props.voucher().bulkMaxQuantity();
        this.bulkMaxQuantity = cap > 0 ? cap : LoyaltyProperties.Voucher.DEFAULT_BULK_MAX_QUANTITY;
    }

    /** Without the self proxy — for code that builds the service by hand (unit tests). */
    public VoucherService(VoucherRepository vouchers,
                          VoucherBatchRepository batches,
                          VoucherRedemptionRepository redemptions,
                          MerchantService merchants,
                          com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz,
                          com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies,
                          LoyaltyRuleRepository rules,
                          LoyaltyUserRepository users,
                          UserService userService,
                          NotificationGateway notifications,
                          FraudService fraud,
                          com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics,
                          com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier,
                          LoyaltyProperties props,
                          ExchangeRateService fx,
                          org.springframework.context.ApplicationEventPublisher events) {
        this(vouchers, batches, redemptions, merchants, merchantAuthz, supportedCurrencies, rules, users,
                userService, notifications, fraud, metrics, memberNotifier, props, fx, events, null);
    }

    public Dtos.VoucherResponse issue(UUID tenantId, Dtos.IssueVoucherRequest req) {
        // The runtime off-switch and the tenant suspension (2026-12-18, "Kill
        // switches that act"), before anything is read or written.
        killSwitches.require(KillSwitches.Feature.VOUCHER_ISSUE);
        killSwitches.requireTenantOpen(tenantId);
        // Object-level authz replaces the retired template's tenant check, and
        // is STRICTER than what it replaces: the template was only ever
        // tenant-scoped, so a MERCHANT_ADMIN could issue from a sibling
        // merchant's template. Now the caller must administer the issuing
        // merchant (SUPER_ADMIN bypasses; SHOP_ADMIN is pinned by the JWT
        // claim CallerDetails already merged over the body value).
        Merchant merchant = merchantAuthz.requireCallerAdministersMerchant(
                tenantId, CallerDetails.resolveMerchantId(req.merchantId()));
        requireNotEscrow(merchant);
        int usageLimit = resolveUsageLimit(req.voucherType(), req.usageLimit());
        // The sender is whoever the request NAMES, or nobody. There is
        // deliberately no fallback to the caller's own JWT phone.
        //
        // It used to fall back, on the reasoning that "a customer gifting from
        // the app gets their confirmation copy without restating their number".
        // A CUSTOMER cannot reach this endpoint — it is
        // MERCHANT_ADMIN/SHOP_ADMIN/SUPER_ADMIN only, as is the purchase-order
        // path — so that case was unreachable and the fallback resolved to a
        // STAFF phone every single time. The real flow is a customer at a till:
        // the cashier types the customer's number as the sender and the
        // recipient's as the assignee. Defaulting sent the sender copy — which
        // CONTAINS THE VOUCHER CODE — to the cashier's own handset, for a gift
        // between two other people.
        //
        // The caller's identity is already recorded, in the right place:
        // createVoucher stamps issuer_phone/issuer_user_id/issuer_email from the
        // JWT. Sender is PRESENTATION ("Tawanda sent you a voucher"), issuer is
        // AUDIT ("this cashier issued it"). Collapsing the two is exactly the
        // confusion V46 introduced the separate columns to avoid.
        // FC-82: both names go out in a message from InnBucks' own sender, so
        // they follow the partner API's rule (no link, a length cap).
        PersonNames.Check names = PersonNames.check();
        String assigneeName = names.clean("assigneeName", req.assigneeName());
        String senderName = names.clean("senderName", req.senderName());
        names.throwIfInvalid();
        // A typed recipient must be a local mobile (2026-12-16): the code is
        // texted to it, and this endpoint used to message any number in the
        // world. Portal only: a paid purchase order's issue (issueFromOrder) is
        // never refused after the money moved; its message is skipped instead
        // (CustomerMessageGuard). Before anything is written.
        if (req.assigneePhone() != null && !req.assigneePhone().isBlank()) {
            userService.normalizeLocalMobile(req.assigneePhone(), UserService.VOUCHER_RECIPIENT_NOT_LOCAL_MOBILE);
        }
        Voucher v = createVoucher(tenantId, merchant, null,
                req.assignedUserId(), req.assigneePhone(), assigneeName,
                senderName, req.senderPhone(),
                req.deliveryChannel(), req.campaignSource(), req.value(), req.currency(),
                voucherTypeOrDefault(req.voucherType()), usageLimit);
        return finishIssue(v);
    }

    /** Refusal code for a purchase order naming a recipient account this program does not have. */
    public static final String UNKNOWN_RECIPIENT = "UNKNOWN_RECIPIENT";

    /**
     * The recipient a purchase order names, checked at CREATE the way
     * {@code createVoucher} will check it at issue (FC-82), so an order a
     * customer can pay is an order that can be issued. Before this the order
     * took any {@code assignedUserId} and any {@code assigneePhone}, and the
     * payment's confirmation then failed at issue (404 user, CROSS_TENANT, or
     * BAD_PHONE) and rolled back: the customer's money had moved and the order
     * sat on payment-service's operator queue.
     *
     * <ul>
     *   <li>an {@code assignedUserId} must be a loyalty account of THIS tenant:
     *       {@code 400 UNKNOWN_RECIPIENT} otherwise, one answer for a missing
     *       account and another tenant's (no oracle);</li>
     *   <li>an {@code assigneePhone} must be a phone number valid for the cell:
     *       {@code 400 BAD_PHONE} (the code issue itself answers with), whether
     *       or not an account is named beside it, because the message goes to
     *       the phone.</li>
     * </ul>
     * Naming neither is still allowed (an unassigned voucher, as issue allows).
     * Reads only; creates nothing.
     */
    public void requireIssuableRecipient(UUID tenantId, UUID assignedUserId, String assigneePhone) {
        if (assigneePhone != null && !assigneePhone.isBlank()) {
            userService.normalizePhone(assigneePhone);
        }
        if (assignedUserId != null) {
            boolean inTenant = users.findById(assignedUserId)
                    .map(u -> tenantId.equals(u.getTenantId()))
                    .orElse(false);
            if (!inTenant) {
                throw LoyaltyException.badRequest(UNKNOWN_RECIPIENT,
                        "There is no customer with this assignedUserId in this program. "
                                + "Give the recipient's phone number instead.");
            }
        }
    }

    /**
     * Every phone a purchase order's recipient can be reached on (FC-82): the
     * {@code assigneePhone} it names, and the phone of the {@code assignedUserId}
     * it names (in this tenant). The off-system confirmation guards
     * (SELF_CONFIRM, STAFF_RECIPIENT) compare all of them, because a voucher
     * named only by account carries that account's phone once issued. Never
     * throws; an unknown account contributes nothing.
     */
    public java.util.List<String> recipientPhones(UUID tenantId, UUID assignedUserId, String assigneePhone) {
        java.util.List<String> phones = new ArrayList<>(2);
        if (assigneePhone != null && !assigneePhone.isBlank()) {
            phones.add(assigneePhone);
        }
        if (assignedUserId != null) {
            users.findById(assignedUserId)
                    .filter(u -> tenantId.equals(u.getTenantId()))
                    .map(LoyaltyUser::getPhoneNumber)
                    .filter(p -> !p.isBlank())
                    .ifPresent(phones::add);
        }
        return phones;
    }

    /**
     * A voucher someone issues to THEMSELVES carries their name and number as
     * both sender and recipient (owner decision, 2026-09-30: "if I issue to
     * myself my name should appear twice"). It used to be refused
     * ({@code SENDER_IS_RECIPIENT}) because the recipient's message then read
     * "Hi Tawanda, Tawanda Mpofu sent you a voucher"; that was a wording
     * problem, fixed where the words are made: {@code NotificationGateway}
     * treats a sender phone equal to the holder's as "your voucher is ready",
     * and {@link #finishIssue} sends one message, not two.
     */
    public static boolean isSelfIssued(String senderPhone, String holderPhone) {
        if (senderPhone == null || senderPhone.isBlank() || holderPhone == null || holderPhone.isBlank()) {
            return false;
        }
        String a = senderPhone.replaceAll("[^0-9]", "");
        String b = holderPhone.replaceAll("[^0-9]", "");
        return !a.isEmpty() && a.equals(b);
    }

    /**
     * The sender phone as stored: canonical E.164 when it parses (so reports
     * show one spelling, and "is this the holder?" is a plain comparison),
     * else as typed — a sender number was never validated and is never
     * refused. Null for blank.
     */
    private String canonicalSenderPhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            String normalized = userService.normalizePhone(raw);
            if (normalized != null) {
                return normalized;
            }
        } catch (RuntimeException notAPhone) {
            // stored as typed
        }
        return raw.strip();
    }

    /** Whether two phones name the same number, compared canonically
     *  ({@code 0782…} equals {@code +263782…}). False when either is blank. */
    public boolean samePhone(String a, String b) {
        String left = comparablePhone(a);
        return left != null && left.equals(comparablePhone(b));
    }

    /** Canonical E.164 when the number parses, else the digits as typed (a
     *  sender phone was never validated, so it may not). Null for blank. */
    private String comparablePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            String normalized = userService.normalizePhone(raw);
            if (normalized != null) {
                return normalized;
            }
        } catch (RuntimeException notAPhone) {
            // fall through to the literal comparison
        }
        return raw.replaceAll("[^0-9+]", "");
    }

    /**
     * Issue the voucher a PAID purchase order describes (V47). The caller —
     * payment-service's S2S confirm, or the staff cash confirmation — has
     * already established that the money is in; authz was enforced when the
     * order was CREATED, so there is no caller check here (the S2S path has
     * no caller at all). Fees, FX freeze, expiry-from-rules and both
     * notifications ride the ordinary issue path unchanged.
     */
    public Dtos.VoucherResponse issueFromOrder(
            com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder order) {
        Merchant merchant = merchants.requireMerchant(order.getTenantId(), order.getMerchantId());
        Voucher v = createVoucher(order.getTenantId(), merchant, null,
                order.getAssignedUserId(), order.getAssigneePhone(), order.getAssigneeName(),
                order.getSenderName(), order.getSenderPhone(),
                order.getDeliveryChannel(), order.getCampaignSource(),
                order.getAmount(), order.getCurrency(),
                order.getVoucherType(), order.getUsageLimit());
        // The confirm has no useful caller JWT (S2S, or a cashier who is not
        // the issuer) — replace the CallerDetails stamps with the identity
        // snapshotted when the order was created.
        v.setShopId(order.getShopId());
        v.setIssuerUserId(order.getIssuerUserId());
        v.setIssuerPhone(order.getIssuerPhone());
        v.setIssuerEmail(order.getIssuerEmail());
        // A partner order's voucher is redeemable through that partner only (V62).
        v.setPartnerId(order.getPartnerId());
        // The partner may have asked for its own validity (V65), counted from issue.
        if (order.getValidityDays() != null) {
            v.setExpiresAt(v.getIssuedAt().plus(order.getValidityDays(), ChronoUnit.DAYS));
        }
        // ... and whether it is spent in one go (V66).
        v.setSingleRedemption(order.isSingleRedemption());
        // ... and where else it can be used (V68), before the message names them.
        v.setRedeemableMerchantIds(order.getRedeemableMerchantIds());
        return finishIssue(v);
    }

    /**
     * Flow 2 (V69): the agent's payment for a code is CONFIRMED, so the voucher
     * is created and spent in one go, in the caller's transaction. It takes the
     * code the customer has held since generate, is worth what was paid, and is
     * REDEEMED at once with one full use at the issuer. That use is already
     * settled: the payment went from the agent straight to the merchant, so
     * nothing is ever paid out of holding for it.
     *
     * <p>No message: the order asked for none (channel NONE), and the caller
     * tells the customer that the payment arrived. The issue and the use are
     * billed like any other voucher's, in the period the payment confirmed.
     */
    public VoucherRedemption issueAndSpendAtRedeem(com.innbucks.loyaltyservice.entity.VoucherPurchaseOrder order,
                                                   PartnerRedeemScope scope, String reference, String paymentRef) {
        if (!order.isPayAtRedeem() || order.getReservedCode() == null) {
            throw new IllegalStateException("not a Flow 2 order: " + order.getId());
        }
        Merchant merchant = merchants.requireMerchant(order.getTenantId(), order.getMerchantId());
        Voucher v = createVoucher(order.getTenantId(), merchant, null,
                order.getAssignedUserId(), order.getAssigneePhone(), order.getAssigneeName(),
                null, null, Voucher.DeliveryChannel.NONE, order.getCampaignSource(),
                order.getAmount(), order.getCurrency(), order.getVoucherType(), order.getUsageLimit());
        v.setCode(order.getReservedCode());
        v.setSignature(signer.sign(signPayload(order.getTenantId(), null, order.getReservedCode())));
        v.setShopId(null);
        v.setIssuerUserId(order.getIssuerUserId());
        v.setIssuerPhone(order.getIssuerPhone());
        v.setIssuerEmail(order.getIssuerEmail());
        v.setPartnerId(order.getPartnerId());
        v.setSingleRedemption(true);
        v.setRedeemableMerchantIds(null);
        v.setExpiresAt(order.getExpiresAt());
        Instant now = Instant.now();
        v.setRemainingBalance(BigDecimal.ZERO.setScale(4, java.math.RoundingMode.UNNECESSARY));
        v.setUsesRemaining(0);
        v.setStatus(Voucher.Status.REDEEMED);
        v.setRedeemedAt(now);
        vouchers.saveAndFlush(v);
        metrics.incVouchersIssued();

        Dtos.RedeemVoucherRequest req = new Dtos.RedeemVoucherRequest(order.getMerchantId(), v.getCode(), null,
                null, null, null, order.getAmount(), reference);
        VoucherRedemption r = recordSuccessfulUse(v, order.getMerchantId(), req, reference,
                order.getAmount().setScale(4, java.math.RoundingMode.HALF_UP), v.getBaseValue(),
                BigDecimal.ZERO.setScale(4, java.math.RoundingMode.UNNECESSARY), true, scope);
        r.setSettlementStatus(VoucherRedemption.SettlementStatus.SETTLED);
        r.setSettlementRef(paymentRef == null ? null
                : paymentRef.length() <= 100 ? paymentRef : paymentRef.substring(0, 100));
        r.setSettledAt(now);
        redemptions.save(r);
        metrics.incVouchersRedeemed();
        return r;
    }

    /** Refusal code for creating or moving a voucher of an escrow merchant off the partner API. */
    public static final String ESCROW_MERCHANT = "ESCROW_MERCHANT";

    /**
     * An escrow merchant's vouchers exist only once their value is in holding,
     * through its partner (V62). A free issue would create one with nothing
     * behind it, so it is refused, whoever asks.
     */
    public static void requireNotEscrow(Merchant merchant) {
        if (merchant.isEscrowMode()) {
            throw LoyaltyException.conflict(ESCROW_MERCHANT,
                    "This merchant's vouchers are created only through its partner, once paid for.");
        }
    }

    /**
     * Whether a voucher issued now for this merchant would expire. A partner
     * voucher's value is held until used, so one that never expires would hold
     * money for ever: the partner generate refuses when this is false.
     */
    public boolean wouldExpire(UUID tenantId, Merchant merchant) {
        return resolveExpiry(tenantId, merchant) != null;
    }

    /** The shared issue tail: persist, stamp the dispatch attempt, both
     *  notifications (recipient delivery + V46 sender copy), metrics. */
    private Dtos.VoucherResponse finishIssue(Voucher v) {
        vouchers.save(v);
        // Stamp WHEN dispatch was attempted, on THIS thread (before the async
        // hand-off reads the entity on the executor thread). The status is NOT
        // touched: a freshly issued voucher is ISSUED and stays ISSUED until
        // someone opens or spends it (V48 — see Voucher.Status). The send runs
        // off the request thread so a slow gateway never blocks issuance, which
        // is exactly why a status flip here could never have meant "received".
        String recipientPhone = holderPhone(v);
        // Stamp only when a send is genuinely about to be attempted — the same
        // two conditions NotificationGateway.deliver applies. Two changes here:
        //
        //  * an ABSENT channel now stamps, because it now delivers (the enum
        //    never routed anything, so omitting it can no longer mean "do not
        //    contact the customer" — see NotificationGateway.deliver); and
        //  * a voucher with NO reachable phone no longer stamps. It never
        //    should have: the gateway returns early on a blank phone, logging
        //    "still issued", while this column asserted a dispatch. That is the
        //    exact lie V48 retired the DELIVERED status for, surviving one
        //    field over. `deliveredAt` means "dispatch was ATTEMPTED at T" and
        //    now only says so when one was.
        boolean willAttemptSend = v.getDeliveryChannel() != Voucher.DeliveryChannel.NONE
                && recipientPhone != null && !recipientPhone.isBlank();
        if (willAttemptSend) {
            v.setDeliveredAt(Instant.now());
        }
        // Both sends are handed off only once this transaction COMMITS
        // (AfterCommit): on the purchase-order confirm this runs under the
        // order's row lock, and a confirm that then rolls back (so the voucher
        // never exists) must not have messaged anyone a code.
        //
        // Sender's confirmation copy (V46): "we should both get the WhatsApp
        // messages". Issue-path ONLY — the transfer path rotates the code and
        // deliberately redacts it from the sender, so a sender copy there would
        // defeat the rotation. Skipped when sender and recipient are the same
        // phone (self-issue): one message, not two identical ones.
        String stampedSenderPhone = v.getSenderPhone();
        boolean sendSenderCopy = stampedSenderPhone != null
                && !isSelfIssued(stampedSenderPhone, recipientPhone);
        AfterCommit.run(() -> {
            notifications.deliver(v, recipientPhone);
            if (sendSenderCopy) {
                notifications.deliverSenderCopy(v, stampedSenderPhone);
            }
        });
        metrics.incVouchersIssued();
        return toResponse(v);
    }

    public List<Dtos.VoucherResponse> issueBulk(UUID tenantId, Dtos.BulkIssueRequest req) {
        killSwitches.require(KillSwitches.Feature.VOUCHER_ISSUE);
        killSwitches.requireTenantOpen(tenantId);
        Merchant merchant = merchantAuthz.requireCallerAdministersMerchant(
                tenantId, CallerDetails.resolveMerchantId(req.merchantId()));
        requireNotEscrow(merchant);
        // Capped in the service, not with @Max, because the cap is per-cell
        // config. One request is one transaction: without a cap a single call
        // could hold a pod and a connection for as long as it took.
        if (req.quantity() > bulkMaxQuantity) {
            throw LoyaltyException.badRequest(BULK_QUANTITY_TOO_LARGE,
                    "A bulk issue can create at most " + bulkMaxQuantity
                            + " vouchers. Split the batch into requests of " + bulkMaxQuantity + " or fewer.");
        }
        int usageLimit = resolveUsageLimit(req.voucherType(), req.usageLimit());
        Voucher.VoucherType type = voucherTypeOrDefault(req.voucherType());
        // Everything every voucher in the batch shares is resolved ONCE: the
        // currency, the frozen FX rate and the expiry. They used to be looked
        // up per voucher, and every lookup auto-flushed the vouchers created so
        // far — work that grew with the square of the quantity.
        IssueTerms terms = resolveTerms(tenantId, merchant, req.value(), req.currency());
        VoucherBatch batch = new VoucherBatch();
        batch.setTenantId(tenantId);
        batch.setQuantity(req.quantity());
        batch.setCampaign(req.campaign());
        batches.save(batch);

        List<Dtos.VoucherResponse> result = new ArrayList<>(req.quantity());
        // One collision query for the whole batch instead of one per voucher.
        // The vouchers are then only persisted, with no query in between, so
        // the inserts go out in JDBC batches at commit.
        for (String code : allocateUniqueCodes(req.quantity())) {
            // No sender identity on bulk: it is unassigned campaign stock, and a
            // per-voucher sender confirmation would message one phone `quantity`
            // times over.
            Voucher v = buildVoucher(tenantId, merchant, batch.getId(),
                    null, null, null, null, null, req.deliveryChannel(),
                    req.campaign(), req.value(), type, usageLimit, terms, code);
            vouchers.save(v);
            result.add(toResponse(v));
        }
        metrics.incVouchersIssued(req.quantity());
        return result;
    }

    /**
     * What every voucher of one voucher list (V73) shares, resolved ONCE before
     * any line is issued: the currency (allowlist, fail closed), a converter
     * holding the ONE exchange rate in force (so {@code NO_FX_RATE} refuses the
     * whole list up front), the expiry from rules, and the redeem scope and
     * exclusions. Everything /issue resolves per voucher, a list resolves per
     * list, so its lines cannot disagree and no line costs a query.
     */
    public record ListTerms(String currency,
                            java.util.function.Function<BigDecimal, ExchangeRateService.Conversion> toBase,
                            Instant expiresAt, VoucherRedeemScope redeemScope,
                            java.util.List<UUID> excludedMerchantIds) {
    }

    /** One line of a voucher list: who gets a voucher, and for how much. */
    public record ListRecipient(UUID assignedUserId, String phone, String name, BigDecimal amount) {
    }

    /**
     * Resolves a voucher list's {@link ListTerms}, refusing exactly what /issue
     * refuses about the money: an unsupported currency, a non-USD currency with
     * no rate in force. Run before the file is read.
     */
    public ListTerms prepareListTerms(UUID tenantId, Merchant merchant, String currency) {
        requireNotEscrow(merchant);
        String resolvedCurrency = resolveCurrency(merchant, currency);
        java.util.function.Function<BigDecimal, ExchangeRateService.Conversion> toBase =
                fx.toBaseConverter(tenantId, resolvedCurrency);
        java.util.List<LoyaltyRule> applicable =
                rules.findApplicable(tenantId, merchant.getId(), TransactionType.PURCHASE);
        Instant now = Instant.now();
        return new ListTerms(resolvedCurrency, toBase, resolveExpiry(applicable, now),
                resolveScope(tenantId, merchant),
                EffectiveFees.resolveVoucherExclusions(applicable, now));
    }

    /**
     * Issues one SINGLE_USE voucher per list line (V73), in line order, through
     * the same {@code buildVoucher} as /issue: signed per code, the USD worth
     * frozen at the list's one rate, expiry and scope from rules, the issuer
     * stamped from the caller's JWT, the sender (presentation) from the list.
     *
     * <p>What it deliberately does NOT do, unlike {@link #finishIssue}:
     * <ul>
     *   <li>hand the message to the drop-and-count {@code notificationExecutor}.
     *       The list's own delivery queue sends it, paced and retried, and
     *       records each outcome on the line;</li>
     *   <li>send a sender copy. One sender on every line would be messaged once
     *       per line, the same reason bulk stock has none;</li>
     *   <li>stamp {@code deliveredAt}: the queue stamps it at the first real
     *       attempt;</li>
     *   <li>set {@code batchId}: the voucher report's {@code bulk} filter keeps
     *       meaning /issue-bulk stock only.</li>
     * </ul>
     *
     * <p>Codes are allocated in one query for the whole list and the vouchers
     * are only persisted inside the loop, so the inserts batch and no query
     * runs per line (the bulk-issue lesson).
     */
    public List<Voucher> issueForList(UUID tenantId, Merchant merchant, ListTerms terms,
                                      String senderName, String senderPhone,
                                      List<ListRecipient> recipients) {
        List<Voucher> issued = new ArrayList<>(recipients.size());
        java.util.Iterator<String> codes = allocateUniqueCodes(recipients.size()).iterator();
        for (ListRecipient r : recipients) {
            requirePositiveValue(r.amount());
            IssueTerms one = new IssueTerms(terms.currency(), terms.toBase().apply(r.amount()),
                    terms.expiresAt(), terms.redeemScope(), terms.excludedMerchantIds());
            Voucher v = buildVoucher(tenantId, merchant, null, r.assignedUserId(), r.phone(), r.name(),
                    senderName, senderPhone, null, null, r.amount(), Voucher.VoucherType.SINGLE_USE, 1,
                    one, codes.next());
            vouchers.save(v);
            issued.add(v);
        }
        metrics.incVouchersIssued(recipients.size());
        return issued;
    }

    /** Absent means SINGLE_USE — the overwhelmingly common case.
     *  Package-visible: VoucherPurchaseService applies the same default. */
    static Voucher.VoucherType voucherTypeOrDefault(Voucher.VoucherType type) {
        return type == null ? Voucher.VoucherType.SINGLE_USE : type;
    }

    /**
     * A voucher is worth its face value ONCE IN TOTAL. Every issue path
     * resolves through here, so this is where that rule is enforced.
     *
     * <p><b>MULTI_USE is retired (owner decision, 2026-09-18) and issuing one is
     * refused.</b> It never had money semantics that worked: {@code value} was a
     * face amount and {@code usesRemaining} a bare counter, with no remaining
     * balance anywhere, so the redeem response handed the till the FULL face
     * value on every use — a "$5, three uses" voucher was worth $5 three times
     * over. Asked which way to resolve it, the owner's answer was that a $5
     * voucher hands over $5 once.
     *
     * <p><b>V61 then gave every voucher a balance</b> (owner decision,
     * 2026-10-21): one voucher can be spent in several partial uses, down to
     * zero. That is money counted, not uses, so it does not revive MULTI_USE and
     * {@code usageLimit} still has exactly one legal value.
     *
     * <p>Refused, not silently downgraded to one use: a caller asking for three
     * uses has priced something, and quietly giving them one is the kind of
     * change that surfaces at a till. {@code MULTI_USE_RETIRED} names it.
     *
     * <p>Package-visible: VoucherPurchaseService runs the same contract at order
     * creation, so a purchase never snapshots a request issue would refuse.
     */
    static int resolveUsageLimit(Voucher.VoucherType type, Integer usageLimit) {
        if (voucherTypeOrDefault(type) == Voucher.VoucherType.MULTI_USE) {
            throw LoyaltyException.badRequest("MULTI_USE_RETIRED",
                    "Multi-use vouchers are no longer issued — a voucher holds its face value "
                            + "as a balance that can be spent across several uses. Issue it as "
                            + "SINGLE_USE, or issue several vouchers.");
        }
        if (usageLimit != null && usageLimit != 1) {
            throw LoyaltyException.badRequest("USAGE_LIMIT_CONFLICT",
                    "usageLimit is retired — a voucher is spent by its balance, not a count of uses. "
                            + "Omit usageLimit or send 1.");
        }
        return 1;
    }

    /**
     * WHOSE voucher this is, as a phone number: the explicit assignee phone,
     * else the assigned LoyaltyUser's phone. Null when the voucher has no holder
     * at all (bulk / unassigned stock) — the delivery gateway then just logs and
     * skips. Best-effort resolution; never throws.
     *
     * <p><b>This is the ONE definition of the holder, and it has to be</b>, which
     * is why it is no longer named for delivery. It used to be consulted only
     * when choosing where to send the code, while the two ownership checks
     * ({@code doRedeem}'s assignee branch and {@link #callerMayMarkViewed})
     * compared the caller against the raw {@code assigneePhone} column — and the
     * two disagree about what counts as "no phone". This method treats a BLANK
     * phone as absent and falls back to the assigned user's number; a bare column
     * comparison does not. So a voucher issued with an explicitly blank
     * {@code assigneePhone} alongside an {@code assignedUserId} was DELIVERED to
     * that user and then refused to that same user, the check comparing their
     * live phone claim against {@code ""}.
     *
     * <p>{@code createVoucher} now normalises blank to absent, so no new row can
     * take that shape; this resolution is what covers rows already written that
     * way, and any legacy row with a genuinely null phone. Resolve the holder the
     * same way everywhere, or the person who receives a voucher is not the person
     * allowed to spend it.
     */
    String holderPhone(Voucher v) {
        if (v.getAssigneePhone() != null && !v.getAssigneePhone().isBlank()) {
            return v.getAssigneePhone();
        }
        if (v.getAssignedUserId() != null) {
            return users.findById(v.getAssignedUserId())
                    .map(LoyaltyUser::getPhoneNumber)
                    .orElse(null);
        }
        return null;
    }

    /**
     * Is this voucher's holder under a fraud hold: its phone held (V82), or its
     * account in the voucher's tenant BLOCKED from before V82? False for bulk
     * stock, which has no holder.
     */
    private boolean holderUnderFraudHold(Voucher v) {
        return userService.isPhoneHeld(holderPhone(v))
                || holderAccount(v).map(u -> u.getStatus() == LoyaltyUser.Status.BLOCKED).orElse(false);
    }

    /**
     * The loyalty account that HOLDS this voucher, resolved from the voucher
     * itself — never from a request field.
     *
     * <p><b>Why this exists.</b> The BLOCKED / registration gates on redeem used
     * to run against {@code RedeemVoucherRequest.userId}: a nullable, unvalidated
     * body field that was never compared to the voucher's own holder. That made
     * both gates opt-in for the caller — a till posting only the code performed
     * no account checks at all, so a blocked holder's voucher and an unregistered
     * holder's voucher both redeemed cleanly — and satisfiable by naming any
     * unrelated ACTIVE account. The voucher already knows whose it is.
     *
     * <p>Empty when the voucher has no holder (bulk stock), which is a real
     * answer: there is no account to check, and campaign stock redeemed at a till
     * is exactly the case that must keep working. Empty too when the holder's
     * phone has no projection in this tenant — the voucher is still valid, and
     * inventing a refusal from a missing row would strand it.
     */
    private java.util.Optional<LoyaltyUser> holderAccount(Voucher v) {
        // PRECEDENCE MUST MATCH holderPhone's, exactly. The first draft of this
        // method preferred assignedUserId while holderPhone prefers the assignee
        // phone, and on a voucher carrying BOTH — which the issue API allows,
        // without cross-validating that they name the same person — the
        // ownership check then admitted the phone's owner while this gate
        // inspected the id's owner. That re-opens, for that shape, the very gate
        // this exists to close: the admitted holder's own account is never
        // consulted. Whatever order is chosen, one order.
        if (v.getAssigneePhone() != null && !v.getAssigneePhone().isBlank()) {
            return users.findByTenantIdAndPhoneNumber(v.getTenantId(), v.getAssigneePhone());
        }
        if (v.getAssignedUserId() != null) {
            // Tenant-checked: a voucher must never reach across tenants for the
            // account whose status decides whether it may be spent. Belt and
            // braces — createVoucher already refuses a cross-tenant
            // assignedUserId — but this is the gate, so it re-checks.
            return users.findById(v.getAssignedUserId())
                    .filter(u -> u.getTenantId().equals(v.getTenantId()));
        }
        return java.util.Optional.empty();
    }

    private Voucher createVoucher(UUID tenantId, Merchant merchant, UUID batchId,
                                  UUID assignedUserId, String assigneePhone, String assigneeName,
                                  String senderName, String senderPhone,
                                  Voucher.DeliveryChannel channel, String campaign,
                                  BigDecimal value, String currency,
                                  Voucher.VoucherType type, int usageLimit) {
        requirePositiveValue(value);
        String resolvedCurrency = resolveCurrency(merchant, currency);
        if (assignedUserId != null) {
            LoyaltyUser u = users.findById(assignedUserId)
                    .orElseThrow(() -> LoyaltyException.notFound("user"));
            if (!u.getTenantId().equals(tenantId)) {
                throw LoyaltyException.forbidden("CROSS_TENANT", "user belongs to a different tenant");
            }
            // BLANK counts as absent, not as a phone. This tested `== null`
            // only, so an explicitly blank assigneePhone ("" or " ") survived
            // into the row — and then every consumer disagreed about it:
            // holderPhone treats blank as absent and falls back to this user's
            // number (so the code was DELIVERED to them), while the ownership
            // check compared a live phone claim against the blank string and
            // refused the voucher to that same person. Normalising here is the
            // fix at the source; resolving the holder through holderPhone is the
            // fix for rows already written this way.
            if (assigneePhone == null || assigneePhone.isBlank()) assigneePhone = u.getPhoneNumber();
            // assigneeName is supplied by caller — loyalty-service does not
            // duplicate identity from user-service.
        } else if (assigneePhone != null && !assigneePhone.isBlank()) {
            // Phone-only path: auto-enrol a PENDING LoyaltyUser so the voucher
            // is linked to a real row from issue time. The promote-on-registration
            // webhook can then flip the user to ACTIVE without scanning vouchers
            // for unmatched phones.
            LoyaltyUser pending = userService.findOrCreatePending(tenantId, assigneePhone, merchant.getId());
            assignedUserId = pending.getId();
            // Store the canonical E.164 the LoyaltyUser now holds, not the raw
            // caller spelling, so voucher.assignee_phone + delivery both align.
            assigneePhone = pending.getPhoneNumber();
        }

        String code = uniqueCode();
        IssueTerms terms = termsFor(tenantId, merchant, value, resolvedCurrency);
        return buildVoucher(tenantId, merchant, batchId, assignedUserId, assigneePhone, assigneeName,
                senderName, senderPhone, channel, campaign, value, type, usageLimit, terms, code);
    }

    /**
     * What every voucher of one issue shares, resolved before any is built:
     * the currency, the USD worth frozen at the in-force rate, and the expiry.
     * Bulk issue resolves it once for the whole batch.
     */
    private record IssueTerms(String currency, ExchangeRateService.Conversion base, Instant expiresAt,
                              VoucherRedeemScope redeemScope, java.util.List<UUID> excludedMerchantIds) {
    }

    private IssueTerms resolveTerms(UUID tenantId, Merchant merchant, BigDecimal value, String currency) {
        requirePositiveValue(value);
        return termsFor(tenantId, merchant, value, resolveCurrency(merchant, currency));
    }

    /**
     * Builds the terms every voucher of one issue shares, from a SINGLE rules
     * read: the expiry and the brand exclusions both resolve from it, so a bulk
     * batch pays for it once (the quadratic-cost lesson) and the two can never
     * disagree about which rules were in force.
     */
    private IssueTerms termsFor(UUID tenantId, Merchant merchant, BigDecimal value, String resolvedCurrency) {
        java.util.List<LoyaltyRule> applicable =
                rules.findApplicable(tenantId, merchant.getId(), TransactionType.PURCHASE);
        Instant now = Instant.now();
        return new IssueTerms(resolvedCurrency,
                fx.toBaseWithRate(tenantId, value, resolvedCurrency),
                resolveExpiry(applicable, now),
                resolveScope(tenantId, merchant),
                EffectiveFees.resolveVoucherExclusions(applicable, now));
    }

    /**
     * The scope a voucher issued now carries (V72), read ONCE and frozen onto
     * the row. Two merchants never get BRAND whatever the tenant says:
     *
     * <ul>
     *   <li>an ESCROW merchant's vouchers are the partner's to fund and settle,
     *       so widening them would put value in circulation that no funding leg
     *       paid into holding;</li>
     *   <li>a cell with no TenantRepository wired (a VoucherService built by
     *       hand in a unit test) issues merchant-scoped, exactly as before V72.</li>
     * </ul>
     */
    private VoucherRedeemScope resolveScope(UUID tenantId, Merchant merchant) {
        if (merchant.isEscrowMode() || tenants == null) {
            return VoucherRedeemScope.MERCHANT;
        }
        return tenants.findById(tenantId)
                .map(Tenant::getVoucherRedeemScope)
                .orElse(VoucherRedeemScope.MERCHANT);
    }

    private com.innbucks.loyaltyservice.repository.TenantRepository tenants;

    /** Setter-injected so a VoucherService built by hand in a unit test issues merchant-scoped. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTenants(com.innbucks.loyaltyservice.repository.TenantRepository tenants) {
        this.tenants = tenants;
    }

    private static void requirePositiveValue(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            // Defence-in-depth behind the DTO @NotNull @Positive — a voucher's
            // face value is always money now (V45), so a missing or
            // non-positive one is never issuable.
            throw LoyaltyException.badRequest("MISSING_VALUE",
                    "A voucher's face value must be a positive amount.");
        }
    }

    /**
     * Fail closed on currency, like every other write entry point that accepts
     * or defaults one: absent inherits the merchant's currency, anything
     * outside the cell's allowlist is refused.
     */
    private String resolveCurrency(Merchant merchant, String currency) {
        return supportedCurrencies.requireSupported(
                currency != null && !currency.isBlank() ? currency : merchant.getCurrency());
    }

    /**
     * Expiry is commercial config now (V45): merchant rule → tenant's global
     * rule → the platform default. Resolved per issue so a rule change applies
     * to the NEXT voucher, never retroactively. Null means no expiry.
     */
    private Instant resolveExpiry(UUID tenantId, Merchant merchant) {
        return resolveExpiry(rules.findApplicable(tenantId, merchant.getId(), TransactionType.PURCHASE),
                Instant.now());
    }

    /**
     * The expiry from rules already read. One {@code now} for the window filter
     * AND the deadline, where the two-argument form read the clock twice.
     */
    private Instant resolveExpiry(java.util.List<LoyaltyRule> applicable, Instant now) {
        int validity = EffectiveFees.resolveVoucherValidityDays(applicable, now, defaultValidityDays);
        return validity > 0 ? now.plus(validity, ChronoUnit.DAYS) : null;
    }

    private Voucher buildVoucher(UUID tenantId, Merchant merchant, UUID batchId,
                                 UUID assignedUserId, String assigneePhone, String assigneeName,
                                 String senderName, String senderPhone,
                                 Voucher.DeliveryChannel channel, String campaign,
                                 BigDecimal value, Voucher.VoucherType type, int usageLimit,
                                 IssueTerms terms, String code) {
        Voucher v = new Voucher();
        v.setTenantId(tenantId);
        v.setMerchantId(merchant.getId());
        v.setBatchId(batchId);
        v.setCode(code);
        v.setSignature(signer.sign(signPayload(tenantId, null, code)));
        v.setAssignedUserId(assignedUserId);
        v.setAssigneePhone(assigneePhone);
        // Caller-supplied display name — HTML stripped (stored-XSS hardening)
        // and control/invisible characters made spaces (PersonNames). Never
        // refuses here: every entry point checked the name already (FC-82),
        // and a paid order's issue must not fail on one.
        v.setAssigneeName(PersonNames.normalize(assigneeName));
        // Sender identity (V46) — who the voucher is FROM as it should read to
        // the recipient. The name is presentation, sanitised like assigneeName.
        // Distinct from the issuer_* audit columns below, which always come
        // from the JWT and never the body; the caller (issue) resolves the
        // default sender phone, so bulk stock stays sender-less.
        v.setSenderName(PersonNames.normalize(senderName));
        v.setSenderPhone(canonicalSenderPhone(senderPhone));
        // Stamp WHO issued it (and from which outlet) from the caller's JWT, so
        // reports carry a real issuer number alongside the receiver. All null
        // when there's no authenticated caller (internal / system issuance).
        // Where it may be spent, frozen now (V72). The membership behind BRAND
        // is resolved live at redeem, so a merchant onboarded later accepts
        // this voucher without it being rewritten. Empty exclusions are stored
        // NULL: the column means "every merchant of the brand" when absent.
        v.setRedeemScope(terms.redeemScope());
        v.setExcludedMerchantIds(terms.excludedMerchantIds().isEmpty() ? null : terms.excludedMerchantIds());
        v.setShopId(CallerDetails.currentShopId());
        v.setIssuerUserId(CallerDetails.currentUserId());
        v.setIssuerPhone(CallerDetails.currentUnprovenPhoneClaim());
        v.setIssuerEmail(CallerDetails.currentEmail());
        v.setDeliveryChannel(channel);
        v.setCampaignSource(campaign);
        // The face value is frozen here — the worth at the moment of issue,
        // like an invoice line capturing the price at the moment of sale.
        // Always a money AMOUNT in an explicit currency since V45.
        v.setVoucherType(type);
        v.setValue(value);
        v.setCurrency(terms.currency());
        // Multi-currency liability freeze (V38). An outstanding voucher is a
        // promise the platform hasn't paid yet, and that promise is priced when
        // it is MADE — so the USD worth is pinned here, at issuance, not
        // recomputed at redemption. Otherwise the outstanding-voucher book would
        // move every day on FX alone, with nothing issued and nothing redeemed.
        // Unconditional since V45: every voucher's value is money. A supported
        // currency with no in-force rate refuses (NO_FX_RATE) rather than
        // silently pricing at 1.0 — provision the rate before selling in it.
        // Resolved in IssueTerms, before the voucher is built.
        v.setBaseValue(terms.base().amount());
        v.setFxRateId(terms.base().rateId());
        v.setUsesRemaining(usageLimit);
        // V61: the whole face value is the balance until the first use spends
        // some of it.
        v.setRemainingBalance(value);
        v.setExpiresAt(terms.expiresAt());
        return v;
    }

    /**
     * The HMAC payload behind every voucher signature. Pre-V45 vouchers were
     * signed over {@code tenant:templateId:code}; templates are retired, so
     * new vouchers sign over {@code tenant:-:code}. Verification recomputes
     * from the STORED row — legacy rows still carry their template id, so both
     * generations keep verifying with no re-signing pass. The stored
     * template id (or its absence) is exactly what the signature binds, which
     * is why verify sites must always pass {@code v.getTemplateId()}.
     */
    /**
     * The placeholder secret {@code loyalty.voucher.secret} defaulted to while
     * the {@code loyalty.voucher.*} settings were not bound (until 2026-12-16):
     * every voucher issued before then was signed with it, whatever the host
     * configured. Public: it is in this repository.
     */
    public static final String LEGACY_PLACEHOLDER_SECRET = "change-me-voucher-secret-change-me-voucher-secret";

    /**
     * Checks a stored signature: the configured secret, or the placeholder while
     * legacy signatures are accepted ({@code VoucherSignatureRekeyJob} re-signs
     * them). Built from the properties in the constructor so a service made with
     * {@code new} accepts legacy signatures too; Spring then applies
     * {@code loyalty.voucher.accept-legacy-signature} and the counter.
     */
    private VoucherSignatureCheck signatureCheck;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void configureLegacySignatures(
            @org.springframework.beans.factory.annotation.Value("${loyalty.voucher.accept-legacy-signature:true}")
            boolean acceptLegacy,
            LoyaltyProperties props,
            org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters) {
        io.micrometer.core.instrument.MeterRegistry registry = meters.getIfAvailable();
        io.micrometer.core.instrument.Counter accepted = registry == null ? null
                : io.micrometer.core.instrument.Counter.builder(LEGACY_SIGNATURE_METRIC)
                        .tag("outcome", "accepted")
                        .description("Vouchers redeemed on a signature made with the old placeholder secret")
                        .register(registry);
        this.signatureCheck = new VoucherSignatureCheck(props.voucher().secret(),
                acceptLegacy ? LEGACY_PLACEHOLDER_SECRET : null, accepted);
    }

    /** {@code loyalty.voucher.legacy_signature{outcome=accepted|resigned}}. */
    public static final String LEGACY_SIGNATURE_METRIC = "loyalty.voucher.legacy_signature";

    boolean signatureValid(Voucher v) {
        return signatureCheck.valid(signPayload(v.getTenantId(), v.getTemplateId(), v.getCode()), v.getSignature());
    }

    /** The signed payload of a voucher; {@code VoucherSignatureRekeyJob} uses the same. */
    public static String signedPayload(UUID tenantId, UUID templateId, String code) {
        return signPayload(tenantId, templateId, code);
    }

    private static String signPayload(UUID tenantId, UUID templateId, String code) {
        return tenantId + ":" + (templateId == null ? "-" : templateId) + ":" + code;
    }

    private String uniqueCode() {
        for (int i = 0; i < 8; i++) {
            String code = CryptoSigner.randomNumericVoucherCode();
            if (vouchers.findByCode(code).isEmpty() && !reservedByAnOrder(code)) return code;
        }
        throw new IllegalStateException("Failed to allocate unique voucher code");
    }

    /**
     * Flow 2 (V69): an unpaid partner code is held on its order, not as a
     * voucher, until it is paid; the voucher then takes that code. So a new
     * voucher's code must not be one an order holds, or the paid code could not
     * become a voucher after its money had moved.
     */
    private boolean reservedByAnOrder(String code) {
        return purchaseOrders != null && purchaseOrders.existsByReservedCode(code);
    }

    private com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository purchaseOrders;

    /** Setter-injected so a VoucherService built by hand in a unit test runs without it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPurchaseOrders(com.innbucks.loyaltyservice.repository.VoucherPurchaseOrderRepository orders) {
        this.purchaseOrders = orders;
    }

    /** A code for a Flow 2 order (V69): held by no voucher and by no other order. */
    public String reserveCode() {
        return uniqueCode();
    }

    /**
     * When a partner voucher issued now would expire (V65 / V69): the partner's
     * own {@code validityDays} when it sent one, else the merchant's configured
     * validity. Null when it would never expire.
     */
    public Instant partnerExpiry(UUID tenantId, Merchant merchant, Integer validityDays) {
        if (validityDays != null) {
            return Instant.now().plus(validityDays, ChronoUnit.DAYS);
        }
        return resolveExpiry(tenantId, merchant);
    }

    /**
     * {@code count} distinct codes no stored voucher holds, checked in batched
     * queries rather than one per code. Generate them all, ask which exist,
     * regenerate only those (and any duplicate inside the batch), repeat. A
     * collision is about one in 10^11 per code, so the second round almost
     * never runs. The UNIQUE constraint on {@code vouchers.code} stays the final
     * backstop for a code minted concurrently by another request.
     */
    List<String> allocateUniqueCodes(int count) {
        java.util.LinkedHashSet<String> accepted = new java.util.LinkedHashSet<>(count * 2);
        for (int round = 0; round < CODE_ALLOCATION_ROUNDS && accepted.size() < count; round++) {
            java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
            while (accepted.size() + candidates.size() < count) {
                String code = CryptoSigner.randomNumericVoucherCode();
                if (!accepted.contains(code)) candidates.add(code);
            }
            List<String> pending = new ArrayList<>(candidates);
            for (int from = 0; from < pending.size(); from += CODE_CHECK_CHUNK) {
                List<String> chunk = pending.subList(from, Math.min(pending.size(), from + CODE_CHECK_CHUNK));
                // forEach(remove), not removeAll: Set.removeAll(List) can fall back to
                // List.contains per element, quadratic in the batch size.
                vouchers.findExistingCodes(chunk).forEach(candidates::remove);
                if (purchaseOrders != null) {
                    // Nor a code an unpaid Flow 2 order holds (V69).
                    purchaseOrders.findExistingReservedCodes(chunk).forEach(candidates::remove);
                }
            }
            accepted.addAll(candidates);
        }
        if (accepted.size() < count) {
            throw new IllegalStateException("Failed to allocate unique voucher codes");
        }
        return new ArrayList<>(accepted);
    }

    // markDelivered(UUID) was removed in V48 with the DELIVERED status it set.
    // It had no HTTP endpoint and no caller anywhere in the service — nothing
    // ever promoted a voucher to DELIVERED after the fact, which is part of why
    // that status could only ever report an intention. The dispatch instant is
    // stamped once, in finishIssue, onto Voucher.deliveredAt.

    /**
     * Finds a voucher by a code a PERSON typed or pasted: the normalised form
     * first ({@link VoucherCodes#normalize} — spaces, dashes and case
     * forgiven), then the input exactly as typed.
     *
     * <p>The second probe is not redundant. Stored codes are matched EXACTLY,
     * and this service has only ever minted upper-case alphanumerics or
     * digits, which normalise to themselves — but rows written before this
     * repo's history (the pre-extraction loyalty-service shared the database)
     * or inserted by hand could carry a hyphen or lower case. Normalising alone
     * would make such a voucher unredeemable the moment this shipped; the
     * exact probe keeps it working at the cost of one indexed miss, and only
     * when the input was not already canonical.
     */
    public Optional<Voucher> findByTypedCode(String typed) {
        return findByTypedCode(vouchers, typed);
    }

    /** The typed-code rule above, for a caller that holds the repository but
     *  not this service (the voucher report's lookup). One rule, one home. */
    public static Optional<Voucher> findByTypedCode(VoucherRepository vouchers, String typed) {
        String canonical = VoucherCodes.normalize(typed);
        Optional<Voucher> v = vouchers.findByCode(canonical);
        if (v.isEmpty() && typed != null && !typed.strip().equals(canonical)) {
            v = vouchers.findByCode(typed.strip());
        }
        return v;
    }

    /** {@link #findByTypedCode}, taking the row lock redemption needs. */
    private Optional<Voucher> lockByTypedCode(String typed) {
        String canonical = VoucherCodes.normalize(typed);
        Optional<Voucher> v = vouchers.lockByCode(canonical);
        if (v.isEmpty() && typed != null && !typed.strip().equals(canonical)) {
            v = vouchers.lockByCode(typed.strip());
        }
        return v;
    }

    /**
     * Records that the voucher's holder opened it. An unknown code is a silent
     * no-op for the caller (a best-effort read receipt has no 404).
     *
     * <p><b>Who may mark it (FC-96, security review 2026-12-08):</b> the
     * voucher's holder (the caller's PROVEN phone, FC-77), SUPER_ADMIN, and
     * staff of the voucher's OWN merchant ({@code MerchantAuthz}: a till and a
     * supervisor by the merchant on their token, a merchant admin by its
     * organization). A partner voucher: the holder and SUPER_ADMIN only, the
     * FC-79 rule. Any staff token used to mark any voucher in the system
     * VIEWED, another business's included, which moved its status and its
     * issue-to-view analytics.
     *
     * <p><b>Staff of another merchant get exactly the answer an unknown code
     * gets: 200, nothing written.</b> POS guide v2.5 §10.1 promises a 200 for an
     * unknown code and documents no refusal for shop and merchant roles, so a
     * till whose call strays onto another merchant's voucher sees no change; and
     * a 403 there would tell staff which codes exist. A customer who is not the
     * holder is still the counted {@code 403 NOT_VOUCHER_OWNER} the guide lists.
     *
     * @return whether a voucher with this code exists — the redeem lockout
     *         counts a customer's unknown code as a miss, since answering one
     *         unknown code for free is what would make this an oracle
     */
    public boolean markViewed(String code) {
        Optional<Voucher> found = findByTypedCode(code);
        if (found.isEmpty()) {
            return false;
        }
        Voucher v = found.get();
        // A customer who is not the holder gets exactly what an unknown code
        // gets (2026-12-17): the silent 200, nothing written, and the controller
        // counts it as a miss from the `false` returned here. It used to be 403
        // NOT_VOUCHER_OWNER, which answered "this code exists" to anyone with a
        // customer token. Checked before the policy below, whose refusal only a
        // customer could reach anyway (every other role it admits is staff).
        if (AccessPolicy.customerNamesAnotherHoldersVoucher(() -> holderPhone(v), VIEW_MARK_STAFF_ROLES)) {
            countHiddenFromCustomer(com.innbucks.loyaltyservice.config.DataExposureMetrics.ENDPOINT_VIEWED);
            return false;
        }
        // Any refusal left is a counted guess for the redeem lockout, and so is
        // an unknown code (counted by the controller from the return value).
        boolean mayMark;
        try {
            mayMark = callerMayMarkViewed(v);
        } catch (LoyaltyException notTheHolder) {
            throw VoucherCodeGuessException.from(notTheHolder);
        }
        if (!mayMark) {
            return true;
        }
        if (v.getViewedAt() == null) {
            v.setViewedAt(Instant.now());
            // Reads like a tautology since V48 left ISSUED as the only
            // pre-view status, and is not: it stops a PARTIALLY_USED
            // voucher being DOWNGRADED to VIEWED by a later view event.
            if (v.getStatus() == Voucher.Status.ISSUED) {
                v.setStatus(Voucher.Status.VIEWED);
            }
        }
        return true;
    }

    /** The staff of a view mark: every role {@link AccessPolicy#mayMarkVoucherViewed} answers without a 403. */
    private static final String[] VIEW_MARK_STAFF_ROLES =
            {"ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER"};

    /** The staff of a voucher transfer: the roles {@link AccessPolicy#voucherTransferIsByStaff} lets act for a holder. */
    private static final String[] TRANSFER_STAFF_ROLES =
            {"ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN"};

    private com.innbucks.loyaltyservice.config.DataExposureMetrics dataExposureMetrics;

    /**
     * Staff revoke / transfer caps and the paid-revoke notice (2026-12-18).
     * Setter-injected: a VoucherService built by hand in a unit test caps nothing.
     */
    private VoucherActionLimits actionLimits;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVoucherActionLimits(VoucherActionLimits actionLimits) {
        this.actionLimits = actionLimits;
    }

    /** Setter-injected so a VoucherService built by hand in a unit test counts nothing. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDataExposureMetrics(com.innbucks.loyaltyservice.config.DataExposureMetrics metrics) {
        this.dataExposureMetrics = metrics;
    }

    /** A customer named someone else's voucher and was answered as for an unknown one. */
    private void countHiddenFromCustomer(String endpoint) {
        if (dataExposureMetrics != null) {
            dataExposureMetrics.incVoucherNotOwnerHidden(endpoint);
        }
    }

    /**
     * Whether the caller may record a VIEW of {@code v}: {@code true} = mark it,
     * {@code false} = staff with no right to this voucher, answered like an
     * unknown code (nothing written). A caller who is neither the holder nor
     * staff is refused {@code NOT_VOUCHER_OWNER}.
     */
    private boolean callerMayMarkViewed(Voucher v) {
        // The rule is AccessPolicy's: the holder first, whatever else the token
        // carries, resolved via holderPhone (not the raw assigneePhone column:
        // a voucher assigned to a user with a BLANK or null phone column has a
        // holder only holderPhone can see; pinned by VoucherHolderResolutionTest),
        // then SUPER_ADMIN, then staff of the voucher's own merchant. The
        // holder is resolved only for a caller with a proven phone, as before.
        return AccessPolicy.mayMarkVoucherViewed(() -> holderPhone(v), v.getPartnerId(), v.getMerchantId(),
                merchantId -> callerAdministers(v.getTenantId(), merchantId));
    }

    /** {@code MerchantAuthz.requireCallerAdministersMerchant} as a yes/no. Never throws. */
    private boolean callerAdministers(UUID tenantId, UUID merchantId) {
        try {
            merchantAuthz.requireCallerAdministersMerchant(tenantId, merchantId);
            return true;
        } catch (LoyaltyException notTheirs) {
            return false;
        }
    }

    /**
     * Who may hand a voucher on. Returns {@code true} when an admin is acting
     * for the holder, {@code false} when the caller IS the holder.
     *
     * <ul>
     *   <li>The holder — resolved exactly as {@link #callerMayMarkViewed}
     *       resolves it — may always transfer their own voucher, whatever
     *       other roles their token carries.</li>
     *   <li>SUPER_ADMIN, and a MERCHANT_ADMIN / SHOP_ADMIN who administers the
     *       voucher's merchant ({@link com.innbucks.loyaltyservice.security.MerchantAuthz}),
     *       may transfer for the holder. Merchant-pinned like issue and
     *       revoke: a merchant's admin has no business moving a sibling
     *       merchant's customer's voucher.</li>
     *   <li>SHOP_USER is NOT staff here. A cashier sees a customer's vouchers
     *       and can redeem the code the customer presents; moving a voucher to
     *       a phone the cashier chooses would send its fresh code to that phone.</li>
     * </ul>
     */
    private boolean requireCallerMayTransferVoucher(UUID tenantId, Voucher v) {
        // AccessPolicy: the holder by PROVEN phone (FC-77), else SUPER_ADMIN /
        // MERCHANT_ADMIN / SHOP_ADMIN pinned to the voucher's merchant.
        return AccessPolicy.voucherTransferIsByStaff(() -> holderPhone(v), v.getMerchantId(),
                merchantId -> merchantAuthz.requireCallerAdministersMerchant(tenantId, merchantId));
    }

    /**
     * The redeem entry point for the HTTP endpoints: {@link #redeem}, made safe
     * against the one race its reference pre-check cannot see (V61).
     *
     * <p>Two uses of the same voucher are serialised by the voucher's row lock,
     * so a double-tapped redeem's second call waits, then finds the first's
     * committed row in the pre-check and replays it. The unique index on
     * {@code (merchant, reference)} can still be raced by the same reference
     * arriving on two DIFFERENT vouchers at once; the loser's flush fails, its
     * transaction rolls back whole, and it surfaces as
     * {@link com.innbucks.loyaltyservice.exception.VoucherRedemptionRaceException}.
     * Retried ONCE, from a fresh transaction, it re-enters the pre-check, which
     * now sees the winner's committed row — and answers 409
     * {@code DUPLICATE_REFERENCE} (another voucher), or replays it should it
     * name this one. Same shape as {@code RedemptionService.redeemPointsIdempotent},
     * and runs {@code NOT_SUPPORTED} for the same reason: a unique violation
     * aborts the Postgres transaction it happened in, so the retry must start a
     * new one.
     *
     * <p>In-process callers that already hold a transaction keep calling
     * {@link #redeem}; a race there propagates as the same 409.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public Dtos.RedemptionResponse redeemIdempotent(UUID tenantId, UUID merchantId,
                                                    Dtos.RedeemVoucherRequest req) {
        VoucherService proxy = self == null ? this : self.getObject();
        // FC-96: a refusal's fraud evidence is written once the attempt's own
        // transaction has ended (FraudEvidence), never inside it.
        return FraudEvidence.run(() -> {
            try {
                return proxy.redeem(tenantId, merchantId, req);
            } catch (com.innbucks.loyaltyservice.exception.VoucherRedemptionRaceException race) {
                return proxy.redeem(tenantId, merchantId, req);
            }
        });
    }

    public Dtos.RedemptionResponse redeem(UUID tenantId, UUID merchantId, Dtos.RedeemVoucherRequest req) {
        return redeemTimed(tenantId, merchantId, req, null);
    }

    /**
     * Who is redeeming through the partner API (V62), and on whose behalf. The
     * merchant is the partner's own; nothing in the request can change it.
     *
     * @param bindToHolderPhone when true, {@code endUserPhone} must be the
     *        voucher's holder phone, so a leaked code is useless to anyone else
     * @param currency          when not null, must be the voucher's currency
     */
    /**
     * Whether {@code v} can be used at this merchant (V68): its own merchant, in
     * its own program, or a merchant fixed in its {@code redeemableAt} at issue.
     * Only partner vouchers carry such a list, and they are redeemed through
     * their partner only, so a till never meets one.
     */
    static boolean usableAt(Voucher v, UUID tenantId, UUID merchantId, boolean brandScopeAllowed) {
        if (merchantId == null) {
            return false;
        }
        if (merchantId.equals(v.getMerchantId())) {
            return v.getTenantId().equals(tenantId);
        }
        if (v.getRedeemableMerchantIds() != null && v.getRedeemableMerchantIds().contains(merchantId)) {
            return true;
        }
        // V72: every merchant of the voucher's OWN brand, less the issuer's
        // exclusions. The tenant equality is load-bearing — brand scope means
        // THIS brand and never reaches another tenant, which is what V68's
        // redeemableAt is for. `brandScopeAllowed` is the caller's: the partner
        // surface passes false, because a partner voucher's reach is
        // redeemableAt's alone to decide and nothing else may widen it.
        return brandScopeAllowed
                && v.getRedeemScope() == VoucherRedeemScope.BRAND
                && v.getTenantId().equals(tenantId)
                && (v.getExcludedMerchantIds() == null || !v.getExcludedMerchantIds().contains(merchantId));
    }

    /** Refusal code: a partner's own voucher presented at a merchant it can't be used at. */
    public static final String NOT_REDEEMABLE_HERE = "NOT_REDEEMABLE_HERE";

    /**
     * A partner's voucher at a merchant outside its {@code redeemableAt}: the
     * partner guide's 006 "provider not permitted" (2026-11-12), rather than the
     * unknown code it used to be, so a customer is told the voucher works
     * elsewhere instead of that it does not exist. It does tell the caller the
     * code is real, so it is still a COUNTED guess: the lockout bounds probing
     * exactly as for an unknown code.
     */
    /**
     * Whether this use is the holder's own, in the app (2026-12-16): the caller is
     * a plain customer whose PROVEN phone is the voucher's holder. They just did it
     * on their own screen, which shows what was used and what is left, so no
     * notice is sent. Partial uses of 0.01 are allowed, so the notice after every
     * use let a holder make us send any number of messages to their own phone. A
     * use by a till, staff, a partner or anyone else still notifies the holder.
     */
    static boolean holderRedeemsInTheirOwnSession(String holderNumber, String provenCallerPhone,
                                                  java.util.function.BiPredicate<String, String> samePhone) {
        return provenCallerPhone != null && !provenCallerPhone.isBlank()
                && samePhone.test(provenCallerPhone, holderNumber);
    }

    private boolean holderRedeemsInTheirOwnSession(String holderNumber) {
        return holderRedeemsInTheirOwnSession(holderNumber, CallerDetails.currentProvenPhone(), this::samePhone);
    }

    public static VoucherCodeGuessException notRedeemableHere() {
        return VoucherCodeGuessException.from(LoyaltyException.forbidden(NOT_REDEEMABLE_HERE,
                "This voucher can't be used at this merchant."));
    }

    /** True when the voucher is used at another program's merchant and InnBucks has suspended that partnership. */
    private boolean suspendedHere(Voucher v, UUID tenantId, UUID merchantId) {
        return partnerships != null && !merchantId.equals(v.getMerchantId())
                && partnerships.suspendedBetween(v.getTenantId(), tenantId);
    }

    private static LoyaltyException partnershipSuspended() {
        return LoyaltyException.conflict("PARTNERSHIP_SUSPENDED", "This voucher can't be used here right now.");
    }

    private VoucherPartnershipService partnerships;

    /** Setter-injected so a VoucherService built by hand in a unit test runs without partnerships. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPartnerships(VoucherPartnershipService partnerships) {
        this.partnerships = partnerships;
    }

    public record PartnerRedeemScope(UUID partnerId, String endUserRef, String endUserPhone,
                                     String channel, String terminalId, boolean bindToHolderPhone,
                                     String currency) {}

    /** {@link #redeemIdempotent} for the partner API: one retry after a reference race. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public Dtos.RedemptionResponse redeemForPartnerIdempotent(UUID tenantId, UUID merchantId,
                                                              Dtos.RedeemVoucherRequest req,
                                                              PartnerRedeemScope scope) {
        VoucherService proxy = self == null ? this : self.getObject();
        return FraudEvidence.run(() -> {
            try {
                return proxy.redeemForPartner(tenantId, merchantId, req, scope);
            } catch (com.innbucks.loyaltyservice.exception.VoucherRedemptionRaceException race) {
                return proxy.redeemForPartner(tenantId, merchantId, req, scope);
            }
        });
    }

    public Dtos.RedemptionResponse redeemForPartner(UUID tenantId, UUID merchantId, Dtos.RedeemVoucherRequest req,
                                                    PartnerRedeemScope scope) {
        return redeemTimed(tenantId, merchantId, req, java.util.Objects.requireNonNull(scope, "scope"));
    }

    private Dtos.RedemptionResponse redeemTimed(UUID tenantId, UUID merchantId, Dtos.RedeemVoucherRequest req,
                                                PartnerRedeemScope partner) {
        // Timer captures end-to-end latency for the hottest read+write path in
        // the service. Exception paths are timed too (Timer.record records the
        // duration regardless), which is intentional — slow rejections matter.
        io.micrometer.core.instrument.Timer.Sample sample =
                io.micrometer.core.instrument.Timer.start();
        try {
            return doRedeem(tenantId, merchantId, req, partner);
        } finally {
            sample.stop(metrics.redemptionLatency());
        }
    }

    /**
     * A partner's balance inquiry by code (V62): the same early checks as its
     * redeem, in the same order, so it reveals nothing redeem would not. Unknown,
     * another merchant's, not this partner's, or (when bound) another person's
     * code are COUNTED misses ({@link VoucherCodeGuessException}); a mistyped
     * code is a plain 400.
     */
    @Transactional(readOnly = true)
    public Voucher inquireForPartner(UUID tenantId, UUID merchantId, String code, PartnerRedeemScope scope) {
        Voucher v = findByTypedCode(code).orElse(null);
        if (v == null && VoucherCodes.isMistypedNumeric(VoucherCodes.normalize(code))) {
            throw LoyaltyException.badRequest(MISTYPED_CODE,
                    "That voucher code doesn't look right. Please check it and try again.");
        }
        if (v == null || !scope.partnerId().equals(v.getPartnerId())) {
            throw VoucherCodeGuessException.unknownCode();
        }
        if (!usableAt(v, tenantId, merchantId, false)) {
            throw notRedeemableHere();
        }
        if (scope.bindToHolderPhone() && !samePhone(scope.endUserPhone(), holderPhone(v))) {
            throw VoucherCodeGuessException.from(LoyaltyException.forbidden("NOT_VOUCHER_OWNER",
                    "This voucher isn't assigned to you."));
        }
        if (suspendedHere(v, tenantId, merchantId)) {
            throw partnershipSuspended();
        }
        return v;
    }

    /**
     * {@link FraudService#record} for the redeem path, made unable to replace the
     * refusal it documents. The evidence INSERT runs in its own transaction and
     * can fail on its own — V17's CHECK once rejected NOT_ASSIGNEE, so every such
     * refusal reached the client as a 409 instead of its 403, and the redeem
     * lockout never saw it. The refusal is the contract; losing its evidence row
     * is a WARN.
     */
    private void recordAttempt(UUID tenantId, Dtos.RedeemVoucherRequest req, UUID merchantId,
                               String voucherCode, FraudAttempt.Reason reason, String detail) {
        // FC-96: collected and written after the redeem's transaction has ended
        // when redeemIdempotent / redeemForPartnerIdempotent opened the scope, so
        // the evidence never takes a second pooled connection while this
        // transaction (and the voucher's row lock) holds the first. Never throws.
        FraudEvidence.record(fraud, tenantId, req.userId(), merchantId, voucherCode, reason, detail,
                req.deviceFingerprint(), req.ipAddress());
    }

    private Dtos.RedemptionResponse doRedeem(UUID tenantId, UUID merchantId, Dtos.RedeemVoucherRequest req,
                                             PartnerRedeemScope partner) {
        // The request's own shape, checked before any lookup: it is answered
        // from the request alone, so it says nothing about which vouchers exist
        // and is never a counted guess.
        requireRedeemableAmount(req.amount());
        String reference = referenceOf(req);

        Voucher v = lockByTypedCode(req.code()).orElse(null);
        if (v == null && VoucherCodes.isMistypedNumeric(VoucherCodes.normalize(req.code()))) {
            // A code the check digit says was mistyped — a wrong or swapped
            // digit, one dropped or doubled. Answered from the code ALONE, so it
            // tells the caller nothing about which vouchers exist, and it is
            // neither recorded as fraud nor counted toward the redeem lockout: a
            // cashier keying a customer's code wrong is not guessing. Checked
            // only after the lookup missed, so a stored row that happens to look
            // like this is still found.
            throw LoyaltyException.badRequest(MISTYPED_CODE,
                    "That voucher code doesn't look right. Please check it and try again.");
        }
        // The partner's own voucher at a merchant it can't be used at answers
        // NOT_REDEEMABLE_HERE (the partner guide's 006 "provider not permitted"),
        // still counted toward the lockout like an unknown code. Anything that is
        // not the partner's own stays an unknown code.
        if (v != null && partner != null && partner.partnerId().equals(v.getPartnerId())
                && !usableAt(v, tenantId, merchantId, false)) {
            recordAttempt(tenantId, req, merchantId, v.getCode(), FraudAttempt.Reason.WRONG_MERCHANT,
                    "partner voucher not usable at " + merchantId);
            throw notRedeemableHere();
        }
        if (v == null || !(v.getTenantId().equals(tenantId) || (partner != null && usableAt(v, tenantId, merchantId, false)))) {
            // A voucher of another tenant is known here only to a partner, and
            // only where that voucher can be used (V68 redeemableAt).
            // The CANONICAL spelling, so one guessed code is one fraud_attempts
            // value however it was typed. Never longer than the input (see
            // VoucherCodes.normalize), so the request's @Size keeps it inside
            // the VARCHAR(64) column.
            recordAttempt(tenantId, req, merchantId, VoucherCodes.normalize(req.code()),
                    FraudAttempt.Reason.INVALID_CODE, "voucher not found");
            // A counted guess for the redeem lockout; the wire response is
            // byte-identical to notFound("voucher").
            throw VoucherCodeGuessException.unknownCode();
        }

        // Partner vouchers (V62) are redeemed through their partner and nowhere
        // else; the partner redeems its own and nothing else. Both answer exactly
        // like an unknown code, and are counted like one, BEFORE any other check:
        // the till, the app and the public surface learn nothing about a partner
        // voucher, and a partner learns nothing about anyone else's.
        //
        // One exception (2026-12-14): the voucher's own HOLDER, redeeming it in
        // the app on their customer session. They already see the voucher, its
        // code and its redeemableIn marker in their wallet, so the unknown-code
        // answer told them nothing true and spent one of their guesses. They get
        // a plain refusal instead: not recorded as fraud evidence, not a counted
        // guess. Staff, POS keys and anyone else still get the unknown code.
        if (partner == null && AccessPolicy.holdsPartnerVoucher(v.getPartnerId(), v.getAssigneePhone())) {
            throw LoyaltyException.conflict(PARTNER_VOUCHER,
                    "This voucher can only be used through the partner service it was bought on, not here.");
        }
        if (partner == null ? v.getPartnerId() != null
                : !partner.partnerId().equals(v.getPartnerId()) || !usableAt(v, tenantId, merchantId, false)) {
            recordAttempt(tenantId, req, merchantId, v.getCode(),
                    FraudAttempt.Reason.INVALID_CODE, partner == null
                            ? "partner voucher presented off the partner API" : "not this partner's voucher");
            throw VoucherCodeGuessException.unknownCode();
        }

        // Signed with the voucher's OWN tenant: a partner merchant of another
        // program redeems it too (V68). The same value as before for every
        // voucher used in its own program.
        if (!signatureValid(v)) {
            recordAttempt(tenantId, req, merchantId, v.getCode(),
                    FraudAttempt.Reason.BAD_SIGNATURE, "tampered signature");
            throw LoyaltyException.forbidden("BAD_SIGNATURE", "This voucher couldn't be verified — its signature is invalid.");
        }

        // A genuine CUSTOMER caller may only redeem a voucher assigned to THEM.
        // Without this a customer who knows (or guesses) a code — e.g. one they
        // transferred away, whose old code they still remember — could redeem it
        // straight from their own app, the redeem-side twin of the transfer
        // rotation above. The check is scoped to real customers: staff / cashier
        // roles (SHOP_USER, SHOP_ADMIN, MERCHANT_ADMIN, SUPER_ADMIN) present the
        // code at the counter on the holder's behalf and carry no phone claim.
        //
        // Checked FIRST after the signature, ahead of the expiry / status /
        // merchant refusals, and that order is load-bearing for the redeem
        // lockout: those refusals are honest answers about a REAL code and are
        // not counted, so a non-holder reaching them learned that someone else's
        // code exists — spent, expired, or live at another shop (a customer
        // names the merchant in the body, so a random one turned every live hit
        // into an uncounted WRONG_MERCHANT). A non-holder now always gets the
        // counted NOT_VOUCHER_OWNER; the holder still gets the specific reason.
        //
        // Compared against the RESOLVED holder (holderPhone), not the raw
        // assigneePhone column: a voucher issued by assignedUserId alone has a
        // null column, and comparing a live phone claim against null refused the
        // voucher to the very customer it had just been delivered to.
        boolean staffCaller = AccessPolicy.redeemsVoucherAsStaff();
        // AccessPolicy: a CUSTOMER that is not staff may redeem only a voucher
        // held on its PROVEN phone (FC-77; a token mixing CUSTOMER with another
        // role proves no phone). A voucher with NO holder (bulk stock) refuses a
        // customer bearer too: "nobody owns this" never becomes "everybody".
        if (AccessPolicy.customerRedeemsAnotherHoldersVoucher(staffCaller, () -> holderPhone(v))) {
            rejectRedemption(v, merchantId, req, "not voucher assignee");
            recordAttempt(tenantId, req, merchantId, v.getCode(),
                    FraudAttempt.Reason.NOT_ASSIGNEE, "customer redeem of unassigned voucher");
            // Someone else's code: a counted guess for the redeem lockout,
            // answered exactly like an unknown code (2026-12-17). It used to be
            // 403 NOT_VOUCHER_OWNER, which told a customer the code exists. Only
            // a customer reaches this branch (AccessPolicy), so staff, tills and
            // the partner API keep every answer they had. The REJECTED row and
            // the NOT_ASSIGNEE evidence still say what really happened.
            countHiddenFromCustomer(com.innbucks.loyaltyservice.config.DataExposureMetrics.ENDPOINT_REDEEM);
            throw VoucherCodeGuessException.unknownCode();
        }

        // A partner binds the use to the verified phone of the customer's
        // account on its platform: a leaked code is then useless to anyone
        // else. Same counted refusal as a customer redeeming someone else's.
        if (partner != null && partner.bindToHolderPhone() && !samePhone(partner.endUserPhone(), holderPhone(v))) {
            rejectRedemption(v, merchantId, req, "partner end user is not the voucher holder");
            recordAttempt(tenantId, req, merchantId, v.getCode(),
                    FraudAttempt.Reason.NOT_ASSIGNEE, "partner redeem by another person's account");
            throw VoucherCodeGuessException.from(LoyaltyException.forbidden("NOT_VOUCHER_OWNER",
                    "This voucher isn't assigned to you."));
        }
        if (partner != null && partner.currency() != null && !partner.currency().equalsIgnoreCase(v.getCurrency())) {
            throw LoyaltyException.badRequest("CURRENCY_MISMATCH",
                    "This voucher is in " + v.getCurrency() + ", not " + partner.currency() + ".");
        }
        if (partner != null && suspendedHere(v, tenantId, merchantId)) {
            rejectRedemption(v, merchantId, req, "partnership suspended");
            throw partnershipSuspended();
        }

        // Idempotent retry (V61). Placed HERE, after the signature and the
        // customer-holder checks — so a reference is never an oracle: a
        // non-holder has already been refused NOT_VOUCHER_OWNER — and BEFORE the
        // expiry / REVOKED / exhausted refusals, so a till that retries the use
        // that spent a voucher to zero gets that use back (replayed) instead of
        // ALREADY_REDEEMED. Under the voucher's row lock, so a concurrent
        // duplicate of the same use has already committed by the time this runs.
        //
        // A customer's own reference is kept in their own namespace (FC-91, the
        // voucher half of FC-78): stored as C:<their loyalty account id>:<value>.
        // A customer could otherwise redeem their own voucher under a till's NEXT
        // receipt number, and the till's redeem of that voucher under it was then
        // answered with the customer's use. The customer's retry finds its own
        // row; the response still echoes the reference they sent. Staff and the
        // partner API store theirs as sent.
        boolean customersOwn = partner == null && CallerDetails.isPlainCustomer();
        String stored = customersOwn && reference != null
                ? MerchantReferences.customerScoped(customerNamespace(v), reference)
                : reference;
        if (stored != null) {
            java.util.Optional<VoucherRedemption> prior = redemptions.findFirstByMerchantIdAndReferenceAndResult(
                    merchantId, stored, VoucherRedemption.Result.SUCCESS);
            if (prior.isPresent()) {
                // The redeeming merchant is authorized exactly as a fresh use
                // would be, so a staff caller naming a merchant it does not
                // administer learns nothing from a reference there either.
                requireMayRedeemAt(tenantId, merchantId, staffCaller);
                if (!prior.get().getVoucherId().equals(v.getId())) {
                    throw LoyaltyException.conflict(DUPLICATE_REFERENCE,
                            "This reference was already used for another voucher redemption.");
                }
                if (partner != null) {
                    requireSamePartnerUse(prior.get(), req, partner);
                } else if (!customersOwn && !MerchantReferences.replayableByCaller(prior.get())) {
                    // A till's replay answers only a use that till made (FC-91):
                    // the same poster, the same shop (another key or cashier of
                    // it), or a staff-written use for a till with no shop. A use
                    // a customer made, or one from before V75, is the 409 the
                    // guide answers with "use a new reference"; nothing is spent.
                    // Same code and message as another voucher's use, so the
                    // reference says nothing about who used it.
                    throw LoyaltyException.conflict(DUPLICATE_REFERENCE,
                            "This reference was already used for another voucher redemption.");
                }
                return replayOf(v, prior.get(), reference);
            }
        }

        if (v.getExpiresAt() != null && Instant.now().isAfter(v.getExpiresAt())) {
            // The EXPIRED status flip used to be set on the managed entity right
            // here, and was then discarded by the throw below along with the
            // audit row — see rejectRedemption. It is now applied by the
            // after-rollback listener, which is also the only place it CAN be
            // applied: this transaction holds a PESSIMISTIC_WRITE lock on the
            // row, so a second transaction trying to update it would block on us
            // while we waited on it.
            // Evidence of these three refusals is budgeted per caller (2026-12-17):
            // past it the same answer, no rows; the expiry flip still happens.
            boolean evidence = refusalEvidence.record(RefusalEvidenceBudget.EXPIRED, partnerIdOf(partner));
            rejectRedemption(v, merchantId, req, "expired", true, evidence);
            if (evidence) {
                recordAttempt(tenantId, req, merchantId, v.getCode(),
                        FraudAttempt.Reason.EXPIRED, "redemption after expiry");
            }
            throw LoyaltyException.badRequest("EXPIRED", "This voucher has expired.");
        }

        // REVOKED is checked BEFORE exhaustion, deliberately. Both are terminal,
        // but revocation is an operator decision and clients are documented to
        // branch on `code`: with the old order, a voucher revoked after its last
        // use answered ALREADY_REDEEMED, so a console showed "already redeemed"
        // for a voucher someone had deliberately cancelled. The more specific
        // fact wins. (revoke() only sets the status and never zeroes the uses, so
        // a revoked voucher with uses left answered REVOKED under either order.)
        if (v.getStatus() == Voucher.Status.REVOKED) {
            if (refusalEvidence.record(RefusalEvidenceBudget.REVOKED, partnerIdOf(partner))) {
                rejectRedemption(v, merchantId, req, "revoked");
                recordAttempt(tenantId, req, merchantId, v.getCode(),
                        FraudAttempt.Reason.ALREADY_REDEEMED, "redemption of a revoked voucher");
            }
            throw LoyaltyException.conflict("REVOKED", "This voucher is no longer valid.");
        }
        // Exhausted = nothing left to spend (V61). Same code and message as when
        // a voucher could only be spent whole; for a balance voucher they now
        // mean its balance has reached zero.
        BigDecimal remaining = remainingBalanceOf(v);
        if (v.getStatus() == Voucher.Status.REDEEMED || v.getUsesRemaining() <= 0
                || (remaining != null && remaining.signum() <= 0)) {
            if (refusalEvidence.record(RefusalEvidenceBudget.ALREADY_REDEEMED, partnerIdOf(partner))) {
                rejectRedemption(v, merchantId, req, "already redeemed");
                recordAttempt(tenantId, req, merchantId, v.getCode(),
                        FraudAttempt.Reason.ALREADY_REDEEMED, "duplicate redemption attempt");
            }
            throw LoyaltyException.conflict("ALREADY_REDEEMED", "This voucher has already been fully redeemed.");
        }

        // The PLACE must be open (owner decision, 2026-12-14): a merchant, or the
        // till's own shop, that has been switched off takes no voucher, so the
        // redeem agrees with the Super app's "where can I spend this?" list,
        // which shows ACTIVE merchants and shops only. Checked here, after every
        // fact about the voucher itself and the replay above (a till retrying a
        // use made before the switch-off gets that use back), and BEFORE
        // WRONG_MERCHANT, so a till of a switched-off merchant is told so rather
        // than that the voucher is someone else's. Answered with the till
        // checkout's own codes and words; never fraud evidence, never a counted
        // guess (it is the shop's state, not the caller's guess), nothing spent.
        // The tenant suspension (2026-12-18, "Kill switches that act"), at the same
        // point and for the same reasons: after every fact about the voucher and
        // the replay. The partner API too, in loyalty.kill-switches.partner-mode.
        killSwitches.requireTenantOpen(tenantId);
        // Not on the partner API: see requireOpenForVouchers.
        if (partner == null) {
            requireOpenForVouchers(tenantId, merchantId, staffCaller);
        }

        // Brand scope (V72) applies to this path only. The acceptor is looked up
        // ONLY for a BRAND voucher presented away from its own merchant — the
        // rare case — so an ordinary redeem pays for no extra query. An ESCROW
        // merchant is a partner's storefront, not part of the brand's voucher
        // pool: discharging a brand voucher there would owe its value from
        // holding with no funding leg having paid it in, which the V70
        // reconciliation reports as LEDGER_MISMATCH and pages on.
        // The rule itself is acceptsAt, shared with the Super app's "where can I
        // spend this?" list (VoucherPlacesService, 2026-12-14), so the list and
        // this refusal can never disagree. The lookups stay lazy, as before.
        if (!acceptsAt(v, tenantId, merchantId,
                () -> merchants.requireMerchant(tenantId, merchantId),
                () -> merchants.requireMerchant(tenantId, v.getMerchantId()))) {
            recordAttempt(tenantId, req, merchantId, v.getCode(),
                    FraudAttempt.Reason.WRONG_MERCHANT,
                    "expected " + v.getMerchantId() + " got " + merchantId);
            throw LoyaltyException.forbidden("WRONG_MERCHANT", "This voucher can't be redeemed at this shop.");
        }

        // Object-level authorization on the REDEEMING merchant — for STAFF only,
        // and the distinction is load-bearing rather than a shortcut.
        //
        // requireMerchant alone only proves the merchant exists in this tenant,
        // so a STAFF caller whose token carries no merchantId claim — a
        // multi-merchant MERCHANT_ADMIN, deliberately given none — could name a
        // merchant it does not administer and burn that merchant's voucher. A
        // claim-pinned caller (SHOP_ADMIN / SHOP_USER, and a single-merchant
        // MERCHANT_ADMIN) was never exposed, because the claim overrides the body
        // in CallerDetails.resolveMerchantId; this closes the caller who has no
        // claim to override it.
        //
        // A NON-staff caller must never be asked to administer the shop, because
        // it never can, and the condition is "is staff" rather than "is not a
        // customer" for a reason: two distinct non-staff shapes reach here.
        //   * A CUSTOMER redeeming their own voucher. Their authorization is the
        //     assignee check above plus WRONG_MERCHANT, which together already
        //     pin the redemption to this voucher's own merchant.
        //   * A caller with NO authentication at all — which is what
        //     PublicTestController.asCustomer leaves in place for UNASSIGNED
        //     bulk stock (it only installs a principal when the voucher has a
        //     holder).
        // Requiring administration of either refuses it `NOT_MERCHANT_OWNER`,
        // and the first draft of this change did exactly that to both.
        //
        // It runs BEFORE the holder's account gate below, deliberately: that
        // gate can ask the InnBucks directory and register the holder's phone
        // (the V44 on-demand check), so a staff caller naming a merchant it does
        // not administer must be refused first — never able to make loyalty do
        // either, nor to learn the holder's account state from USER_PENDING /
        // USER_BLOCKED. WRONG_MERCHANT above has already pinned the redemption
        // to this voucher's own merchant, so moving this changes no outcome for
        // a caller entitled to redeem here.
        requireMayRedeemAt(tenantId, merchantId, staffCaller);

        // The bill's currency, when the caller sends it (till redeem). `amount`
        // is read in the VOUCHER's currency, so a till that assumes its own
        // currency would otherwise take ZWG 20 off a bill as USD 20. Refused
        // before anything is spent. Placed after requireMayRedeemAt, so only a
        // caller entitled to redeem here learns the voucher's currency. Not on
        // the replay above: a replay reports a use that already happened, and
        // refusing it would tell a till that nothing was deducted when it was.
        // A partner's currency is checked above, with the partner's rules.
        if (partner == null) {
            requireBillCurrency(v, req.currency());
        }

        // A SINGLE-use voucher (V66) is spent in full in one redemption. Asking
        // for less is refused, never applied, so its remaining value is never
        // forfeited (owner decision, 2026-11-11). No amount, or one at or above
        // the balance, uses it all, as for any voucher.
        if (v.isSingleRedemption() && req.amount() != null && v.getRemainingBalance() != null
                && req.amount().compareTo(v.getRemainingBalance()) < 0) {
            throw LoyaltyException.badRequest(PARTIAL_USE_NOT_ALLOWED,
                    "This voucher must be used for its full value in one go.");
        }

        // A partner redeem asking for MORE than the balance is always refused
        // (owner decision, 2026-11-11). Through the partner API the caller is
        // often an unattended system (a betting wallet top-up) that reads the
        // response code only; a success deducting less than it asked for would
        // be paid out in full and the difference lost. Nothing is spent; the
        // balance is returned so the caller can retry for it. Tills and the
        // customer app keep taking what is left.
        if (partner != null && req.amount() != null
                && v.getRemainingBalance() != null && req.amount().compareTo(v.getRemainingBalance()) > 0) {
            BigDecimal left = v.getRemainingBalance().setScale(2, java.math.RoundingMode.HALF_UP);
            throw new com.innbucks.loyaltyservice.exception.LoyaltyDataException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, INSUFFICIENT_VOUCHER_BALANCE,
                    "This voucher has only " + v.getCurrency() + " " + left.toPlainString() + " left.",
                    java.util.Map.of("remainingBalance", left, "currency", v.getCurrency()));
        }

        // The HOLDER's account state, resolved from the voucher — see
        // holderAccount for why this must not come from req.userId(), which is
        // recorded as a claim and nothing more. Empty for bulk stock, which has
        // no holder to check.
        //
        // The verdict comes from UserService.spendabilityOf, the same decision
        // the points spend gate uses, so this gate cannot drift from that one
        // again: it had lost the PENDING heal, the V44 on-demand eligibility
        // check and the INACTIVE refusal entirely. Only the WORDING is local —
        // VoucherController's 403 documentation promises callers that `message`
        // can be shown as-is, and a cashier reads these aloud to the person at
        // the counter, so they must describe a voucher rather than a points
        // balance and must not name a signup step the holder has no route to.
        //
        // Inside an EligibilityDeferral scope spendabilityOf may THROW
        // (EligibilityCheckDeferred) rather than answer, so the V44 directory
        // call is made after this transaction — and this voucher's row lock —
        // has gone. It throws before any branch below runs, and every refusal
        // above throws before reaching here, so a deferral publishes no
        // VoucherRedemptionRejectedEvent (no REJECTED row, no EXPIRED flip) and
        // writes no fraud evidence: the rollback leaves nothing behind and the
        // replay starts clean.
        // Not for a partner voucher: its value is already held for it, and its
        // holder is bound by phone above, so the holder's loyalty account state
        // (often a PENDING projection nobody uses) has nothing to say about it.
        java.util.Optional<LoyaltyUser> holder = partner != null ? java.util.Optional.empty() : holderAccount(v);
        // V82: a fraud hold is the PHONE's, so it refuses a held holder's voucher
        // even in a tenant where the holder has no account (an empty holder above
        // used to mean "no account to check"). Bulk stock has no holder phone.
        UserService.Spendability verdict = holder.isPresent() ? userService.spendabilityOf(holder.get())
                : partner == null && userService.isPhoneHeld(holderPhone(v)) ? UserService.Spendability.BLOCKED
                : null;
        if (verdict != null) {
            switch (verdict) {
                case OK -> { /* spendable */ }
                case BLOCKED -> {
                    rejectRedemption(v, merchantId, req, "holder account blocked");
                    recordAttempt(tenantId, req, merchantId, v.getCode(),
                            FraudAttempt.Reason.BLOCKED_USER, "blocked holder attempted redemption");
                    throw LoyaltyException.forbidden("USER_BLOCKED",
                            "This voucher's account is currently suspended. Please contact support.");
                }
                case PENDING_REGISTRATION -> {
                    rejectRedemption(v, merchantId, req, "holder pending registration");
                    throw LoyaltyException.forbidden("USER_PENDING",
                            "This voucher's rewards account is still being set up, so it can't be "
                                    + "redeemed yet.");
                }
                case INACTIVE -> {
                    rejectRedemption(v, merchantId, req, "holder account inactive");
                    throw LoyaltyException.forbidden("USER_INACTIVE",
                            "This voucher's account is inactive. Please contact support to "
                                    + "reactivate it.");
                }
            }
        }

        // ---- The use itself (V61: every voucher is a balance voucher). ----
        //
        // `applied` is what comes off THIS bill: the amount asked for, or the
        // whole remaining balance when none was named — and never more than is
        // left. A bill bigger than the balance is not refused (owner decision,
        // 2026-10-21): what is left is applied and the response says how much.
        //
        // A legacy row with NO money balance (a pre-V45 PERCENT / FREE_ITEM /
        // COMBO voucher, or a pre-V7 one with no face value) is spent whole,
        // exactly as every voucher used to be: it hands the till its face value,
        // ignores a requested amount, and is never spent down — "10% off" is
        // not 10 of anything.
        // The stored balance, read once: non-null means a money voucher spent
        // down; null means a legacy row spent whole (`remaining` above may still
        // be a face-value fallback for it, used only by the exhausted guard).
        BigDecimal balanceBefore = v.getRemainingBalance();
        boolean wholeLegacyUse = balanceBefore == null;
        BigDecimal applied;
        BigDecimal balanceAfter;
        if (balanceBefore == null) {
            applied = v.getValue();
            balanceAfter = null;
            v.setUsesRemaining(v.getUsesRemaining() - 1);
        } else {
            BigDecimal requested = req.amount();
            applied = (requested == null || requested.compareTo(balanceBefore) >= 0 ? balanceBefore : requested)
                    .setScale(4, java.math.RoundingMode.HALF_UP);
            balanceAfter = balanceBefore.subtract(applied).setScale(4, java.math.RoundingMode.HALF_UP);
            v.setRemainingBalance(balanceAfter);
            v.setUsesRemaining(balanceAfter.signum() > 0 ? Math.max(1, v.getUsesRemaining()) : 0);
        }
        if (v.getUsesRemaining() <= 0) {
            v.setStatus(Voucher.Status.REDEEMED);
            v.setRedeemedAt(Instant.now());
        } else {
            v.setStatus(Voucher.Status.PARTIALLY_USED);
        }

        // The USD share of the voucher's issue-time liability this use consumed
        // — telescoped from the frozen base value, never re-converted at today's
        // rate. A legacy whole use consumes the whole base value, as it did.
        BigDecimal baseAmount = (balanceBefore == null || balanceAfter == null)
                ? v.getBaseValue()
                : baseShare(v.getValue(), v.getBaseValue(), balanceBefore, balanceAfter);
        // The FIRST successful use carries a FIXED redeem-side fee; every use
        // carries the percentage on its own amount (EffectiveFees).
        boolean firstUse = !redemptions.existsByVoucherIdAndResult(v.getId(), VoucherRedemption.Result.SUCCESS);

        VoucherRedemption r = recordSuccessfulUse(v, merchantId, req, stored, applied, baseAmount,
                balanceAfter, firstUse, partner);
        metrics.incVouchersRedeemed();

        // The holder hears about every use (owner decision, 2026-10-21): what
        // was used and what is left. Everything the message needs is read NOW
        // and handed over as values, then sent only once this transaction
        // COMMITS — a use that rolls back (a lost reference race; an eligibility
        // deferral's first pass never gets this far) tells nobody anything.
        // Not for a legacy whole use, whose "value" may not be money; not for a
        // voucher issued with channel NONE ("do not send" — POS-printed stock);
        // and never on a replay, which returned above.
        String holderNumber = holderPhone(v);
        if (!wholeLegacyUse && v.getDeliveryChannel() != Voucher.DeliveryChannel.NONE
                && holderNumber != null && !holderNumber.isBlank()
                && !holderRedeemsInTheirOwnSession(holderNumber)) {
            NotificationGateway.VoucherUse use = new NotificationGateway.VoucherUse(
                    v.getId(), v.getMerchantId(), holderNumber, applied, balanceAfter, v.getCurrency(),
                    v.getExpiresAt(), merchantId);
            AfterCommit.run(() -> notifications.notifyVoucherUsed(use));
        }

        return new Dtos.RedemptionResponse(r.getId(), v.getId(), v.getStatus().name(),
                v.getUsesRemaining(), applied, r.getRedeemedAt(), balanceAfter, v.getCurrency(),
                reference, false);
    }

    /** Redeem refusal: the reference already names a successful use of ANOTHER voucher. */
    public static final String DUPLICATE_REFERENCE = "DUPLICATE_REFERENCE";

    /** Redeem refusal: the bill's currency is not the voucher's. */
    public static final String CURRENCY_MISMATCH = "CURRENCY_MISMATCH";

    /**
     * Refuses a redemption whose bill is in another currency than the voucher.
     * Blank means not sent, so a till that does not send it is unaffected. A
     * legacy voucher with no currency (a pre-V45 percentage or free item) has
     * nothing to compare and is spent whole as before. {@code data.currency}
     * names the voucher's currency, so the till can convert or ask for another
     * tender.
     */
    static void requireBillCurrency(Voucher v, String billCurrency) {
        if (billCurrency == null || billCurrency.isBlank() || v.getCurrency() == null) {
            return;
        }
        String bill = billCurrency.strip().toUpperCase(java.util.Locale.ROOT);
        if (!bill.equalsIgnoreCase(v.getCurrency())) {
            throw new com.innbucks.loyaltyservice.exception.LoyaltyDataException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, CURRENCY_MISMATCH,
                    "This voucher is in " + v.getCurrency() + ", not " + bill + ".",
                    java.util.Map.of("currency", v.getCurrency()));
        }
    }

    /** Refusal code for spending part of a SINGLE-use voucher (V66). */
    public static final String PARTIAL_USE_NOT_ALLOWED = "PARTIAL_USE_NOT_ALLOWED";
    public static final String INSUFFICIENT_VOUCHER_BALANCE = "INSUFFICIENT_VOUCHER_BALANCE";

    /**
     * A partner re-sending a redeem with a reference it already used must be
     * re-sending the SAME use: the same customer and, when it names one, the
     * same amount. Anything else is a bug on its side that a replay would hide.
     */
    private static void requireSamePartnerUse(VoucherRedemption prior, Dtos.RedeemVoucherRequest req,
                                              PartnerRedeemScope partner) {
        boolean sameUser = java.util.Objects.equals(prior.getEndUserRef(), partner.endUserRef());
        boolean sameAmount = req.amount() == null || prior.getAmount() == null
                || req.amount().compareTo(prior.getAmount()) == 0;
        if (!sameUser || !sameAmount) {
            throw new LoyaltyException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "IDEMPOTENCY_MISMATCH",
                    "This reference was already used for a different redemption.");
        }
    }

    /**
     * Who may redeem at {@code merchantId}: staff must administer it (object-level
     * authz); anyone else needs only that it exists in the tenant — see the long
     * note in {@link #doRedeem} for why the two differ. One method, so the fresh
     * use and the idempotent replay cannot drift apart.
     */
    /**
     * Whether a BRAND voucher may be spent at {@code acceptorId}, a merchant
     * other than its issuer. Reached only from the brand-scope branch above,
     * after the cheap tests, so it costs lookups only on a cross-merchant brand
     * redeem; the acceptor is already known to exist (requireMayRedeemAt
     * resolved it before the voucher was read).
     *
     * <p>Two conditions. The acceptor is not an ESCROW merchant (V62): it holds
     * a partner's vouchers, and discharging a brand voucher there would owe
     * value from holding that no funding leg paid in. AND (FC-84, security
     * review 2026-12-08) both merchants belong to the
     * SAME organization ({@code merchants.organization_id}, V51). A tenant can
     * hold several businesses, and nothing settles a voucher's value between
     * two of them, so "the brand" is the issuing business, never the tenant. A
     * merchant with no organization matches nothing but itself (the issuer's
     * own merchant is matched before this is reached). The refusal is the
     * existing 403 WRONG_MERCHANT, word for word: no new answer a till sees.
     */
    private static boolean sameBusinessAndNotEscrow(UUID tenantId, Voucher v,
                                                    java.util.function.Supplier<Merchant> acceptorOf,
                                                    java.util.function.Supplier<Merchant> issuerOf) {
        // Another tenant's voucher is never brand-usable here (usableAt says so
        // too); checked first so its issuer is never looked up in this tenant.
        if (v.getMerchantId() == null || !tenantId.equals(v.getTenantId())) {
            return false;
        }
        Merchant acceptor = acceptorOf.get();
        if (acceptor.isEscrowMode() || acceptor.getOrganizationId() == null) {
            return false;
        }
        Merchant issuer = issuerOf.get();
        return acceptor.getOrganizationId().equals(issuer.getOrganizationId());
    }

    /**
     * THE rule for which merchant of its own program a voucher redeems at, off the
     * partner API: the till, the Super app and the public surface. The redeem's
     * {@code WRONG_MERCHANT} refusal and the Super app's "where can I spend this?"
     * list ({@link VoucherPlacesService}, 2026-12-14) both ask exactly this, so the
     * two can never disagree. Never write a second copy of it.
     *
     * <p>A voucher with no merchant (legacy rows) is pinned to none, as the redeem
     * has always treated it. Otherwise {@link #usableAt}, widened to the issuer's
     * own business for a BRAND voucher ({@link #sameBusinessAndNotEscrow}).
     *
     * @param acceptor the merchant {@code merchantId}, read only for a BRAND voucher
     *                 presented away from its issuer (so an ordinary redeem costs
     *                 no extra query)
     * @param issuer   the voucher's own merchant, read only after the acceptor
     */
    static boolean acceptsAt(Voucher v, UUID tenantId, UUID merchantId,
                             java.util.function.Supplier<Merchant> acceptor,
                             java.util.function.Supplier<Merchant> issuer) {
        if (v.getMerchantId() == null) {
            return true;
        }
        boolean brandScopeAllowed = v.getRedeemScope() == VoucherRedeemScope.BRAND
                && !merchantId.equals(v.getMerchantId())
                && sameBusinessAndNotEscrow(tenantId, v, acceptor, issuer);
        return usableAt(v, tenantId, merchantId, brandScopeAllowed);
    }

    /** Redeem refusal: the redeeming merchant is switched off. The till checkout's code and words. */
    public static final String MERCHANT_INACTIVE = "MERCHANT_INACTIVE";
    static final String MERCHANT_INACTIVE_MESSAGE = "merchant is not active; no loyalty operations will run";

    /** Redeem refusal: the till's own shop is switched off. The till checkout's code and words. */
    public static final String SHOP_INACTIVE = "SHOP_INACTIVE";
    static final String SHOP_INACTIVE_MESSAGE = "This shop isn't accepting purchases right now.";

    /**
     * THE status half of where a voucher redeems (owner decision, 2026-12-14):
     * a merchant takes vouchers only while ACTIVE. The redeem refuses a merchant
     * this says no to ({@code MERCHANT_INACTIVE}), and the Super app's "where can
     * I spend this?" list ({@link VoucherPlacesService}) lists only merchants it
     * says yes to, so the two can never disagree. {@link #acceptsAt} is the
     * other half: WHICH merchants of the program the voucher belongs at. Change
     * the rule here and nowhere else.
     *
     * <p>Only the REDEEMING merchant is asked. A BRAND voucher's issuer being
     * switched off does not stop its business's other, open merchants taking it:
     * the value belongs to the business ({@link #sameBusinessAndNotEscrow}), and
     * a merchant's deactivation keeps its unspent vouchers.
     */
    static boolean takesVouchers(Merchant m) {
        return m.getStatus() == Merchant.Status.ACTIVE;
    }

    /** The shop half of {@link #takesVouchers(Merchant)}: a shop takes vouchers only while ACTIVE. */
    static boolean takesVouchers(com.innbucks.loyaltyservice.entity.Shop s) {
        return s.getStatus() == com.innbucks.loyaltyservice.entity.Shop.Status.ACTIVE;
    }

    /**
     * Refuses a redeem at a switched-off place: the till's own shop (the token's
     * shop pin, which a customer, a merchant admin and the public surface do not
     * carry) with {@code SHOP_INACTIVE}, then the redeeming merchant with
     * {@code MERCHANT_INACTIVE}, both 400 as at the till checkout. Shop first, as
     * the checkout checks them.
     *
     * <p>Reads the merchant without throwing: an unknown or another tenant's
     * merchant is left to the refusal that already answers it, so no existing
     * answer moves. The read is the one {@link #requireMayRedeemAt} makes a few
     * lines later, served from the same persistence context.
     *
     * <p>Before saying a place is closed, the caller must be entitled to redeem
     * there ({@link #requireMayRedeemAt}): a staff caller naming a merchant it
     * does not administer is refused {@code NOT_MERCHANT_OWNER} and learns
     * nothing about that merchant's state.
     *
     * <p>Not called for the partner API. A partner redeems only at its own linked
     * ESCROW merchant, which the partner link (its own switch) governs; its
     * vouchers are already paid for and its sale ({@code generate}) does not
     * read the merchant's status, so refusing here alone would let a partner sell
     * a voucher nobody can spend. The partner API's answer for a switched-off
     * merchant is the owner's call, with the sale and the redeem together.
     */
    private void requireOpenForVouchers(UUID tenantId, UUID merchantId, boolean staffCaller) {
        UUID shopId = CallerDetails.currentShopId();
        com.innbucks.loyaltyservice.entity.Shop shop = shopId == null || shops == null ? null
                : shops.findById(shopId).filter(s -> tenantId.equals(s.getTenantId())).orElse(null);
        boolean shopClosed = shop != null && !takesVouchers(shop);
        boolean merchantClosed = !shopClosed && merchants.findInTenant(tenantId, merchantId)
                .map(m -> !takesVouchers(m)).orElse(false);
        if (!shopClosed && !merchantClosed) {
            return;
        }
        requireMayRedeemAt(tenantId, merchantId, staffCaller);
        if (shopClosed) {
            throw LoyaltyException.badRequest(SHOP_INACTIVE, SHOP_INACTIVE_MESSAGE);
        }
        throw LoyaltyException.badRequest(MERCHANT_INACTIVE, MERCHANT_INACTIVE_MESSAGE);
    }

    private com.innbucks.loyaltyservice.repository.ShopRepository shops;

    // The kill switches (2026-12-18). Setter-injected: a VoucherService built by
    // hand in a unit test checks nothing, exactly as before.
    private KillSwitches killSwitches = KillSwitches.allOpen();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setKillSwitches(KillSwitches killSwitches) {
        this.killSwitches = killSwitches == null ? KillSwitches.allOpen() : killSwitches;
    }

    /** Setter-injected so a VoucherService built by hand in a unit test runs without it (no shop pin is read). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setShops(com.innbucks.loyaltyservice.repository.ShopRepository shops) {
        this.shops = shops;
    }

    private void requireMayRedeemAt(UUID tenantId, UUID merchantId, boolean staffCaller) {
        if (staffCaller) {
            merchantAuthz.requireCallerAdministersMerchant(tenantId, merchantId);
        } else {
            merchants.requireMerchant(tenantId, merchantId);
        }
    }

    /**
     * What the voucher has left to spend (V61). The stored balance when there is
     * one; for a legacy row with none, its face value while it still has a use
     * and zero once spent — and null only when such a row has no face value
     * either, which is then spent whole with nothing to quote.
     */
    static BigDecimal remainingBalanceOf(Voucher v) {
        if (v.getRemainingBalance() != null) {
            return v.getRemainingBalance();
        }
        if (v.getUsesRemaining() <= 0) {
            return BigDecimal.ZERO;
        }
        return v.getValue();
    }

    /**
     * The USD share of a voucher's issue-time liability that taking its balance
     * from {@code before} to {@code after} consumed: B(before) − B(after), where
     * B(x) = x × base / face, rounded to the column's 4 places, with B(face) =
     * base and B(0) = 0 exactly.
     *
     * <p>Because every use subtracts the SAME function at the two ends of its own
     * step, a voucher's uses telescope: whatever amounts they took, in whatever
     * order, they sum to exactly B(face) − B(0) = the voucher's base value. That
     * is the property the merchant-360 "value redeemed" relies on. Rounding each
     * use's amount on its own would let the per-use figures drift a few
     * hundredths of a cent from the liability they add up to. Never re-converted
     * at today's FX rate — V38 froze the voucher's USD worth when it was issued.
     *
     * @return null when the voucher has no base value or no face value to scale by
     */
    static BigDecimal baseShare(BigDecimal face, BigDecimal base, BigDecimal before, BigDecimal after) {
        if (face == null || base == null || before == null || after == null || face.signum() <= 0) {
            return null;
        }
        return baseAt(face, base, before).subtract(baseAt(face, base, after));
    }

    private static BigDecimal baseAt(BigDecimal face, BigDecimal base, BigDecimal balance) {
        if (balance.signum() <= 0) {
            return BigDecimal.ZERO.setScale(4, java.math.RoundingMode.UNNECESSARY);
        }
        if (balance.compareTo(face) >= 0) {
            return base.setScale(4, java.math.RoundingMode.HALF_UP);
        }
        return balance.multiply(base).divide(face, 4, java.math.RoundingMode.HALF_UP);
    }

    /** The idempotency key as stored: stripped, and blank means none. */
    private static String referenceOf(Dtos.RedeemVoucherRequest req) {
        String ref = req.reference();
        if (ref == null || ref.isBlank()) {
            return null;
        }
        return ref.strip();
    }

    /**
     * A redemption amount must be positive money in whole cents. The DTO's
     * {@code @Positive} covers the sign at the HTTP edge; this repeats it for
     * in-process callers and adds the precision rule, with the same domain code
     * the purchase-order path uses for the same rule.
     */
    private static void requireRedeemableAmount(BigDecimal amount) {
        if (amount == null) {
            return;
        }
        if (amount.signum() <= 0) {
            throw LoyaltyException.badRequest("INVALID_AMOUNT",
                    "A redemption amount must be greater than zero.");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            throw LoyaltyException.badRequest("AMOUNT_PRECISION",
                    "A redemption amount cannot carry fractions of a cent.");
        }
    }

    /**
     * The stored outcome of an earlier use with the same reference, answered
     * again with {@code replayed: true}. Nothing is spent, written, counted or
     * sent: the balance, status and amount come from the ORIGINAL row, so a
     * retry after later uses still describes the use it is retrying.
     */
    private Dtos.RedemptionResponse replayOf(Voucher v, VoucherRedemption original, String sentReference) {
        BigDecimal after = original.getBalanceAfter();
        boolean spent = after == null || after.signum() <= 0;
        // The reference the caller SENT: a customer's is stored in their own
        // namespace (FC-91), and their answer must not change shape because of
        // it. For a till and a partner the two are the same string.
        return new Dtos.RedemptionResponse(original.getId(), v.getId(),
                (spent ? Voucher.Status.REDEEMED : Voucher.Status.PARTIALLY_USED).name(),
                spent ? 0 : 1, original.getAmount(), original.getRedeemedAt(), after, v.getCurrency(),
                sentReference, true);
    }

    /**
     * The namespace a customer's voucher reference is kept in (FC-91): the
     * voucher holder's loyalty account, which is the caller (a customer redeems
     * only a voucher held by the phone their token proves). Every voucher issued
     * to a phone gets that account at issue (a PENDING one if need be), so it is
     * there for every holder voucher but a legacy one whose phone never had an
     * account in this program; that one falls back to the voucher's own id,
     * which is just as stable for the customer's retry.
     */
    private UUID customerNamespace(Voucher v) {
        return holderAccount(v).map(LoyaltyUser::getId).orElseGet(v::getId);
    }

    /**
     * Records a SUCCESSFUL redemption, inside the redeeming transaction — which
     * is exactly where it belongs: if the redemption rolls back, the row saying
     * it happened must roll back with it.
     *
     * <p>Refusals are the mirror image and go through
     * {@link #rejectRedemption} instead.
     */
    private VoucherRedemption recordSuccessfulUse(Voucher v, UUID merchantId, Dtos.RedeemVoucherRequest req,
                                                  String reference, BigDecimal amount, BigDecimal baseAmount,
                                                  BigDecimal balanceAfter, boolean firstUse,
                                                  PartnerRedeemScope partner) {
        VoucherRedemption r = new VoucherRedemption();
        r.setTenantId(v.getTenantId());
        r.setVoucherId(v.getId());
        r.setUserId(req.userId());
        r.setMerchantId(merchantId);
        r.setOutletCode(req.outletCode());
        r.setIpAddress(req.ipAddress());
        r.setDeviceFingerprint(req.deviceFingerprint());
        r.setResult(VoucherRedemption.Result.SUCCESS);
        r.setAmount(amount);
        r.setBaseAmount(baseAmount);
        r.setBalanceAfter(balanceAfter);
        r.setReference(reference);
        r.setFirstUse(firstUse);
        if (partner == null) {
            // Who made the use (V75, FC-91), from the verified token only: what
            // a till's retry under the same reference is checked against. A
            // partner's use is named by partner_id below and carries none.
            r.setRedeemedBy(CallerDetails.currentUserId());
            r.setShopId(CallerDetails.currentShopId());
            r.setPostedByStaff(CallerDetails.currentPosterIsStaff());
        }
        if (partner != null) {
            // The used amount is owed to the merchant from holding; the
            // settlement runs after this commits (PartnerVoucherService).
            r.setPartnerId(partner.partnerId());
            r.setEndUserRef(partner.endUserRef());
            r.setChannel(partner.channel());
            r.setTerminalId(partner.terminalId());
            r.setSettlementStatus(VoucherRedemption.SettlementStatus.PENDING);
        }
        if (reference == null) {
            return redemptions.save(r);
        }
        // With a reference, flush NOW so a duplicate trips the unique index here,
        // where it can be told apart, rather than at commit. Only the reference
        // index is a race; any other integrity failure is a bug and propagates.
        try {
            return redemptions.saveAndFlush(r);
        } catch (org.springframework.dao.DataIntegrityViolationException dup) {
            if (isReferenceConflict(dup)) {
                throw new com.innbucks.loyaltyservice.exception.VoucherRedemptionRaceException();
            }
            throw dup;
        }
    }

    private static boolean isReferenceConflict(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains("uq_voucher_redemption_merchant_reference")) {
                return true;
            }
        }
        return false;
    }

    private void rejectRedemption(Voucher v, UUID merchantId, Dtos.RedeemVoucherRequest req,
                                  String reason) {
        rejectRedemption(v, merchantId, req, reason, false);
    }

    /**
     * Records a REFUSED redemption. Every caller throws immediately afterwards,
     * so the row cannot be written here: it would roll back with the refusal it
     * exists to document, which is precisely what used to happen — six branches
     * wrote REJECTED rows and {@code voucher_redemptions} could only ever hold
     * SUCCESS.
     *
     * <p>Publishing instead defers the write to after this transaction has rolled
     * back and released the voucher's write lock. {@code
     * VoucherRedemptionRejectedEvent} explains why the lock rules out the
     * {@code REQUIRES_NEW} trick {@code FraudService.record} uses one line away.
     *
     * @param markExpired also flip the voucher to EXPIRED once the lock is gone —
     *                    the expiry branch only, honouring the Swagger's promise.
     */
    private void rejectRedemption(Voucher v, UUID merchantId, Dtos.RedeemVoucherRequest req,
                                  String reason, boolean markExpired) {
        rejectRedemption(v, merchantId, req, reason, markExpired, true);
    }

    /** ... with {@code recordRow} false when the caller's refusal-evidence budget is spent. */
    private void rejectRedemption(Voucher v, UUID merchantId, Dtos.RedeemVoucherRequest req,
                                  String reason, boolean markExpired, boolean recordRow) {
        events.publishEvent(new com.innbucks.loyaltyservice.integration.VoucherRedemptionRejectedEvent(
                v.getTenantId(), v.getId(), req.userId(), merchantId, req.outletCode(),
                req.ipAddress(), req.deviceFingerprint(), reason, markExpired,
                CallerDetails.currentUserId(), CallerDetails.currentShopId(),
                CallerDetails.currentPosterIsStaff(), recordRow));
    }

    private static UUID partnerIdOf(PartnerRedeemScope partner) {
        return partner == null ? null : partner.partnerId();
    }

    // EXPIRED / REVOKED / ALREADY_REDEEMED evidence per caller (2026-12-17).
    // Setter-injected so a VoucherService built by hand records every refusal.
    private RefusalEvidenceBudget refusalEvidence = RefusalEvidenceBudget.off();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRefusalEvidence(RefusalEvidenceBudget refusalEvidence) {
        this.refusalEvidence = refusalEvidence;
    }

    public void revoke(UUID tenantId, UUID voucherId) {
        Voucher v = vouchers.findById(voucherId)
                .orElseThrow(() -> LoyaltyException.notFound("voucher"));
        if (!v.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "wrong tenant");
        }
        // Revoking a partner voucher must refund its held value to the payer,
        // which arrives with the real money movement. Until then it is refused
        // rather than voided with the money left in holding.
        if (v.getPartnerId() != null) {
            throw LoyaltyException.conflict("PARTNER_VOUCHER",
                    "This voucher is managed through its partner and can't be revoked here yet.");
        }
        // Object-level merchant ownership (F05), mirroring issue and redeem. The
        // old guard only compared a SHOP_ADMIN's pinned merchantId claim, so a
        // MERCHANT_ADMIN — which carries NO merchantId claim by design (V51) —
        // slipped through and could void any merchant's voucher in a shared
        // tenant. requireCallerAdministersMerchant resolves the merchant admin's
        // organization too (SHOP_ADMIN still pinned, SUPER_ADMIN exempt),
        // throwing NOT_MERCHANT_OWNER otherwise. A null-merchant voucher (if any)
        // keeps the old tenant-only behaviour.
        if (v.getMerchantId() != null) {
            merchantAuthz.requireCallerAdministersMerchant(tenantId, v.getMerchantId());
        }
        // Per-operator cap (2026-12-18): after every check, before the write.
        Voucher.Status before = v.getStatus();
        if (actionLimits != null) {
            actionLimits.spend(VoucherActionLimits.Action.REVOKE);
        }
        v.setStatus(Voucher.Status.REVOKED);
        // A PAID voucher that still held value is never revoked silently: the
        // holder is told (no code) and it is counted. Whether staff may revoke
        // one at all is the owner's open decision, so it is not refused.
        if (actionLimits != null && Voucher.LIVE_STATUSES.contains(before) && actionLimits.isPaid(v.getId())) {
            actionLimits.revokedPaid(v, holderPhone(v));
        }
    }

    /**
     * Hand a voucher to another customer. <b>Single hop</b>: the lifecycle is
     * issued → transferred → redeemed, and the recipient of a transfer cannot
     * pass it on again.
     *
     * <p>Why single hop, since it is the whole point of this method: a voucher
     * carries a merchant's liability at a value frozen at issuance. A freely
     * circulating voucher becomes a bearer instrument — it can be sold on, and
     * the merchant loses any link between who was given the incentive and who
     * eventually redeems it, which is exactly what the issue-side fee is priced
     * against. One hop covers the real use case (I can't use this, take it)
     * without turning the voucher into currency.
     *
     * <p>The rule is enforced by {@code transferredAt != null}, under a
     * pessimistic lock. The lock is not optional: without it two concurrent
     * transfers of the same voucher could both read a null
     * {@code transferredAt}, and only the {@code @Version} check would stand
     * between them and a voucher delivered to two different people.
     */
    public Dtos.VoucherResponse transfer(UUID tenantId, UUID voucherId, Dtos.VoucherTransferRequest req) {
        // A suspended tenant moves no voucher (2026-12-18), before anything is read.
        killSwitches.requireTenantOpen(tenantId);
        boolean hasToUserId = req.toUserId() != null;
        boolean hasToPhone = req.toPhone() != null && !req.toPhone().isBlank();
        if (hasToUserId == hasToPhone) {
            throw LoyaltyException.badRequest("RECIPIENT_REQUIRED",
                    "supply exactly one of toUserId or toPhone");
        }
        // A typed recipient must be a local mobile (2026-12-16), as for a points
        // transfer (FC-84): the transfer creates an account for the number and
        // texts it. Checked before the voucher is locked or anything is written.
        if (hasToPhone) {
            userService.normalizeLocalMobile(req.toPhone(), UserService.VOUCHER_RECIPIENT_NOT_LOCAL_MOBILE);
        }

        Voucher v = vouchers.lockById(voucherId)
                .orElseThrow(() -> LoyaltyException.notFound("voucher"));
        // A customer naming a voucher that is not theirs gets the unknown
        // voucher's 404, word for word (2026-12-17), and before the tenant and
        // partner checks: their 403 CROSS_TENANT and 409 VOUCHER_NOT_TRANSFERABLE
        // also told a customer the id exists. The holder, and staff acting for
        // one, get every answer they had.
        if (AccessPolicy.customerNamesAnotherHoldersVoucher(() -> holderPhone(v), TRANSFER_STAFF_ROLES)) {
            countHiddenFromCustomer(com.innbucks.loyaltyservice.config.DataExposureMetrics.ENDPOINT_TRANSFER);
            throw LoyaltyException.notFound("voucher");
        }
        if (!v.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "wrong tenant");
        }
        // A partner voucher's refund goes to whoever PAID for it, so it never
        // changes holder (V62).
        if (v.getPartnerId() != null) {
            throw LoyaltyException.conflict("VOUCHER_NOT_TRANSFERABLE", "This voucher can't be transferred.");
        }
        // Only the current holder may pass it on, or an admin of the voucher's
        // own merchant acting for them. NOT the view helper: that one lets any
        // staff role through, SHOP_USER included, and a transfer re-points the
        // voucher's code at a phone the caller chooses.
        boolean staffActing = requireCallerMayTransferVoucher(tenantId, v);

        // A voucher under a fraud hold does not move (V82, 2026-12-16). Without
        // this, a held holder (who can no longer redeem) passed the voucher to
        // an accomplice, whose own account then redeemed it. The hold is the
        // phone's (PhoneHoldService); a holder account BLOCKED before V82 counts
        // the same. Refused for everyone, staff included: lift the hold first.
        if (holderUnderFraudHold(v)) {
            throw LoyaltyException.forbidden("USER_BLOCKED",
                    "This voucher's account is currently suspended. Please contact support.");
        }

        // THE single-hop rule.
        if (v.getTransferredAt() != null) {
            throw LoyaltyException.badRequest("VOUCHER_ALREADY_TRANSFERRED",
                    "This voucher has already been transferred once and can't be passed on again.");
        }

        // Only a live, wholly-unused voucher can move. PARTIALLY_USED is
        // deliberately refused alongside the terminal states: the original
        // holder has already consumed part of the value, so handing over the
        // remainder splits one voucher's benefit across two people and makes
        // the redemption trail ambiguous about who received what.
        if (v.getStatus() != Voucher.Status.ISSUED
                && v.getStatus() != Voucher.Status.VIEWED) {
            throw LoyaltyException.badRequest("VOUCHER_NOT_TRANSFERABLE",
                    "Only an unused voucher can be transferred (this one is " + v.getStatus() + ").");
        }
        if (v.getExpiresAt() != null && v.getExpiresAt().isBefore(Instant.now())) {
            throw LoyaltyException.badRequest("VOUCHER_EXPIRED",
                    "This voucher has expired and can't be transferred.");
        }

        var recipient = hasToUserId
                ? userService.require(tenantId, req.toUserId())
                : userService.findOrCreatePending(tenantId, req.toPhone(), v.getMerchantId());

        // Compare on phone, not user id: a customer can hold one LoyaltyUser
        // projection per tenant, so id-equality alone would let someone
        // "transfer" a voucher to themselves via a sibling projection.
        if (recipient.getPhoneNumber().equals(v.getAssigneePhone())
                || (v.getAssignedUserId() != null && v.getAssignedUserId().equals(recipient.getId()))) {
            throw LoyaltyException.badRequest("SELF_TRANSFER",
                    "You can't transfer a voucher to yourself.");
        }
        // Staff moving a CUSTOMER's voucher may not move it to themselves. The
        // recipient gets the rotated code, so this is the one transfer shape
        // that turns support into taking the voucher. Compared on the caller's
        // phone claim, with the same whitespace-insensitive key the SELF_EARN
        // guard uses; a staff token with no phone claim cannot be compared and
        // passes, exactly as it does there.
        if (staffActing) {
            // Per-operator cap (2026-12-18): a staff transfer re-points a
            // customer's voucher, so one operator may do only so many a day.
            if (actionLimits != null) {
                actionLimits.spend(VoucherActionLimits.Action.TRANSFER);
            }
            // The raw claim on purpose: a match can only REFUSE, and a staff
            // member's typed phone is the one they would move it to.
            String callerKey = StaffRegistry.compareKey(CallerDetails.currentUnprovenPhoneClaim());
            if (callerKey != null && callerKey.equals(StaffRegistry.compareKey(recipient.getPhoneNumber()))) {
                // Written after the transfer's transaction has ended (security
                // hardening batch, 2026-12-09): both transfer endpoints open a
                // FraudEvidence scope, so this REQUIRES_NEW write never takes a
                // second connection while this one, and the voucher's row lock,
                // are held. Never throws.
                FraudEvidence.record(fraud, tenantId, null, v.getMerchantId(), null,
                        FraudAttempt.Reason.STAFF_RECIPIENT,
                        "staff transfer of voucher " + v.getId() + " to the caller's own phone",
                        null, null);
                throw LoyaltyException.forbidden("STAFF_RECIPIENT",
                        "Staff can't transfer a customer's voucher to their own phone.");
            }
        }

        UUID fromUserId = v.getAssignedUserId();
        String fromPhone = v.getAssigneePhone();

        v.setTransferredAt(Instant.now());
        v.setTransferredFromUserId(fromUserId);
        v.setTransferredFromPhone(fromPhone);

        v.setAssignedUserId(recipient.getId());
        v.setAssigneePhone(recipient.getPhoneNumber());
        // The note is the sender's, not the recipient's name — don't let it
        // overwrite assigneeName with something that isn't a name.
        v.setAssigneeName(null);

        // Rotate the code + recompute its signature on transfer. Reassigning the
        // voucher above changes WHO owns it, but the old code was already in the
        // SENDER's hands — they saw it in-app and (for delivered vouchers) got it
        // by WhatsApp/SMS at issuance. Left unchanged, the previous holder could
        // still walk into a shop and redeem a voucher they've given away, draining
        // the value from the person they handed it to (redeem is keyed by the code,
        // not by who presents it). Minting a fresh code and re-signing it makes the
        // sender's copy dead the instant this transfer commits; only the new
        // assignee can retrieve the new code — they're now the voucher's owner for
        // callerMayMarkViewed and for the tenant-scoped activeForPhone the
        // customer app reads.
        String rotatedCode = uniqueCode();
        v.setCode(rotatedCode);
        v.setSignature(signer.sign(signPayload(tenantId, v.getTemplateId(), rotatedCode)));

        // Clear the pre-expiry warning stamp. It records that the PREVIOUS
        // holder was warned; leaving it set would make ExpiryWarningSweeper skip
        // the new holder entirely, so they'd never hear the voucher was about to
        // lapse. The lifecycle timestamps (delivered/viewed) are left alone —
        // they are history, and history is not the new holder's to reset.
        v.setExpiryWarnedAt(null);

        log.info("Voucher transferred voucherId={} from={} to={} tenantId={}",
                v.getId(), MsisdnMasking.mask(fromPhone),
                MsisdnMasking.mask(recipient.getPhoneNumber()), tenantId);

        // Both sides are told. Without the RECEIVED message the transfer is
        // silent: the voucher lands in a wallet the recipient has no reason to
        // open, and vouchers still expire (365d default) even though points no
        // longer do — so a silent transfer can simply lapse unused, which
        // defeats the whole point of handing it over. The SENT message is the
        // sender's only confirmation that a phone number they typed by hand
        // resolved to the person they meant.
        //
        // Both are @Async and best-effort: a notification failure must never
        // roll back a transfer that has already happened. And all three are
        // handed off only AFTER this transaction commits (AfterCommit): a
        // transfer that rolls back must not have told anyone it happened, nor
        // sent its rotated code out.
        java.time.LocalDate expiresOn = v.getExpiresAt() == null
                ? null
                : v.getExpiresAt().atZone(java.time.ZoneOffset.UTC).toLocalDate();
        String recipientPhone = recipient.getPhoneNumber();
        java.math.BigDecimal value = v.getValue();
        String currency = v.getCurrency();
        UUID voucherMerchantId = v.getMerchantId();
        AfterCommit.run(() -> {
            memberNotifier.notifyVoucherReceived(recipientPhone, value, currency, expiresOn);
            // Staff moved it (2026-12-18): the previous holder did not send it,
            // so "You sent" would be false; they are told who did.
            if (staffActing) {
                memberNotifier.notifyVoucherMovedByStaff(voucherMerchantId, fromPhone, value, currency);
            } else {
                memberNotifier.notifyVoucherSent(fromPhone, value, currency);
            }

            // Hand the ROTATED code to the new holder the same way issuance does
            // — best-effort WhatsApp/SMS. The sender's old code is now dead, so
            // the recipient needs a route to the new one; the in-app view
            // (activeForPhone → toResponse) is the primary path, this is the
            // out-of-band mirror.
            notifications.deliver(v, recipientPhone);
        });

        // Redact the code from the transfer RESPONSE. The response goes to the
        // CALLER — the sender (a CUSTOMER handing off their own voucher) or staff
        // acting on their behalf — neither of whom should now hold the rotated
        // code, or the rotation above would be pointless. The recipient reads it
        // in-app as the voucher's new assignee.
        return toResponse(v).withoutCode();
    }

    @Transactional(readOnly = true)
    public List<Dtos.VoucherResponse> activeForUser(UUID userId) {
        return vouchers.findByAssignedUserIdAndStatusIn(userId, Voucher.LIVE_STATUSES)
                .stream().map(VoucherService::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public Page<Dtos.VoucherResponse> activeForUser(UUID userId, Pageable pageable) {
        return vouchers.findByAssignedUserIdAndStatusIn(userId, Voucher.LIVE_STATUSES, pageable)
                .map(VoucherService::toResponse);
    }

    /**
     * Active vouchers for a phone, scoped STRICTLY to the caller's tenant
     * (X-Tenant-Id). A phone can have a LoyaltyUser projection in several
     * tenants, but this endpoint must only ever return vouchers that belong to
     * the tenant on the request — resolving the phone's user via the
     * tenant-keyed unique lookup ({@code (tenantId, phoneNumber)}) guarantees
     * that. Without this scoping any cashier/admin in one tenant could
     * enumerate a customer's voucher codes and values across every tenant on
     * the platform (OWASP A01 cross-tenant enumeration). Returns an empty page
     * when the phone has no projection in this tenant (rather than 404) so the
     * customer-app UI can render "no vouchers yet" cleanly.
     */
    @Transactional(readOnly = true)
    public Page<Dtos.VoucherResponse> activeForPhone(UUID tenantId, String phoneNumber, Pageable pageable) {
        // Projections store E.164; a number typed "0771…" or "771…" must find the
        // same customer. An unparseable number is looked up as typed (an empty
        // page, as before) rather than refused.
        String key = phoneNumber;
        try {
            String normalized = userService.normalizePhone(phoneNumber);
            if (normalized != null) key = normalized;
        } catch (RuntimeException notAPhone) {
            // looked up as typed
        }
        return users.findByTenantIdAndPhoneNumber(tenantId, key)
                .map(u -> vouchers.findByAssignedUserIdAndStatusIn(u.getId(), Voucher.LIVE_STATUSES, pageable)
                        .map(VoucherService::toResponse))
                .orElseGet(() -> org.springframework.data.domain.Page.empty(pageable));
    }

    @Transactional(readOnly = true)
    public List<Dtos.VoucherResponse> findByStatus(UUID tenantId, Voucher.Status status) {
        return vouchers.findByTenantIdAndStatus(tenantId, status).stream()
                .map(VoucherService::toResponse).toList();
    }

    /** {@link #findByStatus(UUID, Voucher.Status, Pageable)} narrowed to a
     *  merchant scope ({@code null} = every merchant, empty = nothing). */
    @Transactional(readOnly = true)
    public Page<Dtos.VoucherResponse> findByStatus(UUID tenantId, java.util.Set<UUID> merchantScope,
                                                   Voucher.Status status, Pageable pageable) {
        if (merchantScope == null) {
            return findByStatus(tenantId, status, pageable);
        }
        if (merchantScope.isEmpty()) {
            return Page.empty(pageable);
        }
        return vouchers.findByTenantIdAndMerchantIdInAndStatus(tenantId, merchantScope, status, pageable)
                .map(VoucherService::toResponse);
    }

    @Transactional(readOnly = true)
    public Page<Dtos.VoucherResponse> findByStatus(UUID tenantId, Voucher.Status status, Pageable pageable) {
        return vouchers.findByTenantIdAndStatus(tenantId, status, pageable)
                .map(VoucherService::toResponse);
    }

    /**
     * The one mapper from a voucher to the API's shape. A PARTNER voucher's code
     * is withheld here from every caller but SUPER_ADMIN and the holder on their
     * own customer session, and its last 4 set instead (FC-79, owner decision
     * 2026-12-08): every read that lists or returns a voucher comes through this
     * method, so none can show the code by forgetting to hide it. This mapper
     * cannot know the caller's merchants, so each read edge then keeps the last
     * 4 only for that merchant's own staff ({@code PartnerVoucherCodes.last4Shown}). An ordinary
     * voucher maps exactly as before. The partner's own surfaces read the code
     * from the entity, never from here.
     */
    public static Dtos.VoucherResponse toResponse(Voucher v) {
        boolean codeWithheld = PartnerVoucherCodes.withheld(v.getPartnerId(), v.getAssigneePhone());
        return new Dtos.VoucherResponse(v.getId(), codeWithheld ? null : v.getCode(), v.getStatus().name(),
                v.getVoucherType() == null ? null : v.getVoucherType().name(),
                v.getMerchantId(), v.getShopId(),
                v.getBatchId(), v.getCampaignSource(),
                v.getAssignedUserId(), v.getAssigneePhone(), v.getAssigneeName(),
                v.getSenderName(), v.getSenderPhone(),
                v.getIssuerUserId(), v.getIssuerPhone(), v.getIssuerEmail(),
                v.getUsesRemaining(),
                v.getValue(), v.getCurrency(), v.getBaseValue(),
                v.getIssuedAt(), v.getDeliveredAt(), v.getViewedAt(),
                v.getRedeemedAt(), v.getTransferredAt(), v.getExpiresAt(),
                v.getTransferredFromUserId(), v.getTransferredFromPhone(),
                v.getRemainingBalance(), v.getTenantId(),
                v.getRedeemScope() == null ? null : v.getRedeemScope().name(),
                codeWithheld ? PartnerVoucherCodes.last4(v.getCode()) : null,
                // 2026-12-14: tells the app a partner voucher is spent only
                // through its partner. Shown to whoever sees its whole code
                // (holder, SUPER_ADMIN) and nobody else, so a till's view of a
                // customer's vouchers gains no key.
                v.getPartnerId() != null && !codeWithheld ? PARTNER_REDEEMABLE_IN : null);
    }

    /** 409: a partner voucher's holder redeeming it in the app (2026-12-14). */
    public static final String PARTNER_VOUCHER = "PARTNER_VOUCHER";

    /** {@code VoucherResponse.redeemableIn} of a partner voucher. */
    public static final String PARTNER_REDEEMABLE_IN = "PARTNER";
}

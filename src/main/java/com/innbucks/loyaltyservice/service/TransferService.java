package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LimitMode;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.config.TransferProperties;
import com.innbucks.loyaltyservice.repository.PointsLedgerRepository;
import com.innbucks.loyaltyservice.util.AfterCommit;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.util.HtmlSanitizer;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Service
@Transactional
@lombok.extern.slf4j.Slf4j
public class TransferService {

    private final UserService users;
    private final WalletService walletService;
    private final LoyaltyTransactionRepository transactions;
    private final MerchantRepository merchants;
    private final com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier;

    // FC-84: the transfer floor and the per-sender count. Setter-injected so a
    // TransferService built by hand in a unit test keeps working: it then gets
    // the default floor (1 whole point) and no count (no ledger to count).
    private TransferProperties limits = TransferProperties.defaults();
    private PointsLedgerRepository ledger;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLimits(TransferProperties limits, PointsLedgerRepository ledger) {
        this.limits = limits == null ? TransferProperties.defaults() : limits;
        this.ledger = ledger;
    }

    /** Ledger reason of a transfer's debit leg; counted by the per-sender limit. */
    static final String TRANSFER_OUT = "transfer-out";

    // The value limits (2026-12-16): how many points one transfer, and one
    // sender's wallet in the window, may move. They report through the metrics,
    // so a TransferService built by hand in a unit test (no metrics wired) checks
    // no value limit, exactly as before they existed.
    private LimitBreaches valueBreaches;

    @org.springframework.beans.factory.annotation.Autowired
    public void setValueLimitMetrics(LoyaltyMetrics metrics) {
        this.valueBreaches = metrics == null ? null
                : new LimitBreaches(log, "Transfer value limit", metrics::incTransferValueLimit,
                        java.time.Clock.systemUTC());
    }

    /** {@code check} tag values of {@code loyalty.transfer.value_limit}. */
    static final String PER_TRANSFER = "per_transfer";
    static final String PER_WINDOW = "per_window";

    // The kill switches (2026-12-18). Setter-injected: a TransferService built by
    // hand in a unit test checks nothing, exactly as before.
    private KillSwitches killSwitches = KillSwitches.allOpen();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setKillSwitches(KillSwitches killSwitches) {
        this.killSwitches = killSwitches == null ? KillSwitches.allOpen() : killSwitches;
    }

    public TransferService(UserService users, WalletService walletService,
                           LoyaltyTransactionRepository transactions,
                           MerchantRepository merchants,
                           com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier) {
        this.users = users;
        this.walletService = walletService;
        this.transactions = transactions;
        this.merchants = merchants;
        this.memberNotifier = memberNotifier;
    }

    /**
     * P2P transfer initiated directly by the wallet owner
     * ({@code POST /loyalty/transfer}). The caller MUST own the sender wallet —
     * see the {@code enforceCallerOwnership} overload for why there is no admin
     * bypass here.
     */
    public BigDecimal transfer(UUID tenantId, Dtos.TransferRequest req) {
        return transfer(tenantId, req, true);
    }

    /**
     * @param enforceCallerOwnership when true, the authenticated caller must BE
     *        the sender (strict ownership, no admin bypass). Pass false ONLY from
     *        a path that has already established the sender's authorization by
     *        another trust boundary — today just the P2P transfer-QR consume, where
     *        {@code QrService.issue} already required the sender to own the source
     *        (strict) before the single-use, HMAC-signed token could be minted, so
     *        the token itself is the sender's consent and the recipient who scans
     *        it is legitimately not the sender.
     *
     *        <p><b>Why no admin bypass on the direct path.</b> This used to call
     *        {@code requireCallerOwnsOrIsAdmin}, which let a MERCHANT_ADMIN /
     *        SHOP_ADMIN transfer FROM any customer's wallet to an
     *        attacker-controlled phone — a wallet-drain, and exactly the hijack
     *        {@code UserService.requireCallerOwns} warns about (the QR transfer
     *        path already used the strict check for this reason). Genuine ops
     *        corrections go through a manual ADJUSTMENT, which is capped and
     *        audited; a silent admin-initiated transfer to an arbitrary recipient
     *        is not a sanctioned tool.
     */
    public BigDecimal transfer(UUID tenantId, Dtos.TransferRequest req, boolean enforceCallerOwnership) {
        // The runtime off-switch and the tenant suspension (2026-12-18, "Kill
        // switches that act"), before anything is read: the direct transfer, a
        // transfer QR's consume and the public test send all pass here.
        killSwitches.require(KillSwitches.Feature.TRANSFERS);
        killSwitches.requireTenantOpen(tenantId);
        if (req.points() == null || req.points().signum() <= 0) {
            throw LoyaltyException.badRequest("BAD_AMOUNT", "Please enter an amount greater than zero.");
        }
        requireTransferablePoints(req.points(), limits.minPoints());
        // Recipient may be a UUID (registered) or a phone (auto-enrol as PENDING).
        boolean hasToUserId = req.toUserId() != null;
        boolean hasToPhone = req.toPhone() != null && !req.toPhone().isBlank();
        if (hasToUserId == hasToPhone) {
            throw LoyaltyException.badRequest("RECIPIENT_REQUIRED",
                    "supply exactly one of toUserId or toPhone");
        }

        var sender = users.require(tenantId, req.fromUserId());
        // The caller must OWN the sender wallet — strictly, with no admin bypass
        // (see the overload's javadoc). The QR consume path passes
        // enforceCallerOwnership=false because QrService.issue already proved the
        // sender's ownership when the token was minted.
        //
        // BEFORE the spend gate, deliberately: the gate can ask the InnBucks
        // directory and register the phone (V44 on-demand check), so a caller
        // naming someone else's account must be refused before it can make
        // loyalty do either on that account's behalf — and before it can learn
        // that account's state from USER_PENDING / USER_BLOCKED.
        if (enforceCallerOwnership) {
            users.requireCallerOwns(sender);
        }
        // Senders cannot be PENDING — you must be registered to spend.
        users.requireSpendable(sender);
        // The per-sender count (FC-84) and the value limits (2026-12-16) before
        // the recipient is resolved, so a refused transfer never creates an
        // account for the number it named.
        Wallet from = walletService.mainWallet(sender.getPhoneNumber());
        requireWithinSenderLimits(from, req.points());

        // A phone recipient must be a mobile number of this cell's country
        // (FC-84): a transfer to an unknown number creates an account and sends
        // that number a message, so it may only reach a phone that can be one of
        // our customers. A named account (toUserId) already exists here.
        var recipient = hasToUserId
                ? users.require(tenantId, req.toUserId())
                : users.findOrCreatePending(tenantId, users.normalizeLocalMobile(req.toPhone()),
                        sender.getMerchantId());

        if (sender.getId().equals(recipient.getId())) {
            throw LoyaltyException.badRequest("SELF_TRANSFER", "You can't transfer points to yourself.");
        }

        UUID merchantContext = sender.getMerchantId() != null
                ? sender.getMerchantId()
                : merchants.findByTenantId(tenantId).stream().findFirst()
                    .map(m -> m.getId())
                    .orElseThrow(() -> LoyaltyException.badRequest("NO_MERCHANT_CONTEXT",
                            "tenant has no merchant configured"));

        Wallet to = walletService.mainWallet(recipient.getPhoneNumber());
        // Wallets are global per phone, so two LoyaltyUser projections for the
        // same customer resolve to one wallet — block that as a self-transfer.
        if (from.getId().equals(to.getId())) {
            throw LoyaltyException.badRequest("SELF_TRANSFER", "You can't transfer points to yourself.");
        }

        // Sanitize the caller-supplied transfer note once; it is persisted as the
        // reference on both the debit and credit ledger rows (stored-XSS hardening).
        String reason = HtmlSanitizer.stripAll(req.reason());

        LoyaltyTransaction debit = new LoyaltyTransaction();
        // Attribution (V32): both legs carry the initiating caller.
        debit.setPostedBy(com.innbucks.loyaltyservice.security.CallerDetails.currentUserId());
        debit.setPostedByStaff(com.innbucks.loyaltyservice.security.CallerDetails.currentPosterIsStaff());
        debit.setTenantId(tenantId);
        debit.setMerchantId(merchantContext);
        debit.setUserId(sender.getId());
        debit.setType(TransactionType.TRANSFER);
        debit.setPointsDelta(req.points().negate());
        debit.setReference(reason);
        transactions.save(debit);

        LoyaltyTransaction credit = new LoyaltyTransaction();
        credit.setPostedBy(com.innbucks.loyaltyservice.security.CallerDetails.currentUserId());
        credit.setPostedByStaff(com.innbucks.loyaltyservice.security.CallerDetails.currentPosterIsStaff());
        credit.setTenantId(tenantId);
        credit.setMerchantId(merchantContext);
        credit.setUserId(recipient.getId());
        credit.setType(TransactionType.TRANSFER);
        credit.setPointsDelta(req.points());
        credit.setReference(reason);
        transactions.save(credit);

        // Lock wallets in canonical UUID order to avoid deadlocks when two
        // transfers between the same pair race in opposite directions.
        if (from.getId().compareTo(to.getId()) < 0) {
            walletService.apply(from.getId(), req.points().negate(), debit.getId(), TRANSFER_OUT, tenantId);
            walletService.apply(to.getId(), req.points(), credit.getId(), "transfer-in", tenantId);
        } else {
            walletService.apply(to.getId(), req.points(), credit.getId(), "transfer-in", tenantId);
            walletService.apply(from.getId(), req.points().negate(), debit.getId(), TRANSFER_OUT, tenantId);
        }
        BigDecimal senderBalance = walletService.totalBalance(sender.getPhoneNumber());
        BigDecimal recipientBalance = walletService.totalBalance(recipient.getPhoneNumber());
        // Confirm to the sender and tell the recipient they received points —
        // once this transaction COMMITS, never for a transfer that rolls back.
        String senderPhone = sender.getPhoneNumber();
        String recipientPhone = recipient.getPhoneNumber();
        BigDecimal points = req.points();
        AfterCommit.run(() -> {
            memberNotifier.notifyTransferSent(senderPhone, points, senderBalance);
            memberNotifier.notifyTransferReceived(recipientPhone, points, recipientBalance);
        });
        return senderBalance;
    }


    /**
     * {@link #requireTransferablePoints} at this cell's configured floor, and the
     * per-transfer maximum (2026-12-16, same mode as the transfer's): the
     * transfer QR's issue, so a QR its consume would refuse is never minted.
     */
    public void requireTransferable(BigDecimal points) {
        requireTransferablePoints(points, limits.minPoints());
        if (valueLimitsChecked()) {
            requireWithinPerTransferMaximum(points,
                    "caller " + com.innbucks.loyaltyservice.security.CallerDetails.currentUserId());
        }
    }

    /**
     * FC-84: a transfer moves WHOLE points, at least {@code minPoints}. Shared
     * with the transfer QR's issue, so a QR that could never be consumed is
     * never minted. Before this, 0.00004 points passed the "greater than zero"
     * check, was stored as 0 and still sent "you received points" to any
     * number (and 0.00005 rounded up to 0.0001 on the credit leg).
     */
    public static void requireTransferablePoints(BigDecimal points, BigDecimal minPoints) {
        if (points == null || points.signum() <= 0) {
            throw LoyaltyException.badRequest("BAD_AMOUNT", "Please enter an amount greater than zero.");
        }
        if (points.stripTrailingZeros().scale() > 0) {
            throw LoyaltyException.badRequest("TRANSFER_WHOLE_POINTS_ONLY",
                    "Points can only be transferred in whole numbers.");
        }
        if (points.compareTo(minPoints) < 0) {
            throw LoyaltyException.badRequest("TRANSFER_BELOW_MINIMUM",
                    "You can transfer at least " + minPoints.stripTrailingZeros().toPlainString()
                            + (minPoints.compareTo(BigDecimal.ONE) == 0 ? " point." : " points."));
        }
    }

    /**
     * FC-84: at most {@code maxPerWindow} transfers out of one sender's wallet in
     * {@code window}. The wallet is global per phone, so this is per sender
     * phone across every tenant. Counted from the ledger's transfer-out rows
     * under a transaction-scoped advisory lock on the wallet (the
     * {@code SupportMessageLedger} shape), so a burst of parallel transfers
     * cannot each see room: the second waits, then counts the first. Taken
     * BEFORE either wallet row lock; nothing else takes this lock, so no cycle.
     * A refused transfer writes nothing and does not count.
     *
     * <p>2026-12-16: then the value limits, under the SAME lock (taken once,
     * whichever of the two needs it): at most {@code maxPointsPerTransfer} in one
     * transfer, and at most {@code maxPointsPerWindow} sent out of the wallet in
     * the window, this transfer included. Watch mode by default: counted and
     * logged, never refused, until a host enforces them.
     */
    private void requireWithinSenderLimits(Wallet from, BigDecimal points) {
        int max = limits.maxPerWindow();
        boolean counted = ledger != null && max > 0;
        boolean valueWindow = ledger != null && valueLimitsChecked();
        if (counted || valueWindow) {
            ledger.lockTransferSender(from.getId().toString());
        }
        if (counted) {
            long sent = sentInWindow(from.getId());
            if (sent >= max) {
                throw new LoyaltyException(HttpStatus.TOO_MANY_REQUESTS, "TRANSFER_LIMIT_REACHED",
                        "You've made " + max + " transfers in the last " + describe(limits.window())
                                + ". Please try again later.");
            }
        }
        if (valueLimitsChecked()) {
            requireWithinPerTransferMaximum(points, "wallet " + from.getId());
        }
        if (valueWindow) {
            requireWithinValueWindow(from.getId(), points);
        }
    }

    /** True when the value limits run here: not OFF, and the metrics they report through are wired. */
    private boolean valueLimitsChecked() {
        return valueBreaches != null && limits.valueLimits().checks();
    }

    /** True when the value limits REFUSE here: what the transfer-limits read shows. */
    private boolean valueLimitsEnforced() {
        return valueBreaches != null && limits.valueLimits() == LimitMode.ENFORCE;
    }

    private void requireWithinPerTransferMaximum(BigDecimal points, String subject) {
        BigDecimal max = limits.maxPointsPerTransfer();
        if (points.compareTo(max) > 0 && valueBreaches.breached(limits.valueLimits(), PER_TRANSFER, subject,
                () -> subject + " points=" + points.stripTrailingZeros().toPlainString()
                        + " limit=" + max.toPlainString())) {
            throw LoyaltyException.badRequest("TRANSFER_ABOVE_MAXIMUM",
                    "You can transfer at most " + max.stripTrailingZeros().toPlainString()
                            + (max.compareTo(BigDecimal.ONE) == 0 ? " point" : " points") + " at a time.");
        }
    }

    private void requireWithinValueWindow(UUID walletId, BigDecimal points) {
        BigDecimal max = limits.maxPointsPerWindow();
        BigDecimal sent = pointsSentInWindow(walletId);
        if (sent.add(points).compareTo(max) > 0 && valueBreaches.breached(limits.valueLimits(), PER_WINDOW,
                "wallet " + walletId,
                () -> "wallet " + walletId + " sentInWindow=" + sent.stripTrailingZeros().toPlainString()
                        + " points=" + points.stripTrailingZeros().toPlainString()
                        + " limit=" + max.toPlainString() + " window=" + limits.window())) {
            throw new LoyaltyException(HttpStatus.TOO_MANY_REQUESTS, "TRANSFER_VALUE_LIMIT_REACHED",
                    "You can transfer at most " + max.stripTrailingZeros().toPlainString()
                            + (max.compareTo(BigDecimal.ONE) == 0 ? " point" : " points")
                            + " in " + inHours(limits.window()) + ".");
        }
    }

    /**
     * THE points sent out of one wallet within the window: the negated sum of
     * the ledger's {@code transfer-out} deltas (a debit is negative) since now
     * minus {@code window}, the same rows {@link #sentInWindow} counts. The value
     * limit refuses on it, and the transfer-limits answer shows it when the cell
     * enforces the value limits. Never write a second copy of this query.
     */
    BigDecimal pointsSentInWindow(UUID walletId) {
        BigDecimal sum = ledger.sumDeltaByWalletIdAndReasonSince(
                walletId, TRANSFER_OUT, Instant.now().minus(limits.window()));
        return sum == null ? BigDecimal.ZERO : sum.negate().max(BigDecimal.ZERO);
    }

    /**
     * THE count of transfers out of one wallet within the window: the ledger's
     * {@code transfer-out} rows since now minus {@code window}. The limit above
     * refuses on it, and the Super app's transfer-limits answer
     * ({@link #limitsFor}) shows it, so the two can never disagree. Never write a
     * second copy of this query.
     */
    long sentInWindow(UUID walletId) {
        return ledger.countByWalletIdAndReasonAndCreatedAtGreaterThanEqual(
                walletId, TRANSFER_OUT, Instant.now().minus(limits.window()));
    }

    /**
     * The transfer rules this service enforces, and how much of the count the
     * caller's wallet has used (2026-12-14, {@code GET /loyalty/users/me/transfer-limits}).
     * Advisory: read without the sender lock, so a transfer racing it can make it
     * one out of date; the transfer itself stays the authority. Creates nothing: a
     * phone with no wallet yet has used 0.
     *
     * @param phone the caller's PROVEN phone (the controller resolves it)
     */
    @Transactional(readOnly = true)
    public Dtos.TransferLimitsResponse limitsFor(String phone) {
        boolean counted = ledger != null && limits.maxPerWindow() > 0;
        Integer max = counted ? limits.maxPerWindow() : null;
        Long used = null;
        Long remaining = null;
        if (counted) {
            used = walletService.findMainWallet(phone).map(w -> sentInWindow(w.getId())).orElse(0L);
            remaining = Math.max(0L, max - used);
        }
        // The value limits are shown only where they REFUSE (2026-12-16): in
        // watch or off mode the answer is exactly what it was before them.
        Long maxPointsPerTransfer = null;
        Long maxPointsPerWindow = null;
        Long transferred = null;
        Long left = null;
        if (valueLimitsEnforced()) {
            maxPointsPerTransfer = limits.maxPointsPerTransfer().longValueExact();
            if (ledger != null) {
                maxPointsPerWindow = limits.maxPointsPerWindow().longValueExact();
                // Rounded up: a fraction of a point (only ever before FC-84) never
                // shows more room than the transfer would allow.
                transferred = walletService.findMainWallet(phone)
                        .map(w -> pointsSentInWindow(w.getId()).setScale(0, java.math.RoundingMode.CEILING)
                                .longValueExact())
                        .orElse(0L);
                left = Math.max(0L, maxPointsPerWindow - transferred);
            }
        }
        return new Dtos.TransferLimitsResponse(limits.minPoints().longValueExact(), true, max,
                limits.window().toString(), used, remaining, RECIPIENT_LOCAL_MOBILE, users.recipientCountry(),
                maxPointsPerTransfer, maxPointsPerWindow, transferred, left);
    }

    /** {@code recipientRule}: a {@code toPhone} must be a mobile number of {@code recipientCountry}. */
    public static final String RECIPIENT_LOCAL_MOBILE = "LOCAL_MOBILE";

    static String describe(java.time.Duration window) {
        long hours = window.toHours();
        if (hours > 0 && window.equals(java.time.Duration.ofHours(hours))) {
            return hours == 1 ? "hour" : hours + " hours";
        }
        long minutes = Math.max(1, window.toMinutes());
        return minutes == 1 ? "minute" : minutes + " minutes";
    }

    /** The window with its number: "24 hours", "1 hour"; minutes when it is not whole hours. */
    static String inHours(java.time.Duration window) {
        String d = describe(window);
        return d.equals("hour") || d.equals("minute") ? "1 " + d : d;
    }
}

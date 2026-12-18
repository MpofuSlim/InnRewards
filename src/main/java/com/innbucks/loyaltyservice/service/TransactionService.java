package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.util.AfterCommit;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.EarnChannel;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.util.HtmlSanitizer;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
@lombok.extern.slf4j.Slf4j
public class TransactionService {

    private final LoyaltyTransactionRepository transactions;
    private final UserService users;
    private final MerchantService merchants;
    private final WalletService walletService;
    private final RulesEngine rulesEngine;
    private final com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics;
    private final com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier;
    private final com.innbucks.loyaltyservice.config.LoyaltyProperties props;
    private final FraudService fraud;
    private final StaffRegistry staffRegistry;
    private final com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies;
    private final ExchangeRateService fx;
    private final com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz;

    public TransactionService(LoyaltyTransactionRepository transactions,
                              UserService users,
                              MerchantService merchants,
                              WalletService walletService,
                              RulesEngine rulesEngine,
                              com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics,
                              com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier,
                              com.innbucks.loyaltyservice.config.LoyaltyProperties props,
                              FraudService fraud,
                              StaffRegistry staffRegistry,
                              com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies,
                              ExchangeRateService fx,
                              com.innbucks.loyaltyservice.security.MerchantAuthz merchantAuthz) {
        this.transactions = transactions;
        this.users = users;
        this.merchants = merchants;
        this.walletService = walletService;
        this.rulesEngine = rulesEngine;
        this.metrics = metrics;
        this.memberNotifier = memberNotifier;
        this.props = props;
        this.fraud = fraud;
        this.staffRegistry = staffRegistry;
        this.supportedCurrencies = supportedCurrencies;
        this.fx = fx;
        this.merchantAuthz = merchantAuthz;
    }

    // Issuance limits (2026-12-16). Setter-injected so a TransactionService built
    // by hand in a unit test keeps working: it then gets a guard with every check
    // off, which reads and counts nothing. The application always injects the
    // configured one.
    private IssuanceGuard issuanceGuard = IssuanceGuard.off();

    @org.springframework.beans.factory.annotation.Autowired
    public void setIssuanceGuard(IssuanceGuard issuanceGuard) {
        this.issuanceGuard = issuanceGuard;
    }

    /**
     * Pre-load the STAFF_RECIPIENT registry for a typed-phone earn, BEFORE the
     * earn's transaction opens. The guard inside {@link #post} runs after
     * {@code findOrCreatePending} may have inserted the recipient's row, so a
     * cold cache there held that insert open across a user-service round-trip
     * (2s connect / 5s read) on the till's request thread.
     *
     * <p>Runs with NO transaction, does nothing when the guard is switched off
     * or the merchant is already cached, and only loads for a merchant that
     * exists in the caller's tenant (the merchant id may be caller-supplied).
     * <b>Never throws and never refuses</b>: every refusal — an unknown or
     * foreign merchant included — is still the post's own, in its own words
     * and order. Fail-open semantics are the registry's, unchanged.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public void prewarmStaffRecipientGuard(UUID tenantId, UUID merchantId) {
        try {
            if (tenantId == null || merchantId == null || props.earn() == null
                    || !props.earn().staffRecipientBlock() || staffRegistry.isCached(merchantId)) {
                return;
            }
            merchants.requireMerchant(tenantId, merchantId);
            staffRegistry.warm(merchantId);
        } catch (RuntimeException e) {
            log.debug("Staff-recipient pre-load skipped for merchant {}: {}", merchantId, e.toString());
        }
    }

    // The kill switches (2026-12-18). Setter-injected so a TransactionService
    // built by hand in a unit test checks nothing, exactly as before.
    private KillSwitches killSwitches = KillSwitches.allOpen();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setKillSwitches(KillSwitches killSwitches) {
        this.killSwitches = killSwitches == null ? KillSwitches.allOpen() : killSwitches;
    }

    public Dtos.TransactionResponse post(UUID tenantId, UUID merchantId, Dtos.TransactionRequest req,
                                          EarnChannel channel) {
        // JWT-gated callers (SHOP_USER / SHOP_ADMIN): attribute the transaction to
        // the shop on the caller's token. Server-side callers that resolved the
        // shop from a trusted path param use the overload below.
        return postForShop(tenantId, merchantId, req,
                com.innbucks.loyaltyservice.security.CallerDetails.currentShopId(), channel);
    }

    /**
     * Post an earn attributed to an explicitly-resolved {@code shopId}, WITH the
     * customer's earn alert — the QR consume path, whose caller is the scanning
     * customer (no shop claim) while the outlet is the one that ISSUED the QR
     * (stored on the token, V58). Same as {@link #post(UUID, UUID, Dtos.TransactionRequest, EarnChannel)}
     * except for where the shop comes from.
     */
    public Dtos.TransactionResponse postForShop(UUID tenantId, UUID merchantId, Dtos.TransactionRequest req,
                                                UUID shopId, EarnChannel channel) {
        Dtos.TransactionResponse resp = post(tenantId, merchantId, req, shopId, channel);
        // Earn alert for the registered customer. Fires only on this entry and
        // the 4-arg one above — the public /loyalty/transactions endpoint plus
        // the QR and ticketing accrual flows — NOT the 5-arg overload the guest /
        // shop-checkout path calls (that path already notifies via
        // GuestCheckoutNotifier, so routing earn here avoids double-texting).
        if (resp.pointsDelta() != null && resp.pointsDelta().signum() > 0) {
            String phone = (req.assigneePhone() != null && !req.assigneePhone().isBlank())
                    ? req.assigneePhone()
                    : users.require(tenantId, req.userId()).getPhoneNumber();
            // After COMMIT: an earn that rolls back must not be announced.
            AfterCommit.run(() -> memberNotifier.notifyPointsEarnedAt(merchantId, phone, resp.pointsDelta(),
                    resp.balanceAfter()));
        }
        return resp;
    }

    /**
     * Post a transaction with an explicitly-resolved {@code shopId} rather than
     * reading it from the caller's JWT. Used by server-side flows (guest / shop
     * checkout) that resolve the shop themselves and carry no JWT — without this
     * their transactions land with a null shop and never show up in the per-shop
     * points report.
     */
    public Dtos.TransactionResponse post(UUID tenantId, UUID merchantId, Dtos.TransactionRequest req, UUID shopId,
                                          EarnChannel channel) {
        // A suspended tenant issues nothing (2026-12-18, "Kill switches that
        // act"): every earn door passes here, before anything is read.
        killSwitches.requireTenantOpen(tenantId);
        Merchant m = merchants.requireMerchant(tenantId, merchantId);
        if (m.getStatus() != Merchant.Status.ACTIVE) {
            throw LoyaltyException.badRequest("MERCHANT_INACTIVE", "This merchant isn't accepting points right now.");
        }
        // ...and a switched-off shop issues nothing either (same change). After
        // the merchant's own refusal, so a closed merchant's answer is unchanged.
        killSwitches.requireShopOpenForEarn(tenantId, shopId);
        // Recipient is either an existing LoyaltyUser (userId) or a phone we
        // lazily enrol as PENDING. Exactly one input is required.
        boolean hasUserId = req.userId() != null;
        boolean hasPhone = req.assigneePhone() != null && !req.assigneePhone().isBlank();
        if (hasUserId == hasPhone) {
            throw LoyaltyException.badRequest("RECIPIENT_REQUIRED",
                    "supply exactly one of userId or assigneePhone");
        }
        // --- Earn-integrity guards: TYPED_PHONE only. That channel is the one
        // where a staff member chooses the recipient; QR_PRESENCE credits the
        // authenticated scanner by design (caller == recipient is the point,
        // not the fraud) and CHECKOUT_S2S resolves the recipient server-side.
        if (channel == EarnChannel.TYPED_PHONE && props.earn().requireReference()
                && (req.type() == TransactionType.PURCHASE || req.type() == TransactionType.CARD_PAYMENT)
                && (req.reference() == null || req.reference().isBlank())) {
            // Without a receipt reference the earn can never be reconciled
            // against the till's sales — the property that makes phantom
            // earns findable. Checked BEFORE any row exists.
            throw LoyaltyException.badRequest("REFERENCE_REQUIRED",
                    "A receipt reference is required for sale earns.");
        }
        LoyaltyUser u = hasUserId
                ? users.require(tenantId, req.userId())
                : users.findOrCreatePending(tenantId, req.assigneePhone(), merchantId);
        // Accrual is allowed for PENDING (the whole point of the feature);
        // BLOCKED still rejects so fraud holds stick, and since V82 so does a
        // held PHONE whatever this projection's status: a PENDING projection of
        // the phone, or one created in the same instant as the hold.
        if (u.getStatus() == LoyaltyUser.Status.BLOCKED || users.isPhoneHeld(u.getPhoneNumber())) {
            throw LoyaltyException.forbidden("USER_BLOCKED", "Your account is currently suspended. Please contact support.");
        }
        if (channel == EarnChannel.TYPED_PHONE && props.earn().selfBlock()) {
            // SELF_EARN: the recipient's phone matches the authenticated
            // caller's own phone claim — a cashier crediting themselves.
            // Refused AND fraud-logged (the evidence survives this throw: it is
            // written after the earn's transaction ends when the caller opened
            // a FraudEvidence scope, FC-96; the throw itself rolls back
            // any PENDING enrolment findOrCreatePending just made, leaving
            // zero state). Fails open when the caller's token carries no
            // phone claim — identity we don't have can't be compared; the
            // staff-recipient set (phase 2) closes that from the other side.
            // The raw claim on purpose: a match can only REFUSE (FC-77).
            String callerPhone = StaffRegistry.compareKey(
                    com.innbucks.loyaltyservice.security.CallerDetails.currentUnprovenPhoneClaim());
            if (callerPhone != null && callerPhone.equals(StaffRegistry.compareKey(u.getPhoneNumber()))) {
                FraudEvidence.record(fraud, tenantId, hasUserId ? u.getId() : null, merchantId, null,
                        FraudAttempt.Reason.SELF_EARN, "staff-typed earn to the caller's own phone",
                        null, null);
                throw LoyaltyException.forbidden("SELF_EARN",
                        "You can't award points to your own account.");
            }
        }
        if (channel == EarnChannel.TYPED_PHONE && props.earn().staffRecipientBlock()
                && staffRegistry.isStaffPhone(merchantId, u.getPhoneNumber())) {
            // STAFF_RECIPIENT: the recipient's phone belongs to ANY staff
            // member of this merchant — colleague crediting, the shape the
            // caller-only SELF_EARN check is blind to (T2/T4 in the design).
            // The registry fails OPEN on user-service trouble, so this can
            // refuse only on an authoritative staff snapshot.
            FraudEvidence.record(fraud, tenantId, hasUserId ? u.getId() : null, merchantId, null,
                    FraudAttempt.Reason.STAFF_RECIPIENT,
                    "staff-typed earn to a staff member's phone", null, null);
            throw LoyaltyException.forbidden("STAFF_RECIPIENT",
                    "Points can't be awarded to a staff account of this merchant.");
        }

        if (req.reference() != null) {
            // The merchant's namespace only (FC-78): a customer's transfer note
            // or an operator's adjustment reason under the same text used to
            // refuse a till's earn here, and a till treats an earn's 409 as
            // "already landed", so the customer silently earned nothing.
            transactions.findMerchantReference(merchantId, req.reference())
                    .ifPresent(existing -> {
                        throw LoyaltyException.conflict("DUPLICATE_REFERENCE",
                                "transaction with this merchant reference already exists");
                    });
        }

        // A04: reject a negative amount before the rules engine sees it. A
        // negative amount yields negative points, which post() would decline to
        // apply to the wallet (only positive earns credit) — but a later
        // reverse() of that row would negate the delta into a wallet CREDIT,
        // minting points from nothing. @PositiveOrZero guards the public DTO;
        // this guards the guest / shop-checkout callers that build the request
        // server-side and bypass bean validation.
        if (req.amount() != null && req.amount().signum() < 0) {
            throw LoyaltyException.badRequest("INVALID_AMOUNT", "amount must be zero or positive");
        }

        // Multi-currency guard (fail closed). The rules engine is currency-blind
        // (points = amount × pointsPerUnit, no conversion), so an amount in any
        // non-BASE currency fed to it would be massively mispriced — e.g. a
        // ZWG 500 earn credited as if it were $500. Until the earn path converts
        // through FX to the USD base (design PR 2, which replaces this guard with
        // fx.toBase(...)), only BASE-currency earns are accepted; unknown codes
        // are refused outright by the allowlist.
        // Multi-currency earn (design PR 2). The transaction happens in the
        // merchant's currency (or an explicit request currency); points are
        // awarded on its USD value. Converting HERE, once, is what keeps a point
        // worth the same real value in every currency — the rules engine below
        // is currency-blind by design and must only ever see BASE amounts.
        // An unsupported currency is refused by the allowlist; a supported one
        // with no in-force rate is refused by NO_FX_RATE (fail closed) rather
        // than being priced at 1:1.
        String currency = supportedCurrencies.requireSupported(
                req.currency() == null ? m.getCurrency() : req.currency());
        var converted = fx.toBaseWithRate(tenantId, req.amount(), currency);
        // Frozen on the row below: re-deriving this later at a newer rate would
        // restate what the transaction was worth (ZWG moves fast), so the value
        // and the rate that produced it are written together and read back.
        BigDecimal baseAmount = converted.amount();

        // Evaluated on the BASE amount: points_per_unit is points-per-USD (V37)
        // and min_transaction_amount is a USD floor, so both sides of every
        // comparison are in one currency.
        var eval = rulesEngine.evaluate(tenantId, m.getId(), req.type(), baseAmount);

        // Issuance limits (2026-12-16): every earn of every door passes here,
        // priced and not yet written, so this is the one place the guard runs.
        // In watch mode (the default) it only counts and logs; when a host
        // enforces a check it throws here, before the row or any wallet is
        // written, and the throw rolls back the PENDING account made above.
        // The poster is the token's, never the request's.
        UUID postedBy = com.innbucks.loyaltyservice.security.CallerDetails.currentUserId();
        issuanceGuard.check(new IssuanceGuard.Earn(tenantId, m.getId(), shopId, postedBy, req.type(),
                baseAmount, eval.points(), eval.effectiveRate()));

        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setTenantId(tenantId);
        t.setMerchantId(m.getId());
        // shopId attributes the transaction to an outlet: from the caller's JWT
        // (SHOP_USER / SHOP_ADMIN) via the public endpoint, or resolved
        // server-side for guest / shop checkout. Outlet-scoped reporting (the
        // per-shop points report and the /loyalty/transactions/my-shop feed)
        // keys off this column, so a null here hides the transaction from them.
        t.setShopId(shopId);
        t.setUserId(u.getId());
        t.setType(req.type());
        t.setAmount(req.amount());
        t.setCurrency(currency);
        // Freeze-on-write: the USD value points were awarded on, plus the FX row
        // that justifies it. Null rateId for a USD transaction (identity).
        t.setBaseAmount(baseAmount);
        t.setFxRateId(converted.rateId());
        t.setPointsDelta(eval.points());
        t.setRuleId(eval.ruleId());
        t.setCampaignId(eval.campaignId());
        t.setReference(req.reference());
        // Attribution (V32): WHO created the row and through WHICH door. Null
        // postedBy = server-to-server (no JWT) — never an error.
        t.setPostedBy(postedBy);
        t.setPostedByStaff(com.innbucks.loyaltyservice.security.CallerDetails.currentPosterIsStaff());
        t.setChannel(channel);
        // saveAndFlush so a unique-constraint violation on (merchant_id, reference)
        // surfaces here as DataIntegrityViolationException rather than at txn
        // commit (where it would bubble up as a 500). The Java pre-check above
        // narrows the window; the DB constraint closes it.
        try {
            transactions.saveAndFlush(t);
        } catch (DataIntegrityViolationException dup) {
            // FC-81: a value too large for its column is not a reused reference.
            com.innbucks.loyaltyservice.exception.DataIntegrity.rethrowIfValueOutOfRange(dup);
            throw LoyaltyException.conflict("DUPLICATE_REFERENCE",
                    "transaction with this merchant reference already exists");
        }

        BigDecimal balance = BigDecimal.ZERO;
        if (eval.points().signum() > 0) {
            // All points land in the customer's single global MAIN wallet (no
            // pocket routing), so every earned point is fungible and spendable
            // on anything in the app.
            Wallet wallet = walletService.mainWallet(u.getPhoneNumber());
            balance = walletService.apply(wallet.getId(), eval.points(), t.getId(),
                    "earn:" + req.type().name(), tenantId);
        }

        metrics.incTransactionPosted(t.getType().name());
        metrics.addPointsEarned(eval.points());
        return toResponse(t, balance);
    }

    public Dtos.TransactionResponse reverse(UUID tenantId, UUID txnId, String reason) {
        // enforceMerchantOwnership = true: this is the merchant-facing endpoint,
        // so the reversal must be bounded to a merchant the caller administers.
        return doReverse(tenantId, txnId, reason, true,
                com.innbucks.loyaltyservice.security.CallerDetails.currentUserId());
    }

    /**
     * The customer-support reversal ({@code /loyalty/support/**}). Identical to
     * {@link #reverse} — same lock, same ALREADY_REVERSED guard, same
     * ledger-derived compensation — except that the operator is passed
     * explicitly and there is no merchant-claim scoping: support is a platform
     * function, authorized by a permission, and has already bound the
     * transaction to the looked-up customer before calling this.
     */
    public Dtos.TransactionResponse reverseAs(UUID tenantId, UUID txnId, String reason, UUID operator) {
        // enforceMerchantOwnership = false: support is platform-wide and has
        // already bound the transaction to a looked-up customer, so it must NOT
        // run MerchantAuthz (see the CLAUDE.md support contract).
        return doReverse(tenantId, txnId, reason, false, operator);
    }

    private Dtos.TransactionResponse doReverse(UUID tenantId, UUID txnId, String reason,
                                               boolean enforceMerchantOwnership, UUID operator) {
        // Sanitize the operator-supplied reason — it is persisted in the wallet
        // ledger entry as "reverse:<reason>" (stored-XSS hardening). Null-safe.
        reason = HtmlSanitizer.stripAll(reason);
        // PESSIMISTIC_WRITE lock on the original so two concurrent reversals
        // serialize: the loser blocks here, then re-reads status=REVERSED below
        // and is rejected — instead of both inserting a compensating credit and
        // crediting the wallet twice (points created out of nothing).
        LoyaltyTransaction orig = transactions.lockById(txnId)
                .orElseThrow(() -> LoyaltyException.notFound("transaction"));
        if (!orig.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "wrong tenant");
        }
        // Object-level merchant ownership (F05). The old guard only compared a
        // SHOP_ADMIN's pinned merchantId claim, so a MERCHANT_ADMIN — which
        // carries NO merchantId claim by design (V51) — slipped through and
        // could reverse any merchant's transaction in a shared tenant.
        // requireCallerAdministersMerchant resolves the merchant admin's
        // organization as well (and keeps the SHOP_ADMIN pin and SUPER_ADMIN
        // exemption), throwing NOT_MERCHANT_OWNER otherwise. Support
        // (reverseAs) passes enforceMerchantOwnership = false — it is
        // platform-wide and must never run MerchantAuthz. Null-merchant rows
        // (if any) keep the old tenant-only behaviour.
        if (enforceMerchantOwnership && orig.getMerchantId() != null) {
            merchantAuthz.requireCallerAdministersMerchant(tenantId, orig.getMerchantId());
        }
        // A transfer is two independent legs — a debit on the sender and a
        // credit on the recipient, written as separate TRANSFER rows with
        // nothing linking them (F13). Reversing ONE leg re-credits that leg's
        // owner while the other party keeps the points, minting from nothing.
        // Undoing a transfer must reverse both legs atomically, which this
        // single-row path cannot, so refuse it outright — for support too.
        if (orig.getType() == TransactionType.TRANSFER) {
            throw LoyaltyException.conflict("TRANSFER_NOT_REVERSIBLE",
                    "A transfer can't be reversed one leg at a time.");
        }
        if (orig.getStatus() == LoyaltyTransaction.Status.REVERSED) {
            throw LoyaltyException.conflict("ALREADY_REVERSED", "This transaction has already been reversed.");
        }
        orig.setStatus(LoyaltyTransaction.Status.REVERSED);

        LoyaltyTransaction rev = new LoyaltyTransaction();
        rev.setTenantId(tenantId);
        rev.setMerchantId(orig.getMerchantId());
        // Reversal inherits the original's shop attribution so it shows up
        // in the same outlet's "my-shop" feed.
        rev.setShopId(orig.getShopId());
        rev.setUserId(orig.getUserId());
        rev.setType(TransactionType.ADJUSTMENT);
        rev.setAmount(orig.getAmount());
        rev.setCurrency(orig.getCurrency());
        // A04: compensate ONLY what the original actually moved on the wallet,
        // reconstructed from the append-only ledger — not a blind negation of
        // the stored pointsDelta. post() credits the wallet only for a positive
        // earn, so a non-positive original never touched it; negating its delta
        // here would credit points from nothing. Reversing a real earn (+N) or a
        // manual adjustment debit (−N) both reconstruct correctly because the
        // ledger records the transaction's true net effect (0 if none).
        BigDecimal appliedByOriginal = walletService.appliedForTransaction(orig.getId());
        rev.setPointsDelta(appliedByOriginal.negate());
        rev.setReversesId(orig.getId());
        // Attribution: the operator who posted the reversal (channel stays
        // null — reversals aren't earns).
        rev.setPostedBy(operator);
        rev.setPostedByStaff(com.innbucks.loyaltyservice.security.CallerDetails.currentPosterIsStaff());
        rev.setReference(reversalReference(orig.getReference()));
        // saveAndFlush so the uq_txn_reverses_id unique index (V20) surfaces a
        // second reversal as a clean ALREADY_REVERSED here — and crucially
        // BEFORE we credit the wallet below — rather than as a 500 at commit.
        // Belt-and-suspenders with the row lock above. Only THAT index means
        // "already reversed": any other integrity failure propagates, so it can
        // never again be reported as a reversal that happened.
        try {
            transactions.saveAndFlush(rev);
        } catch (DataIntegrityViolationException dup) {
            if (isReversesIdConflict(dup)) {
                throw LoyaltyException.conflict("ALREADY_REVERSED", "This transaction has already been reversed.");
            }
            throw dup;
        }

        BigDecimal balance = BigDecimal.ZERO;
        if (rev.getPointsDelta().signum() != 0) {
            // The compensating credit/debit lands on the customer's GLOBAL wallet
            // (resolved by the original owner's phone).
            String phone = users.require(tenantId, orig.getUserId()).getPhoneNumber();
            Wallet w = walletService.mainWallet(phone);
            balance = walletService.apply(w.getId(), rev.getPointsDelta(), rev.getId(),
                    "reverse:" + (reason == null ? "n/a" : reason), tenantId);
        }

        metrics.incTransactionPosted("REVERSAL");
        return toResponse(rev, balance);
    }

    /** Width of {@code loyalty_transactions.reference} (VARCHAR(100)). */
    static final int REFERENCE_MAX = 100;

    /**
     * {@code "REV-" + reference}, cut to the column's width. Without the cut, a
     * reference of 97 characters or more (a merchant adjustment's long reason,
     * or the reversal of a reversal: {@code REV-REV-…}) failed the INSERT, and
     * the failure came back as a false {@code ALREADY_REVERSED}. The reference
     * is a label here, never a key: {@code reverses_id} links the rows, and
     * ADJUSTMENT rows are outside the reference unique index (V16), so a cut
     * value cannot collide. Counted in code points, as Postgres counts a
     * VARCHAR, so a surrogate pair is never split.
     */
    static String reversalReference(String original) {
        if (original == null) {
            return null;
        }
        String ref = "REV-" + original;
        return ref.codePointCount(0, ref.length()) <= REFERENCE_MAX
                ? ref
                : ref.substring(0, ref.offsetByCodePoints(0, REFERENCE_MAX));
    }

    private static boolean isReversesIdConflict(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains("uq_txn_reverses_id")) {
                return true;
            }
        }
        return false;
    }

    /** {@code 400}: a merchant-screen adjustment of 0 points (2026-12-16). */
    public static final String ADJUSTMENT_ZERO = "ADJUSTMENT_ZERO";
    /** {@code 400}: a merchant-screen adjustment that is not a whole number of points (2026-12-16). */
    public static final String ADJUSTMENT_WHOLE_POINTS_ONLY = "ADJUSTMENT_WHOLE_POINTS_ONLY";
    /** {@code 403}: the operator's adjustments in 24 hours are at their count cap (2026-12-16). */
    public static final String ADJUSTMENT_COUNT_LIMIT_EXCEEDED = "ADJUSTMENT_COUNT_LIMIT_EXCEEDED";
    /** {@code 403}: the customer's adjustments in 24 hours are at their count cap (2026-12-16). */
    public static final String ADJUSTMENT_CUSTOMER_LIMIT_EXCEEDED = "ADJUSTMENT_CUSTOMER_LIMIT_EXCEEDED";

    /**
     * The merchant screen's adjustment ({@code POST /loyalty/transactions/adjust}).
     * Since 2026-12-16 it moves a WHOLE number of points, at least 1 either way
     * ({@code 400 ADJUSTMENT_ZERO} / {@code ADJUSTMENT_WHOLE_POINTS_ONLY}, before
     * anything is read or written), and counts against the per-operator and
     * per-customer COUNT caps besides the points ceilings. Each adjustment texts
     * the customer: 0.0001 points (stored as 0.0001), or 0.00001 (stored as 0
     * after a free ride past the ceilings), each bought one SMS.
     */
    public Dtos.TransactionResponse adjust(UUID tenantId, UUID userId, UUID merchantId,
                                           BigDecimal points, String reason) {
        requireWholeAdjustment(points);
        return adjustAs(tenantId, userId, merchantId, points, reason,
                com.innbucks.loyaltyservice.security.CallerDetails.currentUserId(), false, true);
    }

    /** Whole points, not 0: {@code 400} otherwise. Package-visible for its tests. */
    static void requireWholeAdjustment(BigDecimal points) {
        if (points == null || points.signum() == 0) {
            throw LoyaltyException.badRequest(ADJUSTMENT_ZERO, "An adjustment must move at least 1 point.");
        }
        if (points.stripTrailingZeros().scale() > 0) {
            throw LoyaltyException.badRequest(ADJUSTMENT_WHOLE_POINTS_ONLY,
                    "Points can only be adjusted in whole numbers.");
        }
    }

    /**
     * {@link #adjust} with the operator named explicitly — the customer-support
     * path, where the operator is the agent. Everything else is the same code:
     * the per-adjustment and per-operator daily ceilings (keyed on
     * {@code posted_by} = {@code operator}), the ledger entry and the
     * customer's adjustment SMS.
     *
     * @param ceilingsForEveryRole true on the support path: the ceilings bind
     *        SUPER_ADMIN too, so no one moves points alone from the console. The
     *        merchant screen keeps the SUPER_ADMIN exemption, which is where a
     *        larger correction goes, under that admin's own name.
     */
    public Dtos.TransactionResponse adjustAs(UUID tenantId, UUID userId, UUID merchantId,
                                             BigDecimal points, String reason, UUID operator,
                                             boolean ceilingsForEveryRole) {
        // The support path (the bank's support portal) is unchanged by the count
        // caps: it already refuses fractions and 0 itself, and nothing new may
        // reach a partner (2026-12-16).
        return adjustAs(tenantId, userId, merchantId, points, reason, operator, ceilingsForEveryRole, false);
    }

    private Dtos.TransactionResponse adjustAs(UUID tenantId, UUID userId, UUID merchantId,
                                              BigDecimal points, String reason, UUID operator,
                                              boolean ceilingsForEveryRole, boolean countCaps) {
        // The runtime off-switch and the tenant suspension (2026-12-18, "Kill
        // switches that act"): both screens, before anything is read.
        killSwitches.require(KillSwitches.Feature.ADJUSTMENTS);
        killSwitches.requireTenantOpen(tenantId);
        // An adjustment of nothing writes nothing (2026-12-16). It used to return
        // early from the ceilings below, then write a row, a ledger entry and send
        // nothing worth sending. Both entry points refuse it first in their own
        // words; this is the backstop.
        if (points == null || points.signum() == 0) {
            throw LoyaltyException.badRequest(ADJUSTMENT_ZERO, "An adjustment must move at least 1 point.");
        }
        // Sanitize the operator-supplied reason once — it is persisted both as the
        // transaction reference AND in the wallet ledger entry (stored-XSS hardening).
        reason = HtmlSanitizer.stripAll(reason);
        Merchant m = merchants.requireMerchant(tenantId, merchantId);
        LoyaltyUser u = users.require(tenantId, userId);
        requireWithinAdjustmentCeilings(tenantId, u, merchantId, points, operator, ceilingsForEveryRole,
                countCaps);
        LoyaltyTransaction t = new LoyaltyTransaction();
        t.setTenantId(tenantId);
        t.setMerchantId(merchantId);
        t.setUserId(u.getId());
        t.setType(TransactionType.ADJUSTMENT);
        t.setPointsDelta(points);
        // Attribution: the operator who keyed the adjustment.
        t.setPostedBy(operator);
        t.setPostedByStaff(com.innbucks.loyaltyservice.security.CallerDetails.currentPosterIsStaff());
        // Adjustments inherit the merchant's currency (previously left at the
        // entity "USD" default — the audit's mislabelled-ledger finding).
        t.setCurrency(m.getCurrency());
        t.setReference(reason);
        transactions.save(t);

        Wallet w = walletService.mainWallet(u.getPhoneNumber());
        BigDecimal balance = walletService.apply(w.getId(), points, t.getId(),
                "adjust:" + (reason == null ? "n/a" : reason), tenantId);
        metrics.incTransactionPosted("ADJUSTMENT");
        // Unexpected balance changes are worth surfacing (credit or debit).
        String phone = u.getPhoneNumber();
        AfterCommit.run(() -> memberNotifier.notifyPointsAdjustedAt(merchantId, phone, points, balance));
        return toResponse(t, balance);
    }

    /**
     * Ceilings on manual adjustment. Adjustment is the only path that mints
     * points from nothing — earning is bounded by a real transaction amount and
     * a rule's earn rate, redemption by the balance — so without a ceiling a
     * single SHOP_ADMIN can credit any figure to any account in their tenant,
     * including one they control, and redeem it immediately. Everything else on
     * this path (postedBy attribution, the customer notification, the reports)
     * only tells you afterwards.
     *
     * <p>SUPER_ADMIN is exempt on the merchant screen. The aim is not to make
     * large corrections impossible; it is to make them require someone
     * accountable for them, while a shop manager can still fix a small counter
     * mistake unaided. On the support path ({@code ceilingsForEveryRole}) no
     * one is exempt.
     *
     * <p>Both ceilings compare the ABSOLUTE movement. A large debit is as much
     * a red flag as a large credit — wiping a customer's balance is the shape a
     * disgruntled operator uses — and the daily total sums absolute values so
     * that posting +N then −N cannot present as a day of zero activity.
     */
    private void requireWithinAdjustmentCeilings(UUID tenantId, LoyaltyUser target,
                                                 UUID merchantId, BigDecimal points, UUID operator,
                                                 boolean ceilingsForEveryRole, boolean countCaps) {
        if (!ceilingsForEveryRole
                && com.innbucks.loyaltyservice.security.CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return;
        }

        BigDecimal magnitude = points.abs();
        BigDecimal perCap = props.adjustment().maxPerAdjustment();
        if (perCap != null && perCap.signum() > 0 && magnitude.compareTo(perCap) > 0) {
            rejectAdjustment(tenantId, target, merchantId, operator,
                    "single adjustment " + magnitude.toPlainString() + " exceeds cap " + perCap.toPlainString(),
                    "ADJUSTMENT_LIMIT_EXCEEDED",
                    "That adjustment is larger than you're allowed to post. "
                            + "Ask a super admin to make it.");
        }

        BigDecimal dailyCap = props.adjustment().maxDailyPerOperator();
        // A null operator means the token carries no userId claim (legacy or
        // server-side). The daily sum is keyed on postedBy, so it cannot be
        // attributed — the per-adjustment cap above still applies, which is the
        // half that bounds a single movement.
        boolean dailySum = dailyCap != null && dailyCap.signum() > 0 && operator != null;
        Integer perOperatorCount = props.adjustment().maxCountPerOperator();
        boolean operatorCount = countCaps && operator != null && perOperatorCount != null && perOperatorCount > 0;
        if (dailySum || operatorCount) {
            // FC-84: one operator's capped adjustments queue here, so the sum
            // (and, since 2026-12-16, the count) below sees every adjustment that
            // committed before this one. Without it, N parallel requests each
            // read the same "already" and all passed.
            transactions.lockAdjustmentOperator(operator.toString());
        }
        Instant since = Instant.now().minus(24, ChronoUnit.HOURS);
        if (dailySum) {
            BigDecimal already = transactions.sumAbsAdjustmentsByOperatorSince(operator, since);
            if (already == null) already = BigDecimal.ZERO;
            BigDecimal projected = already.add(magnitude);
            if (projected.compareTo(dailyCap) > 0) {
                rejectAdjustment(tenantId, target, merchantId, operator,
                        "operator 24h adjustment total would reach " + projected.toPlainString()
                                + ", cap " + dailyCap.toPlainString(),
                        "ADJUSTMENT_DAILY_LIMIT_EXCEEDED",
                        "You've reached your daily adjustment limit. "
                                + "Ask a super admin to make this one.");
            }
        }

        // How MANY (2026-12-16, merchant screen only): every adjustment texts its
        // customer, and the points ceilings alone let thousands of 1-point
        // adjustments a day through. Same exemption, same refusal shape.
        if (operatorCount) {
            long posted = transactions.countAdjustmentsByOperatorSince(operator, since);
            if (posted + 1 > perOperatorCount) {
                rejectAdjustment(tenantId, target, merchantId, operator,
                        "operator 24h adjustment count would reach " + (posted + 1) + ", cap " + perOperatorCount,
                        ADJUSTMENT_COUNT_LIMIT_EXCEEDED,
                        "You've posted the most adjustments allowed in 24 hours. "
                                + "Ask a super admin to make this one.");
            }
        }
        Integer perCustomerCount = props.adjustment().maxCountPerCustomer();
        if (countCaps && perCustomerCount != null && perCustomerCount > 0) {
            // Taken after the operator lock, before any wallet lock; nothing else takes it.
            transactions.lockAdjustmentCustomer(target.getId().toString());
            long received = transactions.countAdjustmentsForUserSince(target.getId(), since);
            if (received + 1 > perCustomerCount) {
                rejectAdjustment(tenantId, target, merchantId, operator,
                        "customer 24h adjustment count would reach " + (received + 1) + ", cap " + perCustomerCount,
                        ADJUSTMENT_CUSTOMER_LIMIT_EXCEEDED,
                        "This customer has had the most adjustments allowed in 24 hours. "
                                + "Ask a super admin to make this one.");
            }
        }
    }

    /**
     * Record the refused adjustment as evidence, then throw. The row survives
     * the rollback this throw causes — a rejected over-cap adjustment is exactly
     * the signal an operator review needs. Since FC-96 it is written after the
     * adjustment's transaction has ended when the caller opened a
     * {@link FraudEvidence} scope (both adjust endpoints do), so it never takes a
     * second pooled connection while this one, and the operator lock, are held.
     */
    private void rejectAdjustment(UUID tenantId, LoyaltyUser target, UUID merchantId, UUID operator,
                                  String detail, String code, String message) {
        log.warn("Adjustment refused operator={} targetUserId={} merchantId={} detail={}",
                operator, target.getId(), merchantId, detail);
        FraudEvidence.record(fraud, tenantId, target.getId(), merchantId, null,
                FraudAttempt.Reason.ADJUSTMENT_LIMIT, detail, null, null);
        throw LoyaltyException.forbidden(code, message);
    }

    @Transactional(readOnly = true)
    public List<Dtos.TransactionResponse> recentForUser(UUID userId) {
        return transactions.findTop50ByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(t -> toResponse(t, null))
                .toList();
    }

    @Transactional(readOnly = true)
    public Page<Dtos.TransactionResponse> recentForUser(UUID userId, Pageable pageable) {
        return transactions.findByUserIdOrderByCreatedAtDesc(userId, pageable)
                .map(t -> toResponse(t, null));
    }

    /**
     * Phone-keyed statement: every transaction across every LoyaltyUser
     * projection the phone maps to, newest first. From the customer's point of
     * view there is one history, not a per-tenant breakdown — the same
     * collapse {@code MeController.wallet} does for balances.
     *
     * <p>Returns an empty page for an unknown phone rather than throwing: to a
     * caller holding a phone number, "no such customer" and "customer with no
     * activity" are the same answer, and distinguishing them would turn this
     * into a registration oracle.
     */
    @Transactional(readOnly = true)
    public Page<Dtos.TransactionResponse> statementForPhone(List<UUID> userIds, Pageable pageable) {
        if (userIds == null || userIds.isEmpty()) {
            return Page.empty(pageable);
        }
        return transactions.findByUserIdInOrderByCreatedAtDesc(userIds, pageable)
                .map(t -> toResponse(t, null));
    }

    @Transactional(readOnly = true)
    public Page<Dtos.TransactionResponse> recentForShop(UUID tenantId, UUID shopId, Pageable pageable) {
        return transactions
                .findByTenantIdAndShopIdOrderByCreatedAtDesc(tenantId, shopId, pageable)
                .map(t -> toResponse(t, null));
    }

    /**
     * {@code balanceAfter} is only populated on the write paths
     * ({@link #post}, {@link #reverse}, {@link #adjust}) where the call site
     * knows the wallet balance it just computed. The read paths
     * ({@link #recentForUser}, {@link #recentForShop}) pass {@code null} to
     * avoid a per-row wallet lookup — the SuperApp activity feed and the
     * shop-staff feed don't need the running balance per row, they call the
     * dedicated balance endpoint when they want it.
     */
    private static Dtos.TransactionResponse toResponse(LoyaltyTransaction t, BigDecimal balance) {
        return new Dtos.TransactionResponse(t.getId(), t.getType(), t.getAmount(),
                t.getPointsDelta(), balance, t.getRuleId(), t.getCampaignId(),
                t.getShopId(), t.getPostedBy(), t.getChannel(),
                t.getReference(), t.getCreatedAt(), t.getInvoiceId(),
                t.getCurrency(), t.getBaseAmount());
    }

}

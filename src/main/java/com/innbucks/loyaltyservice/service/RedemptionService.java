package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.util.AfterCommit;
import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyTransaction;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.exception.RedemptionRaceException;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.util.HtmlSanitizer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

@Service
@Transactional
public class RedemptionService {

    private final UserService users;
    private final MerchantService merchants;
    private final WalletService walletService;
    private final LoyaltyTransactionRepository transactions;
    private final LoyaltyMetrics metrics;
    private final RedemptionRateService rateService;
    private final com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier;
    /** Self reference through the Spring proxy, so the retry in
     *  {@link #redeemPointsIdempotent} re-enters {@link #redeemPoints} across the
     *  proxy and gets a fresh transaction each attempt. */
    private final ObjectProvider<RedemptionService> self;
    private final com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies;
    private final ExchangeRateService fx;
    private final MerchantAuthz merchantAuthz;

    // Setter-injected so a RedemptionService built by hand in a unit test checks
    // nothing, exactly as before (2026-12-18).
    private KillSwitches killSwitches = KillSwitches.allOpen();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setKillSwitches(KillSwitches killSwitches) {
        this.killSwitches = killSwitches == null ? KillSwitches.allOpen() : killSwitches;
    }

    public RedemptionService(UserService users, MerchantService merchants,
                             WalletService walletService,
                             LoyaltyTransactionRepository transactions,
                             LoyaltyMetrics metrics,
                             RedemptionRateService rateService,
                             com.innbucks.loyaltyservice.integration.MemberActivityNotifier memberNotifier,
                             ObjectProvider<RedemptionService> self,
                             com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies,
                             ExchangeRateService fx,
                             MerchantAuthz merchantAuthz) {
        this.users = users;
        this.merchants = merchants;
        this.walletService = walletService;
        this.transactions = transactions;
        this.metrics = metrics;
        this.rateService = rateService;
        this.memberNotifier = memberNotifier;
        this.self = self;
        this.supportedCurrencies = supportedCurrencies;
        this.fx = fx;
        this.merchantAuthz = merchantAuthz;
    }

    /**
     * Idempotent, retry-safe entry point for the PUBLIC redeem endpoints
     * ({@code POST /loyalty/redeem} and its public-test twin). Wraps
     * {@link #redeemPoints} so a genuine concurrent double-tap — the
     * {@link RedemptionRaceException} flush-race — returns the clean 200 replay
     * instead of a 409: on the race the OTHER request already committed the
     * single debit, so re-running {@code redeemPoints} re-enters the idempotency
     * pre-check, finds that committed REDEMPTION row, and replays it.
     *
     * <p>Runs {@code NOT_SUPPORTED} (non-transactionally) so each
     * {@code self.redeemPoints(...)} call — through the Spring proxy — gets its
     * OWN transaction: the first attempt's tx rolls back cleanly on the race
     * before the second attempt's fresh tx reads the winner. (A same-transaction
     * re-read would be unsafe — a Postgres unique-violation aborts the whole
     * transaction — which is why the retry happens ABOVE the transactional
     * method, not inside its catch.)
     *
     * <p>Exactly ONE retry: the winner is guaranteed committed by the time the
     * loser observes the duplicate-key violation (Postgres blocks the conflicting
     * insert until the other transaction resolves), and ledger rows are
     * append-only, so the retry's pre-check WILL find the row and return before
     * any second insert. A second, unexpected race is allowed to propagate as the
     * original 409.
     *
     * <p>Only {@link RedemptionRaceException} is retried. The pre-check conflicts
     * (plain {@link LoyaltyException}s, same 409 code, thrown BEFORE any insert
     * when the reference belongs to a non-redemption transaction, or to ANOTHER
     * customer's redemption) are genuine errors and propagate on the first
     * attempt — retrying them would loop and could mask a real collision as
     * success. A race lost to another customer's redemption retries once and
     * then meets that second conflict: a 409, never the winner's replay.
     *
     * <p>In-process callers (shop-checkout, ticketing) deliberately do NOT use
     * this wrapper: they join {@code redeemPoints}' transaction, so a race there
     * poisons their whole transaction and cannot be retried at this level. They
     * keep calling {@link #redeemPoints} directly and still see the identical 409
     * (a {@link RedemptionRaceException} IS a {@link LoyaltyException}).
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RedemptionResult redeemPointsIdempotent(UUID tenantId, UUID merchantId,
                                                   Dtos.RedemptionRequest req,
                                                   boolean enforceCallerOwnership) {
        try {
            return self.getObject().redeemPoints(tenantId, merchantId, req, enforceCallerOwnership);
        } catch (RedemptionRaceException race) {
            // Lost the (merchant, reference) insert race — the winner already
            // committed the single debit. Retry ONCE: the pre-check now finds that
            // committed REDEMPTION row and replays it as a clean 200, no double
            // debit. A still-racing second attempt propagates as the 409.
            return self.getObject().redeemPoints(tenantId, merchantId, req, enforceCallerOwnership);
        }
    }

    /**
     * Outcome of a redemption: both the new wallet balance and the ledger
     * transaction id. The id lets shop-checkout / receipts surface the
     * specific REDEMPTION row a customer can later quote for support.
     */
    public record RedemptionResult(UUID transactionId, BigDecimal balance) {}

    /** {@code 400}: a customer's own spend of a fraction of a point (2026-12-16). */
    public static final String REDEEM_WHOLE_POINTS_ONLY = "REDEEM_WHOLE_POINTS_ONLY";

    /**
     * A customer-initiated spend moves a whole number of points (2026-12-16):
     * {@code 400 REDEEM_WHOLE_POINTS_ONLY} "Points can only be spent in whole
     * numbers." otherwise. A non-positive value is left to the caller's own
     * BAD_AMOUNT.
     */
    public static void requireWholePointsSpend(BigDecimal points) {
        if (points != null && points.signum() > 0 && points.stripTrailingZeros().scale() > 0) {
            throw LoyaltyException.badRequest(REDEEM_WHOLE_POINTS_ONLY, "Points can only be spent in whole numbers.");
        }
    }

    /**
     * Redeem points for in-platform credit (e.g. discount). Returns the new
     * balance plus the ledger transaction id for receipts/reconciliation.
     */
    public RedemptionResult redeemPoints(UUID tenantId, UUID merchantId, Dtos.RedemptionRequest req) {
        // S2S / internal callers (shop-checkout, ticketing) carry no JWT and are
        // trusted via the internal-token boundary, so they don't enforce caller
        // ownership. The public /loyalty/redeem endpoint passes true (below).
        return redeemPoints(tenantId, merchantId, req, false);
    }

    public RedemptionResult redeemPoints(UUID tenantId, UUID merchantId, Dtos.RedemptionRequest req,
                                         boolean enforceCallerOwnership) {
        if ((req.points() == null || req.points().signum() <= 0)
                && (req.amount() == null || req.amount().signum() <= 0)) {
            throw LoyaltyException.badRequest("BAD_AMOUNT",
                    "Provide points, or a currency amount, greater than zero.");
        }
        // The account is named by EXACTLY ONE of userId / assigneePhone — the
        // earn's rule, code and message (a blank phone counts as absent, as
        // there). A till has the customer's phone, never their loyalty id.
        boolean hasUserId = req.userId() != null;
        boolean hasPhone = req.assigneePhone() != null && !req.assigneePhone().isBlank();
        if (hasUserId == hasPhone) {
            throw LoyaltyException.badRequest("RECIPIENT_REQUIRED",
                    "supply exactly one of userId or assigneePhone");
        }
        var u = hasUserId
                ? users.require(tenantId, req.userId())
                : resolveByPhone(tenantId, req.assigneePhone(), enforceCallerOwnership);
        // A JWT caller (CUSTOMER) may only redeem their OWN balance; staff —
        // the till's cashier (SHOP_USER) included, owner decision 2026-10 — may
        // act on behalf. Without this a logged-in customer could burn — or, via
        // the idempotent-replay branch below, read the balance of — ANY user by
        // passing that user's id. Deliberately NOT requireCallerOwnsOrIsAdmin:
        // widening that would hand a cashier the other reads it gates.
        if (enforceCallerOwnership) {
            users.requireCallerMayRedeemFor(u);
        }
        // The merchant is resolved BEFORE the spend gate: the gate may defer to
        // the eligibility directory (EligibilityDeferral), and a request naming
        // a merchant that does not exist must be refused without that call.
        var m = merchants.requireMerchant(tenantId, merchantId);
        // A staff caller burns only at a merchant it administers or works for:
        // SUPER_ADMIN anywhere, SHOP_ADMIN / SHOP_USER at the merchant in their
        // token, MERCHANT_ADMIN at its organization's merchants. Also BEFORE the
        // spend gate, so a refused caller never makes loyalty ask the
        // eligibility directory or learn the holder's state from USER_PENDING.
        // A plain customer is already bound to their own wallet above and
        // administers no merchant, so the check would refuse every self-redeem.
        if (enforceCallerOwnership && com.innbucks.loyaltyservice.security.AccessPolicy.burnIsMerchantPinned()) {
            merchantAuthz.requireCallerAdministersMerchant(tenantId, m.getId());
        }
        // PENDING (not yet registered) users may accrue but not spend.
        users.requireSpendable(u);

        // A plain customer's own strings never enter the merchant's reference
        // namespace (FC-78). The till's idempotent replay trusts that namespace,
        // so a customer who burned a few cents under the till's NEXT receipt
        // number got the till's real burn for that receipt answered as a replay,
        // with nothing debited, at every visit. Their reference (or the reason
        // stored in its place) is kept as C:<their user id>:<value> instead: the
        // customer's own retry still finds its row, and a till never collides
        // with it. Staff, POS keys and the S2S paths write the merchant's own.
        boolean customersOwn = enforceCallerOwnership && CallerDetails.isPlainCustomer();

        // Idempotency: when the caller supplies a stable reference (e.g. the
        // booking id), a repeat redeem must NOT debit the wallet a second time.
        // A retry (network blip, double-tap) replays the original redemption.
        // The uq_txn_merchant_reference partial unique index (V16, which covers
        // REDEMPTION rows) is the race backstop behind this pre-check.
        String reference = customersOwn
                ? MerchantReferences.customerScoped(u.getId(), req.reference())
                : req.reference();
        if (reference != null) {
            // The merchant's namespace only: a transfer's note or an
            // adjustment's reason under the same text is not this reference.
            var existing = transactions.findMerchantReference(m.getId(), reference);
            if (existing.isPresent()) {
                LoyaltyTransaction prior = existing.get();
                if (prior.getType() == TransactionType.REDEMPTION) {
                    // A replay belongs to the account the ORIGINAL debited. The
                    // reference names one redemption, and only that redemption's
                    // customer may be answered with it. Checked BEFORE any wallet
                    // is read: replaying for whoever this request names would hand
                    // back THEIR balance with no debit — a staff caller resending
                    // a known reference with another spendable account (or, on the
                    // phone-keyed burn, another phone) would read any customer's
                    // balance at its merchant. Same code and message as the earn's
                    // reused reference; nothing moves and nothing is revealed.
                    //
                    // ...and to the TILL that wrote it (FC-78): the same poster, or
                    // the same shop (another key of that shop mid-rotation, another
                    // cashier at it), or, for a caller with no shop on its token (a
                    // merchant-wide key, a merchant admin), a burn a business or
                    // staff token wrote (posted_by_staff, V74). A customer's burn
                    // carries no shop and is never staff-written, so one they wrote
                    // under the till's receipt before this fix is a collision,
                    // never a free replay.
                    if (!u.getId().equals(prior.getUserId()) || !MerchantReferences.replayableByCaller(prior)) {
                        throw LoyaltyException.conflict("DUPLICATE_REFERENCE",
                                "transaction with this merchant reference already exists");
                    }
                    // Same logical redemption already happened — replay it, no second debit.
                    return new RedemptionResult(prior.getId(),
                            walletService.mainWallet(u.getPhoneNumber()).getBalance());
                }
                // Reference is already owned by a different transaction type
                // (e.g. a PURCHASE) — refuse rather than silently mis-attribute.
                throw LoyaltyException.conflict("DUPLICATE_REFERENCE",
                        "This reference is already used by a non-redemption transaction.");
            }
        }

        // The kill switches (2026-12-18, "Kill switches that act"): a burn in a
        // suspended tenant, at a switched-off merchant or from a switched-off
        // shop's till moves nothing. After the replay above, so a till retrying a
        // burn made before the switch-off gets that burn back; with the voucher
        // redeem's codes, words and order (shop, then merchant). Nothing is
        // written before it.
        killSwitches.requireTenantOpen(tenantId);
        killSwitches.requireOpenForBurn(tenantId, m, CallerDetails.currentShopId());

        // The redemption formula (business-model point 4): the PLATFORM decides
        // what a point is worth, not the caller's till. When the request carries a
        // currency `amount`, the server computes the whole-points debit from the
        // platform rate; a legacy points-only request is still honoured, but either
        // way the dollar value the platform is liable for is computed here and
        // stamped on the ledger row (below). Supplying both a points and an amount
        // that disagree at the current rate is refused rather than trusting the
        // caller's number.
        // Multi-currency redeem (design PR 3). The till asks for a discount in
        // its own currency; the PLATFORM decides what a point is worth, in USD.
        // So local money crosses FX into USD exactly once, and the redemption
        // rate is applied in USD only.
        //
        // The redemption rate is deliberately read at BASE regardless of the
        // transaction currency: a single USD-denominated rate is what makes a
        // point worth the same real value everywhere, and deriving the local
        // figure through FX means there is no second, independently-drifting
        // per-currency rate for a merchant to arbitrage against. A ZWG row in
        // redemption_rates is therefore never consulted.
        String currency = supportedCurrencies.requireSupported(
                req.currency() == null ? m.getCurrency() : req.currency());
        BigDecimal pointsToDebit;
        if (req.amount() != null) {
            // local -> USD -> whole points.
            BigDecimal baseWanted = fx.toBase(tenantId, req.amount(), currency);
            pointsToDebit = rateService.pointsFor(baseWanted,
                    com.innbucks.loyaltyservice.config.SupportedCurrencies.BASE);
            if (req.points() != null && req.points().compareTo(pointsToDebit) != 0) {
                throw LoyaltyException.badRequest("RATE_MISMATCH",
                        "points (" + req.points().toPlainString() + ") does not match the "
                                + pointsToDebit.toPlainString() + " points that " + req.amount().toPlainString()
                                + " " + currency + " converts to at the current exchange and redemption rates. "
                                + "Send only one of points/amount, or make them agree.");
            }
        } else {
            pointsToDebit = req.points();
        }
        // A plain customer spends WHOLE points (2026-12-16): every burn texts the
        // customer, and 0.0001 points was a row and a message each. The till keeps
        // its fractional points burns (POS guide). An amount already converts to
        // whole points, so only a customer's own `points` can be refused here.
        if (customersOwn) {
            requireWholePointsSpend(pointsToDebit);
        }
        // FC-84: a burn that would debit nothing is refused. A small amount
        // (a few ZWG, or a sub-cent USD amount) converts to 0 whole points, and
        // a points burn under 0.00005 is stored as 0: either way the till was
        // told "Points redeemed successfully" and took the discount off the bill
        // for free. BAD_AMOUNT, the code the till already handles for a missing
        // amount; checked before anything is written or debited.
        if (pointsToDebit.setScale(4, java.math.RoundingMode.HALF_UP).signum() <= 0) {
            throw LoyaltyException.badRequest("BAD_AMOUNT",
                    "This amount is worth less than one point. Enter a larger amount.");
        }
        // The liability this burn creates, in USD — the figure the platform
        // actually owes, and the one the outstanding-points valuation sums.
        BigDecimal baseValue = rateService.valueOf(pointsToDebit,
                com.innbucks.loyaltyservice.config.SupportedCurrencies.BASE);
        // ...and the same value expressed in the transaction's currency, which is
        // what the customer sees come off the bill. Both are frozen on the row
        // below together with the rate that links them, so a receipt reprinted
        // next month still shows the discount that was actually given.
        ExchangeRateService.Conversion localValue = fx.fromBaseWithRate(tenantId, baseValue, currency);
        BigDecimal value = localValue.amount();

        LoyaltyTransaction t = new LoyaltyTransaction();
        // Attribution (V32): the caller who keyed the redemption (cashier or
        // customer). Channel stays null — a redemption isn't an earn.
        t.setPostedBy(CallerDetails.currentUserId());
        // ...and what kind of token that was (V74, FC-78): what lets a till with
        // no shop on its token replay its own burn under a rotated key.
        t.setPostedByStaff(CallerDetails.currentPosterIsStaff());
        t.setTenantId(tenantId);
        t.setMerchantId(m.getId());
        // Outlet attribution, mirroring the earn path (TransactionService.post
        // stamps the caller's shopId): a cashier's burn carries their till's
        // shop, so it shows up in GET /loyalty/transactions/my-shop and the
        // per-shop report. Only on the JWT path — the S2S callers carry no
        // token, and a shop claim is row-stamped by user-service for shop staff
        // only (null for customers and merchant/super admins).
        if (enforceCallerOwnership) {
            t.setShopId(CallerDetails.currentShopId());
        }
        t.setUserId(u.getId());
        t.setType(TransactionType.REDEMPTION);
        t.setPointsDelta(pointsToDebit.negate());
        // Money value + currency of the points burned, at the platform rate.
        t.setAmount(value);
        t.setCurrency(currency);
        // Freeze-on-write (V37), same contract as the earn path: the USD
        // liability and the FX row that produced the local figure. Null rateId
        // for a USD redemption (identity).
        t.setBaseAmount(baseValue);
        t.setFxRateId(localValue.rateId());
        // Store the idempotency reference when provided; otherwise fall back to
        // the free-text reason (unchanged behaviour for callers without a key).
        // Only the free-text reason is HTML-sanitized — the idempotency key is a
        // stable caller reference and must round-trip byte-for-byte. A plain
        // customer's reason stays in their own namespace, like their reference.
        String reason = HtmlSanitizer.stripAll(req.reason());
        t.setReference(reference != null ? reference
                : customersOwn ? MerchantReferences.customerScoped(u.getId(), reason) : reason);

        if (reference != null) {
            // saveAndFlush BEFORE the wallet debit so a concurrent duplicate
            // trips the unique index here (→ 409) rather than after points moved.
            try {
                transactions.saveAndFlush(t);
            } catch (DataIntegrityViolationException dup) {
                // FC-81: a value too large for its column is not a race.
                com.innbucks.loyaltyservice.exception.DataIntegrity.rethrowIfValueOutOfRange(dup);
                // Lost the unique-index race: the concurrent winner committed the
                // single debit; this flow never reached the wallet. Typed so the
                // idempotent wrapper can retry it into a clean 200 replay, while a
                // caller that lets it propagate still gets the same 409 it always did.
                throw new RedemptionRaceException();
            }
        } else {
            transactions.save(t);
        }

        Wallet w = walletService.mainWallet(u.getPhoneNumber());
        BigDecimal balance = walletService.apply(w.getId(), pointsToDebit.negate(), t.getId(),
                "redeem:" + (t.getReference() == null ? "n/a" : t.getReference()), tenantId);
        metrics.addPointsRedeemed(pointsToDebit);
        // Spend confirmation. The idempotent-replay branch above returns before
        // here, so a retried redemption never fires a second alert. Handed off
        // after COMMIT: a redemption that rolls back (a lost race, a failed
        // flush) must not tell the customer points left their wallet.
        String phone = u.getPhoneNumber();
        UUID burnMerchantId = m.getId();
        AfterCommit.run(() -> memberNotifier.notifyPointsRedeemedAt(burnMerchantId, phone, pointsToDebit, balance));
        return new RedemptionResult(t.getId(), balance);
    }

    /**
     * The phone-keyed burn's account: the EXISTING projection for this phone in
     * this tenant, through {@link UserService#requireByPhone} — never
     * {@code findOrCreatePending}. A burn spends what an account holds, so a
     * phone with no account is a 404 and nothing is created: minting a PENDING
     * row here would enrol whatever number a till mistyped. Every gate after
     * this point runs on the resolved account exactly as on the userId path.
     *
     * <p>On the JWT path a CUSTOMER naming another phone is refused BEFORE the
     * lookup, with the refusal {@code requireCallerMayRedeemFor} would give the
     * resolved account — so the 404 for an unknown phone can never tell a
     * customer whether someone else's number is enrolled. Staff are admitted by
     * role either way, and learn only what a burn at their own merchant answers.
     */
    private LoyaltyUser resolveByPhone(UUID tenantId, String rawPhone, boolean enforceCallerOwnership) {
        String phone = users.normalizePhone(rawPhone); // 400 BAD_PHONE, as on the earn
        if (enforceCallerOwnership) {
            users.requireCallerMayRedeemForPhone(phone);
        }
        return users.requireByPhone(tenantId, phone);
    }
}

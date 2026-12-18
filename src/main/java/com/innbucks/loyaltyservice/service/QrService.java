package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.FraudAttempt;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.QrToken;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.QrTokenRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.CryptoSigner;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Service
@Transactional
public class QrService {

    private final QrTokenRepository qrs;
    private final TransactionService transactionService;
    private final TransferService transferService;
    private final FraudService fraud;
    private final UserService userService;
    private final MerchantAuthz merchantAuthz;
    private final StaffRegistry staffRegistry;
    // The same operator switches as the typed-phone earn guards
    // (EARN_SELF_BLOCK / EARN_STAFF_RECIPIENT_BLOCK), so one flag turns a guard
    // off everywhere it runs. Absent earn config reads as ON: fail closed.
    private final boolean selfBlock;
    private final boolean staffRecipientBlock;
    private final CryptoSigner signer;
    private final int defaultTtl;

    @org.springframework.beans.factory.annotation.Value("${innbucks.currency:USD}")
    private String cellCurrency;


    private final com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies;

    // Issuance limits (2026-12-16): the type check on a merchant QR's issue.
    // Setter-injected so a QrService built by hand in a unit test keeps working,
    // with every check off.
    private IssuanceGuard issuanceGuard = IssuanceGuard.off();

    @org.springframework.beans.factory.annotation.Autowired
    public void setIssuanceGuard(IssuanceGuard issuanceGuard) {
        this.issuanceGuard = issuanceGuard;
    }

    // QR limits (2026-12-17): the TTL cap, the live-QR cap per issuer and the
    // consume-miss evidence budget. Setter-injected like the issuance guard, so a
    // QrService built by hand in a unit test checks nothing.
    private QrLimits qrLimits = QrLimits.off();

    @org.springframework.beans.factory.annotation.Autowired
    public void setQrLimits(QrLimits qrLimits) {
        this.qrLimits = qrLimits;
    }

    // The kill switches (2026-12-18). Setter-injected: a QrService built by hand
    // in a unit test checks nothing, exactly as before.
    private KillSwitches killSwitches = KillSwitches.allOpen();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setKillSwitches(KillSwitches killSwitches) {
        this.killSwitches = killSwitches == null ? KillSwitches.allOpen() : killSwitches;
    }

    public QrService(QrTokenRepository qrs, TransactionService transactionService,
                     TransferService transferService, FraudService fraud,
                     UserService userService, MerchantAuthz merchantAuthz,
                     StaffRegistry staffRegistry,
                     LoyaltyProperties props,
                     com.innbucks.loyaltyservice.config.SupportedCurrencies supportedCurrencies) {
        this.qrs = qrs;
        this.transactionService = transactionService;
        this.transferService = transferService;
        this.fraud = fraud;
        this.userService = userService;
        this.merchantAuthz = merchantAuthz;
        this.staffRegistry = staffRegistry;
        this.selfBlock = props.earn() == null || props.earn().selfBlock();
        this.staffRecipientBlock = props.earn() == null || props.earn().staffRecipientBlock();
        this.signer = new CryptoSigner(props.qr().secret());
        this.defaultTtl = props.qr().ttlSeconds();
        this.supportedCurrencies = supportedCurrencies;
    }

    public Dtos.QrPayload issue(UUID tenantId, Dtos.QrIssueRequest req) {
        // The tenant suspension, and for a transfer QR the transfers switch
        // (2026-12-18, "Kill switches that act"), before anything is read.
        if (req.sourceType() == QrToken.SourceType.USER) {
            killSwitches.require(KillSwitches.Feature.TRANSFERS);
        }
        killSwitches.requireTenantOpen(tenantId);
        // --- Authorization: who may mint THIS token? ---
        // Without this a CUSTOMER could self-issue a MERCHANT-sourced QR for any
        // merchant + arbitrary amount and then /consume it to mint points from
        // nothing (the token is server-signed, so it verifies). Gate by source:
        if (req.sourceType() == QrToken.SourceType.MERCHANT) {
            // A points-awarding merchant QR may only be minted by staff who
            // administer that merchant. Also confirms the merchant is in-tenant.
            merchantAuthz.requireCallerAdministersMerchant(tenantId, req.sourceId());
            // Its transactionType is the type of the earn its scan posts, so a
            // TRANSFER / REDEMPTION / ADJUSTMENT QR is an earn that must not be
            // (issuance limits, 2026-12-16): counted in watch mode, refused
            // before the token exists when the host enforces it. A USER (transfer)
            // QR's type earns nothing, so it is not checked.
            issuanceGuard.checkEarnType(req.transactionType(), tenantId, req.sourceId(), "merchant QR");
        } else { // USER — a P2P transfer QR; sourceId is the SENDER's wallet.
            // You may only draft a transfer that debits your OWN wallet. Strict
            // ownership (no admin bypass) so nobody can mint a QR that drains
            // another user's balance.
            LoyaltyUser sender = userService.require(tenantId, req.sourceId());
            userService.requireCallerOwns(sender);
        }
        // A QR encodes a fixed value; a negative amount is never valid and would
        // otherwise flow into the transfer/earn as a sign-flipped credit.
        if (req.amount() != null && req.amount().signum() < 0) {
            throw LoyaltyException.badRequest("INVALID_AMOUNT", "amount must not be negative");
        }
        // A transfer QR is consumed as a points transfer, so it carries the
        // transfer's rules (FC-84: whole points, at least the floor). Checked
        // here so a QR that could never be consumed is never minted.
        if (req.sourceType() == QrToken.SourceType.USER && req.amount() != null) {
            transferService.requireTransferable(req.amount());
        }

        QrToken q = new QrToken();
        q.setTenantId(tenantId);
        if (req.sourceType() == QrToken.SourceType.MERCHANT) {
            // The till that showed the QR. Its earn is attributed here at
            // consume, because the scanning customer's token carries no shop.
            // The claim belongs to the QR's merchant: shop staff were pinned to
            // their token's merchant by the authz check above.
            q.setShopId(CallerDetails.currentShopId());
        }
        q.setSourceType(req.sourceType());
        q.setSourceId(req.sourceId());
        q.setTransactionType(req.transactionType());
        q.setAmount(atColumnScale(req.amount()));
        // Allowlist-validated (fail closed) — a QR encodes a money value; an
        // unknown currency code must never be minted into a signed token.
        q.setCurrency(supportedCurrencies.requireSupported(
                req.currency() != null ? req.currency() : cellCurrency));
        // The configured default is never lowered; a requested TTL above the cap
        // is lowered (enforced) or counted (watched) by QrLimits.
        int ttl = req.ttlSeconds() == null ? defaultTtl : qrLimits.ttl(Math.max(30, req.ttlSeconds()));
        // Who issued it (V83), and room under the issuer's live-QR cap: checked
        // here, after every refusal above and before the row is written.
        UUID issuer = issuerOf(req);
        qrLimits.requireRoomForLive(issuer);
        q.setIssuedBy(issuer);
        q.setExpiresAt(Instant.now().plusSeconds(ttl));
        q.setToken(CryptoSigner.randomToken(24));
        q.setSignature(signer.sign(payload(q)));
        qrs.save(q);
        return new Dtos.QrPayload(q.getToken(), q.getSignature(),
                q.getTenantId().toString(), q.getSourceType().name(),
                q.getSourceId().toString(), q.getTransactionType().name(),
                q.getExpiresAt());
    }

    /**
     * Who is issuing, for {@code qr_tokens.issued_by} (V83) and the live-QR cap:
     * the token's {@code userUuid}; for a customer's transfer QR whose token
     * carries none (a loyalty session), the sender's loyalty account, which issue
     * has just proved is the caller's own. Null otherwise (not capped).
     */
    private static UUID issuerOf(Dtos.QrIssueRequest req) {
        UUID userId = CallerDetails.currentUserId();
        if (userId != null) {
            return userId;
        }
        return req.sourceType() == QrToken.SourceType.USER ? req.sourceId() : null;
    }

    /**
     * {@code qr_tokens.amount} is NUMERIC(19,4), and {@link #payload} signs the
     * amount's plain string. A request amount of {@code 40.00} used to be signed
     * as "40.00" and read back at consume as "40.0000", so the signature never
     * verified and every such QR was refused 403 BAD_SIGNATURE. Signing the
     * value at the column's scale makes the signed text and the stored text the
     * same; more than four decimals cannot be stored exactly, so it is refused.
     */
    static BigDecimal atColumnScale(BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        try {
            return amount.setScale(4, java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException tooPrecise) {
            throw LoyaltyException.badRequest("INVALID_AMOUNT", "amount can have at most 4 decimal places");
        }
    }

    private String payload(QrToken q) {
        return q.getTenantId() + "|" + q.getSourceType() + "|" + q.getSourceId()
                + "|" + q.getTransactionType() + "|" + q.getToken()
                + "|" + (q.getAmount() == null ? "" : q.getAmount().toPlainString())
                + "|" + q.getExpiresAt().toEpochMilli();
    }

    /**
     * A merchant QR is the till's "scan to earn" code, shown on the counter for
     * the CUSTOMER to scan. The staff behind that counter can scan it too, and
     * {@code requireCallerOwns} is satisfied because they are crediting their
     * own account — so without this, the cashier earns on every sale a customer
     * does not claim. {@code QR_PRESENCE} is exempt from the typed-phone guards
     * precisely because the scanner is the customer; this is where that
     * assumption is checked instead of assumed.
     *
     * <ul>
     *   <li>{@code SELF_EARN} — the caller's token is scoped to this merchant
     *       (a SHOP_USER / SHOP_ADMIN of the QR's merchant).</li>
     *   <li>{@code STAFF_RECIPIENT} — the credited phone belongs to a staff
     *       member of this merchant. Catches the same person scanning with a
     *       plain customer token, which carries no merchant claim at all.
     *       {@link StaffRegistry} fails open when user-service is unreachable,
     *       the same trade the typed-phone guard makes.</li>
     * </ul>
     *
     * Both run before the token is marked used, so a refusal leaves it
     * consumable by the customer it was shown to (the throw rolls back; the
     * fraud row is written once the consume's transaction has ended, FC-84).
     */
    private void requireNotStaffOfIssuingMerchant(UUID tenantId, UUID merchantId, LoyaltyUser recipient,
                                                  java.util.List<Evidence> evidence) {
        UUID callerMerchant = com.innbucks.loyaltyservice.security.CallerDetails.currentMerchantId();
        if (selfBlock && callerMerchant != null && callerMerchant.equals(merchantId)) {
            evidence.add(new Evidence(tenantId, recipient.getId(), merchantId,
                    FraudAttempt.Reason.SELF_EARN, "merchant QR consumed by the merchant's own staff token"));
            throw LoyaltyException.forbidden("SELF_EARN",
                    "You can't award points to your own account.");
        }
        if (staffRecipientBlock && staffRegistry.isStaffPhone(merchantId, recipient.getPhoneNumber())) {
            evidence.add(new Evidence(tenantId, recipient.getId(), merchantId,
                    FraudAttempt.Reason.STAFF_RECIPIENT, "merchant QR consumed by a staff member's phone"));
            throw LoyaltyException.forbidden("STAFF_RECIPIENT",
                    "Points can't be awarded to a staff account of this merchant.");
        }
    }

    /**
     * Pre-load the STAFF_RECIPIENT registry for the merchant whose QR is about
     * to be consumed, BEFORE {@link #consume} takes the QR row lock — the guard
     * runs under that lock, and a cold cache held it across a user-service
     * round-trip. A plain, non-locking read of the token; anything that does not
     * look like a live merchant QR of this tenant is simply skipped, so every
     * refusal (and its fraud evidence row) is still {@link #consume}'s own.
     * Never throws; fail-open semantics are the registry's, unchanged.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public void prewarmStaffRecipientGuard(UUID tenantId, String token) {
        try {
            if (!staffRecipientBlock || tenantId == null || token == null || token.isBlank()) {
                return;
            }
            qrs.findByToken(token)
                    .filter(q -> tenantId.equals(q.getTenantId())
                            && q.getSourceType() == QrToken.SourceType.MERCHANT
                            && q.getUsedAt() == null)
                    .map(QrToken::getSourceId)
                    .filter(merchantId -> !staffRegistry.isCached(merchantId))
                    .ifPresent(staffRegistry::warm);
        } catch (RuntimeException e) {
            // An optimisation only — consume() loads on demand.
        }
    }

    /**
     * A refused consume's fraud row, kept until the consume's transaction has
     * ENDED and written then (FC-84).
     */
    record Evidence(UUID tenantId, UUID userId, UUID merchantId, FraudAttempt.Reason reason, String detail) {}

    private org.springframework.transaction.support.TransactionTemplate consumeTransaction;

    /**
     * Setter-injected so a QrService built by hand in a unit test runs the
     * consume inline, as before.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTransactionManager(org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.consumeTransaction = transactionManager == null ? null
                : new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    }

    /**
     * Consume a QR, then, if it was refused, write the refusal's evidence.
     *
     * <p><b>Why the evidence waits (FC-84, security review 2026-12-08).</b> The
     * refusals used to call {@link FraudService#record} on the spot. That runs
     * REQUIRES_NEW, which needs a SECOND pooled connection while the consume's
     * own transaction still holds its first (and the QR row lock). A burst of
     * bad consumes from one customer token, as many as the pool has
     * connections, each held one and waited for another: the pool ran dry and
     * every till's earn and burn waited behind it. Now the consume runs in its
     * own transaction ({@link #consumeTransaction}), the refusal's row is only
     * collected, and it is written after that transaction has rolled back and
     * returned its connection: one connection at a time, and the evidence still
     * survives the refusal.
     *
     * <p>{@code SUPPORTS}, not the class's REQUIRED: called with no transaction
     * open (the controller, through {@code EligibilityDeferral}), nothing is
     * held here. Called inside one (a test), it joins it as before.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public Dtos.TransactionResponse consume(UUID tenantId, Dtos.QrConsumeRequest req) {
        // A suspended tenant consumes nothing (2026-12-18), before the token is
        // read, so a refusal writes no evidence. The earn or transfer the consume
        // makes asks again, with the transfers switch.
        killSwitches.requireTenantOpen(tenantId);
        java.util.List<Evidence> evidence = new java.util.ArrayList<>();
        try {
            return consumeTransaction == null
                    ? consumeInTransaction(tenantId, req, evidence)
                    : consumeTransaction.execute(status -> consumeInTransaction(tenantId, req, evidence));
        } finally {
            for (Evidence e : evidence) {
                // An unknown token's row (QR_NOT_FOUND) is written at most
                // miss-evidence-per-hour times an hour per caller (2026-12-17):
                // a 192-bit token cannot be guessed, so a stream of misses is only
                // rows. The answer is the same 404 either way.
                if (e.reason() == FraudAttempt.Reason.QR_NOT_FOUND && !qrLimits.recordMissEvidence()) {
                    continue;
                }
                try {
                    fraud.record(e.tenantId(), e.userId(), e.merchantId(), null, e.reason(), e.detail(),
                            null, null);
                } catch (RuntimeException failed) {
                    // The refusal stands whatever happens to its evidence row.
                    org.slf4j.LoggerFactory.getLogger(QrService.class).warn(
                            "QR consume refusal {} could not be recorded as evidence: {}",
                            e.reason(), failed.getClass().getSimpleName());
                }
            }
        }
    }

    private Dtos.TransactionResponse consumeInTransaction(UUID tenantId, Dtos.QrConsumeRequest req,
                                                          java.util.List<Evidence> evidence) {
        // --- Authorization: the credited/receiving user MUST be the caller. ---
        // consume() awards points (merchant QR) or receives a transfer (P2P QR)
        // TO the recipient. Without binding that to the authenticated principal, a
        // caller could pass any/victim userId; combined with a merchant QR this is
        // a mint-to-anyone primitive. Strict ownership (no admin bypass): you scan,
        // you receive. A userId that is sent is resolved + tenant-checked before
        // the token is touched, so an unauthorized userId is rejected up front.
        //
        // 2026-12-14: userId is OPTIONAL for a plain customer. Their account in
        // the QR's tenant is the one on their PROVEN phone; a customer who has
        // never transacted at this brand has none yet, and could not scan the
        // brand's QR at all. It is found here and, when missing, created once
        // the token has been verified (below), never for a token that is refused.
        LoyaltyUser recipient;
        String createForPhone = null;
        if (req.userId() != null) {
            recipient = userService.require(tenantId, req.userId());
            userService.requireCallerOwns(recipient);
        } else {
            String proven = com.innbucks.loyaltyservice.security.AccessPolicy.ownedPhone();
            if (proven == null) {
                throw userIdRequired();
            }
            recipient = userService.findByPhone(tenantId, proven).orElse(null);
            if (recipient == null) {
                createForPhone = proven;
            } else {
                userService.requireCallerOwns(recipient);
            }
        }
        UUID claimedUserId = req.userId() != null ? req.userId()
                : recipient == null ? null : recipient.getId();

        QrToken q = qrs.lockByToken(req.token())
                .orElseThrow(() -> {
                    // QR_NOT_FOUND, not the voucher redeem's INVALID_CODE
                    // (2026-12-14): recorded, never counted toward the block.
                    evidence.add(new Evidence(tenantId, claimedUserId, null,
                            FraudAttempt.Reason.QR_NOT_FOUND, "qr token not found"));
                    return unknownQr();
                });
        if (!q.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "QR belongs to a different tenant");
        }
        if (!signer.verify(payload(q), req.signature())) {
            evidence.add(new Evidence(tenantId, claimedUserId, null,
                    FraudAttempt.Reason.QR_BAD_SIGNATURE, "qr signature mismatch"));
            throw LoyaltyException.forbidden("BAD_SIGNATURE", "This QR code couldn't be verified.");
        }
        if (q.getUsedAt() != null) {
            evidence.add(new Evidence(tenantId, claimedUserId, null,
                    FraudAttempt.Reason.QR_REUSED, "qr already used"));
            throw LoyaltyException.conflict("QR_REUSED", "This QR code has already been used.");
        }
        if (Instant.now().isAfter(q.getExpiresAt())) {
            evidence.add(new Evidence(tenantId, claimedUserId, null,
                    FraudAttempt.Reason.QR_EXPIRED, "qr expired"));
            throw LoyaltyException.badRequest("QR_EXPIRED", "This QR code has expired.");
        }
        if (createForPhone != null) {
            // A verified, unused, live QR of this tenant: the customer's first
            // visit to the brand. Created exactly as an earn or a transfer to a
            // phone creates one (findOrCreatePending: under lockPhoneForCreate,
            // PENDING unless the phone is already registered, sharing the
            // phone's one global wallet). A concurrent first scan by the same
            // phone waits for this one and finds its row.
            UUID enrolledAt = q.getSourceType() == QrToken.SourceType.MERCHANT
                    ? q.getSourceId()
                    : userService.require(tenantId, q.getSourceId()).getMerchantId();
            recipient = userService.findOrCreatePending(tenantId, createForPhone, enrolledAt);
            userService.requireCallerOwns(recipient);
        }
        if (q.getSourceType() == QrToken.SourceType.MERCHANT) {
            requireNotStaffOfIssuingMerchant(tenantId, q.getSourceId(), recipient, evidence);
        }
        q.setUsedAt(Instant.now());

        if (q.getSourceType() == QrToken.SourceType.MERCHANT) {
            // Merchant-issued QR awards points to the scanning user, attributed
            // to the ISSUING till's shop (stored at issue). Never the scanner's
            // shop claim: the scanner is the customer, who has none, and that is
            // how every QR earn used to land with a null shop.
            // The scanner's reference is the SCANNER's, never the issuing
            // merchant's (FC-78): stored raw, it claimed a reference in that
            // merchant's namespace, so a customer could pick the till's next
            // receipt number and have that till's earn or burn refused (or a
            // checkout answered as a replay). Kept in the scanner's own
            // namespace instead; the QR's single use is its idempotency.
            Dtos.TransactionResponse earned = transactionService.postForShop(tenantId, q.getSourceId(),
                    new Dtos.TransactionRequest(
                            null, recipient.getId(), null, q.getTransactionType(),
                            q.getAmount() == null ? BigDecimal.ZERO : q.getAmount(),
                            q.getCurrency(), MerchantReferences.customerScoped(recipient.getId(), req.reference())),
                    q.getShopId(),
                    com.innbucks.loyaltyservice.entity.EarnChannel.QR_PRESENCE);
            // What the scan produced, for the issuer's POST /qr/status. Written
            // on the locked row in the same transaction, so it commits with
            // used_at or not at all.
            q.setTransactionId(earned.id());
            q.setPointsAwarded(earned.pointsDelta());
            return earned;
        } else {
            // User-issued QR initiates a P2P transfer; sourceId is the sender.
            // Skip the caller-ownership check on the transfer: the CALLER here is
            // the recipient scanning the code, not the sender — but issue() already
            // required the sender to own the source before this single-use signed
            // token could exist, so the token is the sender's authorization.
            BigDecimal points = q.getAmount() == null ? BigDecimal.ZERO : q.getAmount();
            transferService.transfer(tenantId, new Dtos.TransferRequest(
                    q.getSourceId(), recipient.getId(), null, points, "qr-transfer"), false);
            q.setPointsAwarded(points);
            return new Dtos.TransactionResponse(null, TransactionType.TRANSFER, points,
                    points, null, null, null, null,
                    com.innbucks.loyaltyservice.security.CallerDetails.currentUserId(), null,
                    // invoiceId is null: this response is built in-flight, before
                    // any billing period containing it has been invoiced.
                    req.reference(), Instant.now(), null,
                    // A P2P transfer moves POINTS, not money — there is no
                    // transacted currency amount, so no currency and no USD
                    // base value. Null here means "not a money leg", which is
                    // why it must never be rendered as a zero amount.
                    null, null);
        }
    }

    /**
     * Where a QR token is: PENDING, CONSUMED or EXPIRED — so the till that showed
     * a QR can tell it was scanned. {@code POST /loyalty/qr/status}, the token in
     * the BODY (it is a consumable credential; URLs are logged).
     *
     * <p>Who may see it is who could have issued it: a MERCHANT QR needs
     * {@link MerchantAuthz#requireCallerAdministersMerchant} on the QR's merchant
     * (shop staff by their token's merchant, a merchant admin by organization,
     * SUPER_ADMIN always); a USER (transfer) QR needs its sender, strictly — no
     * admin bypass. Everything else — an unknown token, one of another tenant,
     * one the caller may not see — is the SAME 404 consume answers for an
     * unknown token, so the endpoint is not an existence oracle. A read: no
     * fraud row (the token is 192 random bits, so there is nothing to guess).
     */
    @Transactional(readOnly = true)
    public Dtos.QrStatusResponse status(UUID tenantId, String token) {
        QrToken q = qrs.findByToken(token)
                .filter(t -> tenantId.equals(t.getTenantId()))
                .orElseThrow(QrService::unknownQr);
        if (!callerMaySee(tenantId, q)) {
            throw unknownQr();
        }
        Dtos.QrStatus status;
        if (q.getUsedAt() != null) {
            status = Dtos.QrStatus.CONSUMED;
        } else if (Instant.now().isAfter(q.getExpiresAt())) {
            // The same test consume() applies, so the two never disagree.
            status = Dtos.QrStatus.EXPIRED;
        } else {
            status = Dtos.QrStatus.PENDING;
        }
        return new Dtos.QrStatusResponse(status, q.getExpiresAt(), q.getUsedAt(),
                q.getTransactionId(), q.getPointsAwarded());
    }

    private boolean callerMaySee(UUID tenantId, QrToken q) {
        try {
            if (q.getSourceType() == QrToken.SourceType.MERCHANT) {
                merchantAuthz.requireCallerAdministersMerchant(tenantId, q.getSourceId());
                return true;
            }
            LoyaltyUser sender = userService.require(tenantId, q.getSourceId());
            // The PROVEN phone, like requireCallerOwns (FC-77).
            return com.innbucks.loyaltyservice.security.AccessPolicy.ownsPhone(sender.getPhoneNumber());
        } catch (LoyaltyException refused) {
            // Not theirs (or the source is gone): indistinguishable from unknown.
            return false;
        }
    }

    /**
     * The answer to a consume with no {@code userId} from a caller that proves no
     * phone (staff, mixed tokens): exactly the bean-validation answer such a
     * request got while the field was required, so nothing changes for them.
     */
    public static LoyaltyException userIdRequired() {
        return new com.innbucks.loyaltyservice.exception.LoyaltyDataException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "400 BAD_REQUEST", "Validation failed",
                java.util.Map.of("userId", "must not be null"));
    }

    /** consume's answer for an unknown token, shared with {@link #status}. */
    private static LoyaltyException unknownQr() {
        return new LoyaltyException(org.springframework.http.HttpStatus.NOT_FOUND, "NOT_FOUND",
                "This QR code is invalid or has expired.");
    }
}

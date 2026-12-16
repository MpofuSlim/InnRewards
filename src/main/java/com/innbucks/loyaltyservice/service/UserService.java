package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.client.UserServiceClient;
import com.innbucks.loyaltyservice.dto.CustomerTierResponseDTO;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.PhoneRegistration;
import com.innbucks.loyaltyservice.entity.Wallet;
import com.innbucks.loyaltyservice.exception.EligibilityCheckDeferred;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.PhoneHoldRepository;
import com.innbucks.loyaltyservice.repository.PhoneRegistrationRepository;
import com.innbucks.loyaltyservice.repository.WalletRepository;
import com.innbucks.loyaltyservice.util.MsisdnValidator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// Manages the loyalty-side projection of a user. Identity (name, email,
// nationalId) lives in user-service — this service only stores foreign
// references plus loyalty-specific state. There is intentionally no public
// "create user" endpoint.
//
// Callers (TransactionService, VoucherService, TransferService, shop checkout,
// ticketing) reach a user via findOrCreatePending, which mints a projection for
// any phone whether or not anyone has proven they own it. findOrEnrol — which
// verifies against ticketing's user-service before minting ACTIVE — has no
// callers in src/main and must not be given one without deciding first whether
// ticketing is still the right identity authority; it is not, for customers who
// authenticate elsewhere.
//
// Whether a phone's owner has PROVEN they hold it is a phone-level fact in
// `phone_registrations` (V40), written only by registerPhone. LoyaltyUser.status
// caches it per projection.
@Service
@Transactional
public class UserService {

    private final LoyaltyUserRepository users;
    private final WalletRepository wallets;
    private final UserServiceClient userServiceClient;
    private final com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics;
    private final PhoneRegistrationRepository registrations;
    private final OnDemandEligibilityCheck onDemandEligibility;

    /** This cell's country pin (ISO-3166-1 alpha-2) — region hint for
     *  normalising an inbound phone to E.164. Defaults to ZW so plain-`new`
     *  unit tests get a sensible value; @Value overrides from INNBUCKS_COUNTRY. */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry = "ZW";

    /**
     * The phone-level fraud holds (V82). Set by Spring; null only on a service
     * built with {@code new} in a unit test, where no phone is ever held.
     * Setter-injected so the many tests that build this service by hand keep
     * compiling, and NOT {@code PhoneHoldService}: that service signs a phone
     * out through {@code LoyaltySessionService}, which depends on this one.
     */
    private PhoneHoldRepository phoneHolds;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPhoneHolds(PhoneHoldRepository phoneHolds) {
        this.phoneHolds = phoneHolds;
    }

    public UserService(LoyaltyUserRepository users,
                       WalletRepository wallets,
                       UserServiceClient userServiceClient,
                       com.innbucks.loyaltyservice.config.LoyaltyMetrics metrics,
                       PhoneRegistrationRepository registrations,
                       OnDemandEligibilityCheck onDemandEligibility) {
        this.users = users;
        this.wallets = wallets;
        this.userServiceClient = userServiceClient;
        this.metrics = metrics;
        this.registrations = registrations;
        this.onDemandEligibility = onDemandEligibility;
    }

    // Idempotent enrolment: returns the existing LoyaltyUser for the
    // (tenant, phone) pair, or creates one after validating the phone
    // number resolves to a real customer in user-service. Use this when the
    // recipient is known to be registered (e.g. explicit enrolment flow).
    public LoyaltyUser findOrEnrol(UUID tenantId, String phoneNumber, UUID merchantId) {
        phoneNumber = normalizePhone(phoneNumber);
        Optional<LoyaltyUser> existing = users.findByTenantIdAndPhoneNumber(tenantId, phoneNumber);
        if (existing.isPresent()) {
            return existing.get();
        }
        Optional<CustomerTierResponseDTO> verified = userServiceClient.getCustomerTier(phoneNumber);
        if (verified.isEmpty()) {
            throw LoyaltyException.notFound(
                    "user-service has no customer with phone " + phoneNumber);
        }
        return createWithWallet(tenantId, phoneNumber, merchantId, LoyaltyUser.Status.ACTIVE);
    }

    /**
     * Phone-keyed wallet entry-point: returns the existing LoyaltyUser, or
     * creates a {@link LoyaltyUser.Status#PENDING} row when the recipient hasn't
     * registered yet. Used by issuance / transfer flows that want to credit a
     * phone whether or not user-service has heard of it.
     *
     * <p>Accrual works against a PENDING user (transactions, vouchers, P2P
     * receives); redemption does not — that gate lives in the downstream
     * services so the policy is enforced at the spend path, not at lookup.
     */
    public LoyaltyUser findOrCreatePending(UUID tenantId, String phoneNumber, UUID merchantId) {
        phoneNumber = normalizePhone(phoneNumber);
        Optional<LoyaltyUser> existing = users.findByTenantIdAndPhoneNumber(tenantId, phoneNumber);
        if (existing.isPresent()) {
            return existing.get();
        }
        // V40: PENDING means "nobody has proven this number", and that is a fact
        // about the PHONE. If it is already registered, a projection under a new
        // tenant is born ACTIVE — otherwise a customer who registered a year ago
        // is handed a fresh PENDING row the first time they shop at a new
        // merchant, and is refused at that till as though unregistered.
        LoyaltyUser.Status status = isPhoneRegistered(phoneNumber)
                ? LoyaltyUser.Status.ACTIVE
                : LoyaltyUser.Status.PENDING;
        return createWithWallet(tenantId, phoneNumber, merchantId, status);
    }

    /**
     * {@link #findOrCreatePending} for many phones at once (voucher lists, V73):
     * the same rules, with the lookups batched so a 1000-line list does not run
     * 1000 sets of them. {@code e164Phones} must already be canonical (the list
     * validated them through {@link #normalizePhone}).
     *
     * <ul>
     *   <li>the projections that exist, the registered phones and the phones
     *       that already have a MAIN wallet are each read in ONE query;</li>
     *   <li>a phone with no projection is created under
     *       {@code lockPhoneForCreate}, exactly like {@code createWithWallet}:
     *       the locks are taken in phone order (so two lists can never
     *       deadlock), then ONE more query finds any projection a concurrent
     *       transaction created meanwhile, and only the rest are inserted.</li>
     * </ul>
     *
     * <p>So the statements that grow with the list are the inserts (batched by
     * JDBC) and one create lock per NEW phone, which the concurrency rule
     * ("Concurrent purchases by one customer must all land") requires.
     */
    public java.util.Map<String, LoyaltyUser> findOrCreatePendingAll(UUID tenantId,
                                                                    java.util.Collection<String> e164Phones,
                                                                    UUID merchantId) {
        java.util.Map<String, LoyaltyUser> byPhone = new java.util.HashMap<>();
        if (e164Phones.isEmpty()) {
            return byPhone;
        }
        for (LoyaltyUser u : users.findByTenantIdAndPhoneNumberIn(tenantId, e164Phones)) {
            byPhone.put(u.getPhoneNumber(), u);
        }
        java.util.List<String> missing = e164Phones.stream()
                .filter(p -> !byPhone.containsKey(p)).distinct().sorted().toList();
        if (missing.isEmpty()) {
            return byPhone;
        }
        for (String phone : missing) {
            wallets.lockPhoneForCreate(phone);
        }
        for (LoyaltyUser u : users.findByTenantIdAndPhoneNumberIn(tenantId, missing)) {
            byPhone.put(u.getPhoneNumber(), u);
        }
        java.util.List<String> toCreate = missing.stream().filter(p -> !byPhone.containsKey(p)).toList();
        if (toCreate.isEmpty()) {
            return byPhone;
        }
        java.util.Set<String> registered = new java.util.HashSet<>(registrations.findRegisteredAmong(toCreate));
        java.util.Set<String> withWallet = new java.util.HashSet<>(
                wallets.findPhonesWithWallet(toCreate, Wallet.Type.MAIN));
        java.util.Set<String> held = heldAmong(toCreate);
        for (String phone : toCreate) {
            LoyaltyUser u = new LoyaltyUser();
            u.setTenantId(tenantId);
            u.setMerchantId(merchantId);
            u.setPhoneNumber(phone);
            // V40: born ACTIVE when the phone is already registered, as in findOrCreatePending.
            // V82: BLOCKED instead of ACTIVE when the phone is under a fraud hold, as in createWithWallet.
            u.setStatus(!registered.contains(phone) ? LoyaltyUser.Status.PENDING
                    : held.contains(phone) ? LoyaltyUser.Status.BLOCKED : LoyaltyUser.Status.ACTIVE);
            users.save(u);
            byPhone.put(phone, u);
            if (!withWallet.contains(phone)) {
                Wallet main = new Wallet();
                main.setPhoneNumber(phone);
                main.setLabel("Main");
                main.setType(Wallet.Type.MAIN);
                wallets.save(main);
            }
        }
        return byPhone;
    }

    /**
     * Has the owner of this phone proven they hold it? The single question the
     * spend gate and every projection-create asks (V40).
     *
     * <p>Expects an already-normalised E.164 phone — every caller inside this
     * service passes one through {@link #normalizePhone}.
     */
    public boolean isPhoneRegistered(String e164Phone) {
        return registrations.existsByPhoneNumberAndRevokedAtIsNull(e164Phone);
    }

    /**
     * Is this phone under a fraud hold (V82)? The hold is a fact about the
     * PHONE: the MAIN wallet is global per phone, so a hold on one tenant's
     * projection used to leave every other tenant's projection free to spend the
     * same wallet. See {@code PhoneHoldService}. Expects the stored E.164 form.
     */
    public boolean isPhoneHeld(String e164Phone) {
        return phoneHolds != null && e164Phone != null && !e164Phone.isBlank()
                && phoneHolds.existsById(e164Phone);
    }

    /** Which of these phones are held, in ONE query (the batch create). */
    private java.util.Set<String> heldAmong(java.util.Collection<String> e164Phones) {
        if (phoneHolds == null || e164Phones.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<String> held = new java.util.HashSet<>();
        for (com.innbucks.loyaltyservice.entity.PhoneHold h : phoneHolds.findAllById(e164Phones)) {
            held.add(h.getPhoneNumber());
        }
        return held;
    }

    /**
     * True when this projection is PENDING <em>and</em> its phone is genuinely
     * unregistered — i.e. the customer really cannot spend.
     *
     * <p>The distinction matters because a PENDING row is no longer proof of
     * anything on its own: it may simply pre-date the registration, or have been
     * minted by a race. Callers gating a spend must ask this, never
     * {@code status == PENDING}.
     */
    public boolean isRegistrationPending(LoyaltyUser u) {
        return u.getStatus() == LoyaltyUser.Status.PENDING
                && !isPhoneRegistered(u.getPhoneNumber());
    }

    /**
     * Creates the (tenant, phone) projection and, if the phone has none yet, its
     * global MAIN wallet — or returns the projection a concurrent transaction
     * created a moment ago.
     *
     * <p>Two first purchases for one phone used to both miss, both insert, and
     * the loser failed on {@code uk_user_tenant_phone}: a failed checkout for a
     * sale that happened. The per-phone create lock serialises them; the second
     * creator waits for the first to commit, then finds its row here.
     */
    private LoyaltyUser createWithWallet(UUID tenantId, String phoneNumber, UUID merchantId,
                                         LoyaltyUser.Status status) {
        wallets.lockPhoneForCreate(phoneNumber);
        Optional<LoyaltyUser> createdMeanwhile = users.findByTenantIdAndPhoneNumber(tenantId, phoneNumber);
        if (createdMeanwhile.isPresent()) {
            return createdMeanwhile.get();
        }
        LoyaltyUser u = new LoyaltyUser();
        u.setTenantId(tenantId);
        u.setMerchantId(merchantId);
        u.setPhoneNumber(phoneNumber);
        // V82: a phone under a fraud hold gets no ACTIVE projection anywhere, a
        // new tenant's included: BLOCKED instead, as the hold made its other
        // ACTIVE ones (a PENDING one stays PENDING; see PhoneHoldService). A
        // hold placed in the same instant can still leave this row ACTIVE (the
        // hold takes no create lock); spendabilityOf reads the hold itself, so
        // such a row spends nothing either.
        u.setStatus(status == LoyaltyUser.Status.ACTIVE && isPhoneHeld(phoneNumber)
                ? LoyaltyUser.Status.BLOCKED : status);
        users.save(u);

        // Ensure the customer's single GLOBAL MAIN wallet exists. Keyed by phone,
        // so a second LoyaltyUser for the same phone (different tenant) reuses the
        // one wallet rather than creating a per-tenant silo. The create lock taken
        // above covers this too (it is keyed by the phone, not the tenant);
        // uk_wallet_phone_type_pocket is the integrity backstop.
        if (wallets.findFirstByPhoneNumberAndType(phoneNumber, Wallet.Type.MAIN).isEmpty()) {
            Wallet main = new Wallet();
            main.setPhoneNumber(phoneNumber);
            main.setLabel("Main");
            main.setType(Wallet.Type.MAIN);
            wallets.save(main);
        }

        return u;
    }

    /**
     * The four answers to "may this account spend right now" — a VERDICT rather
     * than an exception, so the two spend gates can share one decision and still
     * refuse in their own words.
     *
     * <p><b>Why a verdict and not just a throw.</b> Voucher redemption is the
     * other spend gate, and it must refuse in a cashier's words rather than a
     * points app's: {@link #requireSpendable}'s PENDING copy says points "keep
     * accruing", which is true of a balance and meaningless read aloud to
     * someone holding a gift voucher. Before this split the voucher path had its
     * own hand-rolled branch and had already diverged three ways — no PENDING
     * heal, no V44 on-demand eligibility check, and no INACTIVE refusal at all,
     * so an operator-deactivated holder could still redeem a voucher. One place
     * decides, each caller chooses the wording.
     *
     * @see #spendabilityOf(LoyaltyUser)
     */
    public enum Spendability {
        /** Free to spend. */
        OK,
        /** The phone behind this account has never proven ownership (V40). */
        PENDING_REGISTRATION,
        /** Fraud hold on the phone (V82), or a projection BLOCKED before V82 — only an unblock clears it. */
        BLOCKED,
        /** Deliberately deactivated by an operator. */
        INACTIVE
    }

    /**
     * Decide whether {@code u} may spend — the single home for that question, so
     * a second spend gate cannot drift from this one. Both callers
     * ({@link #requireSpendable} and {@code VoucherService.doRedeem}) map the
     * verdict to their own customer-facing wording; a third must delegate here
     * too rather than re-deriving the rules.
     *
     * <p><b>This method has side effects, deliberately</b> — the PENDING branch
     * heals a stale projection and may register an eligible phone. Both are the
     * documented V40/V44 behaviour and both belong to the decision rather than
     * to the caller's phrasing; see the comments inside.
     *
     * <p>Inside an {@link EligibilityDeferral} scope it may also throw
     * {@link EligibilityCheckDeferred} instead of answering, so the V44
     * directory call happens after the caller's transaction has rolled back
     * rather than under it. The scope catches it and replays the spend; with no
     * scope open it is never thrown.
     *
     * <p>(This doc comment used to sit above {@link Spendability}, where every
     * claim in it was false of the element it was attached to — an enum has no
     * PENDING branch and no side effects. Keep the method's contract on the
     * method.)
     */
    public Spendability spendabilityOf(LoyaltyUser u) {
        // V82: a fraud hold is a property of the PHONE, checked before the
        // projection's own status. The projection's BLOCKED is only a cache of
        // it, so a projection that missed the cache (created in the same instant
        // as the hold, or not yet converged) is refused here all the same.
        if (isPhoneHeld(u.getPhoneNumber())) {
            return Spendability.BLOCKED;
        }
        switch (u.getStatus()) {
            case ACTIVE -> { return Spendability.OK; }
            // V40: PENDING is now a CACHE of a phone-level fact, so this branch
            // consults the fact before refusing. When the phone is registered
            // the row is stale — heal it here and let the spend through.
            //
            // Healing inside the caller's transaction means it rolls back with a
            // failed spend (INSUFFICIENT_FUNDS, say). That is deliberate: the
            // heal is an optimisation, not the mechanism. The sweeper's heal arm
            // converges anything left behind, and the next attempt re-heals.
            //
            // The copy names NO customer action, deliberately. It told the holder
            // to "finish signing up", which was accurate only while every customer
            // reached us through ticketing's OTP registration. Customers who
            // authenticate elsewhere have no such screen, and until their proof
            // reaches us the only honest statement is that setup is incomplete on
            // our side.
            case PENDING -> {
                if (isPhoneRegistered(u.getPhoneNumber())) {
                    u.setStatus(LoyaltyUser.Status.ACTIVE);
                    metrics.incPendingPromoted(1);
                    return Spendability.OK;
                }
                // Nothing has told us this phone is registered. Before refusing,
                // ASK — the eligibility rule (V44) is answerable from here, and
                // making it answerable from here is what stops a customer's
                // first spend depending on a client remembering to register them
                // after sign-in. See OnDemandEligibilityCheck: throttled, silent
                // on every failure, and false means "don't promote" rather than
                // "not a customer".
                //
                // But NOT from inside this transaction when we can avoid it. The
                // ask is an HTTP round trip to the InnBucks directory, and this
                // runs inside the caller's spend transaction — on the voucher
                // path under the voucher's PESSIMISTIC_WRITE row lock — so a slow
                // directory held a pooled connection and that lock for the whole
                // call. Inside an EligibilityDeferral scope (every controller that
                // reaches this gate opens one) the gate throws instead: the spend
                // rolls back, the deferral asks with no transaction open,
                // registers a confirmed customer in its OWN transaction — so that
                // registration commits even if the replayed spend then fails
                // (INSUFFICIENT_FUNDS, say), which the owner accepted: every
                // InnBucks customer is eligible and the sweeper would register
                // them anyway — and replays the spend once, in REPLAY mode, where
                // the fact read above decides and the directory is not asked a
                // second time.
                switch (EligibilityDeferral.currentMode()) {
                    case REPLAY -> { return Spendability.PENDING_REGISTRATION; }
                    case DEFER -> {
                        if (onDemandEligibility.isActive()) {
                            throw new EligibilityCheckDeferred(u.getPhoneNumber());
                        }
                        return Spendability.PENDING_REGISTRATION;
                    }
                    case NONE -> { /* no scope: ask inline, below — the legacy shape */ }
                }
                // Legacy inline shape, for a caller with no deferral scope (or one
                // already inside a transaction, where deferring would poison it).
                // registerPhone is a SELF-invocation here, so it joins this
                // transaction and rolls back with a failed spend; the sweeper
                // converges the phone anyway.
                if (onDemandEligibility.confirmsCustomer(u.getPhoneNumber())) {
                    registerPhone(u.getPhoneNumber(), PhoneRegistration.Source.INNBUCKS_VALIDATE,
                            "on-demand-spend", null, null);
                    // Re-ask the FACT rather than trusting the call to have
                    // recorded one. A confirmed customer is NOT always a
                    // registered phone: registerPhone deliberately leaves a
                    // REVOKED registration revoked when the proof is
                    // eligibility-only, so an operator who revoked this batch
                    // stays reversed instead of being undone by the next spend.
                    // Reading the fact back is what keeps that lever working —
                    // promoting on `confirmsCustomer` alone would hand the spend
                    // through with the row still revoked and still PENDING.
                    if (isPhoneRegistered(u.getPhoneNumber())) {
                        // registerPhone already flipped every projection for this
                        // phone, this managed instance among them, and counted
                        // the promotions — so this only fires if it somehow did
                        // not, and can never double-count.
                        if (u.getStatus() == LoyaltyUser.Status.PENDING) {
                            u.setStatus(LoyaltyUser.Status.ACTIVE);
                            metrics.incPendingPromoted(1);
                        }
                        return Spendability.OK;
                    }
                }
                return Spendability.PENDING_REGISTRATION;
            }
            case BLOCKED -> { return Spendability.BLOCKED; }
            case INACTIVE -> { return Spendability.INACTIVE; }
        }
        // Unreachable while Status has exactly the four values above; a value
        // added later must be classified deliberately rather than defaulting to
        // spendable, so fail closed.
        return Spendability.INACTIVE;
    }

    /**
     * Throws if the user can't perform a *spending* action right now. Use this
     * on every POINTS redemption / outgoing-transfer path so a PENDING (not yet
     * registered) account can accrue but not spend. A BLOCKED account, or any
     * account of a held phone (V82), can do neither: the earn path refuses it
     * on its own ({@code TransactionService.post}).
     *
     * <p>Every message here reaches a CUSTOMER — a cashier reads it off the till
     * or the app renders it verbatim — so all branches stay in the same plain
     * second-person register. PENDING additionally says that points keep
     * accruing, because "you can't spend yet" without "you're still earning"
     * reads as though the balance were lost. The voucher path has its own
     * wording for the same verdicts, which is why the decision lives in
     * {@link #spendabilityOf} and only the copy lives here.
     */
    public void requireSpendable(LoyaltyUser u) {
        switch (spendabilityOf(u)) {
            case OK -> { /* ok */ }
            case PENDING_REGISTRATION -> throw LoyaltyException.forbidden("USER_PENDING",
                    "Your rewards account is still being set up, so these points can't be spent "
                            + "yet. You'll keep earning in the meantime.");
            case BLOCKED -> throw LoyaltyException.forbidden("USER_BLOCKED",
                    "Your account is currently suspended. Please contact support.");
            case INACTIVE -> throw LoyaltyException.forbidden("USER_INACTIVE",
                    "Your account is inactive. Please contact support to reactivate it.");
        }
    }

    /**
     * Throws 403 NOT_WALLET_OWNER unless the caller is acting on their own
     * LoyaltyUser, OR holds an admin role (SUPER_ADMIN / MERCHANT_ADMIN /
     * SHOP_ADMIN) that's explicitly allowed to act on behalf of another user
     * (customer-support reversals, merchant-ops actions, etc.).
     *
     * <p>Used by every endpoint that accepts a {@code userId} from the URL or
     * body — without this check a logged-in CUSTOMER could drain or read any
     * other user's data simply by guessing or harvesting their UUID.
     *
     * <p>"Own" means the caller's PROVEN phone
     * ({@link com.innbucks.loyaltyservice.security.CallerDetails#currentProvenPhone()},
     * FC-77): a cashier or gate scanner whose account carries a customer's
     * number typed in by someone else owns nothing here.
     */
    public void requireCallerOwnsOrIsAdmin(LoyaltyUser target) {
        com.innbucks.loyaltyservice.security.AccessPolicy.requireOwnsWalletOrIsAdmin(target);
    }

    /**
     * Who may burn {@code target}'s points through {@code POST /loyalty/redeem}:
     * the wallet's owner (caller phone == target phone), or a staff caller —
     * SUPER_ADMIN, MERCHANT_ADMIN, SHOP_ADMIN or <b>SHOP_USER</b> — acting for a
     * customer standing at the till (owner decision 2026-10: cashiers burn
     * points). Throws 403 {@code NOT_WALLET_OWNER} otherwise, with the same
     * message as {@link #requireCallerOwnsOrIsAdmin}.
     *
     * <p><b>Redemption only.</b> It is deliberately a separate method rather than
     * SHOP_USER added to {@link #requireCallerOwnsOrIsAdmin}, which also gates
     * {@code GET /users/{id}/transactions}: a cashier gains the burn and nothing
     * else. This check alone does NOT bind the staff caller to a merchant —
     * {@code RedemptionService} runs {@code MerchantAuthz} for every caller that
     * is not a plain customer, so a cashier burns only at its own merchant.
     */
    public void requireCallerMayRedeemFor(LoyaltyUser target) {
        requireCallerMayRedeemForPhone(target.getPhoneNumber());
    }

    /**
     * {@link #requireCallerMayRedeemFor} for an account named by its PHONE,
     * before that account is looked up — the phone-keyed burn. Same rule, same
     * refusal. It exists so a CUSTOMER naming somebody else's number is refused
     * {@code NOT_WALLET_OWNER} whether or not that number has an account here:
     * looking it up first would answer 404 for an unknown phone and 403 for a
     * known one, telling any customer which phones are enrolled in which
     * program. Expects the stored E.164 form ({@link #normalizePhone}).
     *
     * <p>The owner branch reads the caller's PROVEN phone (FC-77). Staff never
     * needed it — they pass on their role — so a till is unaffected; what it
     * stops is a token with no burn role (a gate scanner's) passing as the
     * owner of the number its account was given.
     */
    public void requireCallerMayRedeemForPhone(String e164Phone) {
        com.innbucks.loyaltyservice.security.AccessPolicy.requireMayRedeemForPhone(e164Phone);
    }

    /**
     * Strict owner check: the caller must be acting on their OWN loyalty account.
     * Unlike {@link #requireCallerOwnsOrIsAdmin}, admin roles do NOT bypass this.
     *
     * <p>Use where "acting on behalf of another user" has no legitimate meaning and
     * would be a minting/hijack vector — e.g. the user credited by consuming a QR
     * MUST be the scanning caller, and the sender of a P2P transfer-QR MUST be the
     * caller who drafted it. An admin bypass there would let a merchant admin (who
     * can self-issue a merchant QR) or any privileged caller move value to/from an
     * arbitrary account.
     *
     * <p>Compares the caller's PROVEN phone (FC-77). The raw claim let a merchant
     * admin create a SHOP_ADMIN on a customer's number, sign in as it and pass
     * this check on that customer's wallet.
     */
    public void requireCallerOwns(LoyaltyUser target) {
        com.innbucks.loyaltyservice.security.AccessPolicy.requireOwnsWallet(target);
    }

    // Internal lifecycle hooks used by FraudService and admin flows. These
    // affect the LoyaltyUser's status within the loyalty program only — they
    // do NOT change the user's account state in user-service.
    public LoyaltyUser deactivate(UUID tenantId, UUID userId) {
        LoyaltyUser u = require(tenantId, userId);
        u.setStatus(LoyaltyUser.Status.INACTIVE);
        // Stamped so registerPhone can tell this apart from a sweeper age-out
        // and leave it alone: a deliberate deactivation must not be undone by
        // the customer simply logging in again.
        u.setStatusReason(LoyaltyUser.StatusReason.OPERATOR);
        return u;
    }

    // Placing and lifting a fraud hold live in PhoneHoldService (V82): a hold is
    // a property of the PHONE, so it is placed on, and lifted from, every
    // projection of the phone at once, never one tenant's row.

    public LoyaltyUser require(UUID tenantId, UUID userId) {
        LoyaltyUser u = users.findById(userId)
                .orElseThrow(() -> LoyaltyException.notFound("user"));
        if (!u.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "user belongs to a different tenant");
        }
        return u;
    }

    /**
     * Resolve a LoyaltyUser by phone number within the caller's tenant. The
     * lookup is tenant-scoped by construction (the {@code uk_user_tenant_phone}
     * unique key), so — unlike {@link #require(UUID, UUID)} — there's no
     * cross-tenant branch: a phone that exists only under another tenant simply
     * returns empty → 404, which also avoids revealing that the number exists
     * elsewhere on the platform. The supplied phone is normalised to the stored
     * E.164 form first, so a caller passing {@code 0771234567} / {@code 771234567}
     * / {@code +263771234567} all resolve to the one row.
     */
    public LoyaltyUser requireByPhone(UUID tenantId, String phoneNumber) {
        return findByPhone(tenantId, phoneNumber).orElseThrow(() -> LoyaltyException.notFound("user"));
    }

    /** {@link #requireByPhone} without the 404: empty when the phone has no account in the tenant. */
    public Optional<LoyaltyUser> findByPhone(UUID tenantId, String phoneNumber) {
        return users.findByTenantIdAndPhoneNumber(tenantId, normalizePhone(phoneNumber));
    }

    /**
     * Called by user-service via the {@code /loyalty/internal/users/promote}
     * webhook the moment a phone completes registration. Flips every
     * {@link LoyaltyUser.Status#PENDING} row matching that phone — across all
     * tenants — to {@link LoyaltyUser.Status#ACTIVE} so the receiver can now
     * spend whatever accrued while they were unregistered.
     *
     * <p>Idempotent. Already-ACTIVE rows are left alone; BLOCKED/INACTIVE rows
     * stay where they are (registration doesn't unblock fraud holds).
     *
     * @return count of rows promoted in this call.
     */
    public int promoteByPhone(String phoneNumber) {
        return registerPhone(phoneNumber, PhoneRegistration.Source.TICKETING_OTP, null, null, null)
                .projectionsPromoted();
    }

    /**
     * Outcome of {@link #registerPhone}. {@code newlyRegistered} is false on a
     * replay or a second proof for a phone already registered;
     * {@code projectionsPromoted} counts rows whose status actually changed, so
     * a caller can stay silent on a no-op instead of re-notifying a customer
     * every time they log in.
     */
    public record RegistrationResult(boolean newlyRegistered, int projectionsPromoted, boolean replay) {}

    /**
     * Records that the owner of {@code phoneNumber} has PROVEN they hold it, and
     * brings every projection of that phone into line (V40).
     *
     * <p>This is the one write path for the phone-level fact. Both proofs go
     * through it — ticketing's OTP webhook via {@link #promoteByPhone}, and the
     * partner endpoint the app's middleware calls — so there is a single place
     * where "what counts as proven" is decided, and a single place to audit.
     *
     * <p>What it moves, and what it deliberately does not:
     * <ul>
     *   <li>PENDING → ACTIVE. The whole point.</li>
     *   <li>INACTIVE + {@code PENDING_EXPIRED} → ACTIVE. An age-out is the
     *       sweeper saying "nobody ever proved this"; a proof answers exactly
     *       that. Without this an app customer who waited 90 days for a signal
     *       that did not exist stays unspendable forever.</li>
     *   <li><b>BLOCKED is never touched.</b> That is a fraud hold, and proving
     *       you own a number says nothing about the hold.</li>
     *   <li><b>INACTIVE + {@code OPERATOR} is never touched.</b> A human took
     *       this account out of the programme on purpose; a login must not
     *       silently undo them.</li>
     * </ul>
     *
     * <p>Replay: {@code assertedAt} is monotonic per phone. An assertion not
     * strictly newer than the last one recorded is a replay — the caller
     * retried, or an old token was re-sent — and returns without side effects.
     * Callers passing null (the ticketing webhook, which has no such token)
     * always proceed; the row-level work is idempotent anyway.
     */
    public RegistrationResult registerPhone(String phoneNumber,
                                            PhoneRegistration.Source source,
                                            String sourceRef,
                                            Instant assertedAt,
                                            String assertionJti) {
        String phone = normalizePhone(phoneNumber);

        // Serialise concurrent proofs for one phone (two devices logging in, or
        // an app assertion racing ticketing's webhook) so they cannot both
        // insert. A row that appears between this lock and the insert surfaces
        // as a PK violation, which means someone else won the race — the same
        // outcome we wanted.
        Optional<PhoneRegistration> existing = registrations.lockByPhoneNumber(phone);
        boolean newlyRegistered = existing.isEmpty();

        PhoneRegistration reg = existing.orElseGet(() -> {
            PhoneRegistration fresh = new PhoneRegistration();
            fresh.setPhoneNumber(phone);
            fresh.setRegisteredAt(Instant.now());
            return fresh;
        });

        if (!newlyRegistered && assertedAt != null
                && reg.getLastAssertedAt() != null
                && !assertedAt.isAfter(reg.getLastAssertedAt())) {
            return new RegistrationResult(false, 0, true);
        }

        // INNBUCKS_VALIDATE (V44) is an ELIGIBILITY signal, not an ownership
        // proof, so it must never override a STRONGER fact already recorded on an
        // existing row — and both facts it must not override are exactly what the
        // V44 batch-revocation lever depends on:
        //
        //  1. A REVOCATION. An operator revoking `WHERE source='INNBUCKS_VALIDATE'`
        //     (reversing the eligibility decision, or cleaning a batch) must stay
        //     reversed. The block below reinstates a revoked row on any fresh
        //     proof — correct for a real proof (OTP/assertion/key), WRONG for a
        //     mere eligibility check, which the app fires on every login: the
        //     first customer to open the app would resurrect their own revocation.
        //     So an eligibility check leaves a revoked row revoked and promotes
        //     nothing (the phone is deliberately unregistered).
        //  2. A stronger SOURCE. A phone already proven by OTP/assertion/key must
        //     keep that source; relabelling it INNBUCKS_VALIDATE would make the
        //     revoke query capture a genuinely-proven customer (over-revoking),
        //     and desync source from `registered_at` (which keeps the FIRST proof)
        //     so the incident-response `source + registered_at BETWEEN` queries
        //     break. So an eligibility check on a live already-registered phone
        //     only (re)converges projections; it writes no source, clears no
        //     revocation. A real proof still overwrites INNBUCKS_VALIDATE, so a
        //     customer who later OTP-verifies correctly graduates out of the
        //     eligibility-only population.
        //
        // Every OTHER source takes the else-branch below exactly as before, so
        // their behaviour is byte-for-byte unchanged; only the new source is
        // special.
        boolean eligibilityOnly = source == PhoneRegistration.Source.INNBUCKS_VALIDATE;
        if (!newlyRegistered && eligibilityOnly && reg.getRevokedAt() != null) {
            return new RegistrationResult(false, 0, false);
        }
        if (newlyRegistered || !eligibilityOnly) {
            reg.setSource(source);
            if (sourceRef != null && !sourceRef.isBlank()) {
                reg.setSourceRef(sourceRef);
            }
            if (assertedAt != null) {
                reg.setLastAssertedAt(assertedAt);
                reg.setLastAssertionJti(assertionJti);
            }
            // A fresh proof reinstates a revoked registration. Revocation answers
            // a compromised credential, not a bad customer, so the customer
            // proving themselves again through a sound channel is the intended
            // recovery. An eligibility check is NOT such a proof — it never
            // reaches here on an existing row (guarded above).
            reg.setRevokedAt(null);
            reg.setRevokedReason(null);
        }
        registrations.save(reg);

        // V82: a proof never frees a held phone. Every projection this
        // registration would make ACTIVE becomes BLOCKED instead (the
        // born-BLOCKED rule of createWithWallet), and the hold's lift returns
        // them to ACTIVE. Only the ones made spendable count as promoted.
        boolean held = isPhoneHeld(phone);
        int promoted = 0;
        for (LoyaltyUser u : users.findByPhoneNumber(phone)) {
            boolean moves = u.getStatus() == LoyaltyUser.Status.PENDING
                    || (u.getStatus() == LoyaltyUser.Status.INACTIVE
                        && u.getStatusReason() == LoyaltyUser.StatusReason.PENDING_EXPIRED);
            if (moves) {
                u.setStatus(held ? LoyaltyUser.Status.BLOCKED : LoyaltyUser.Status.ACTIVE);
                u.setStatusReason(null);
                if (!held) {
                    promoted++;
                }
            }
        }
        metrics.incPendingPromoted(promoted);
        metrics.incPhoneRegistered(source.name());
        return new RegistrationResult(newlyRegistered, promoted, false);
    }

    /**
     * Canonicalise an inbound phone to E.164 ({@code +<cc><national>}) against
     * this cell's country. Every phone that enters the service — enrolment,
     * pending-create, by-phone lookup, and the registration-promote webhook —
     * passes through here, so the loyalty projection keys off the exact E.164
     * form user-service stores. Blank or unparseable is rejected 400 rather
     * than creating a wallet/user under a spelling nothing else will match.
     *
     * <p>Public because a caller that PROVES a phone before registering it must
     * prove the same spelling it stores — {@code PartnerRegistrationController}'s
     * innbucks mode canonicalises first, then probes ownership of that exact
     * value, so it cannot prove one spelling and register another.
     */
    public String normalizePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            throw LoyaltyException.badRequest("BAD_PHONE", "Please provide a phone number.");
        }
        return MsisdnValidator.normalizeToE164(raw, deploymentCountry)
                .orElseThrow(() -> LoyaltyException.badRequest("BAD_PHONE", "Invalid phone number: " + raw));
    }

    /**
     * {@link #normalizePhone}, then refused unless it is a mobile number of this
     * cell's country (FC-84). For the points transfer's recipient: a transfer to
     * an unknown number creates an account and messages that number, so it may
     * only reach a phone that can be one of our customers. An unparseable
     * number keeps its {@code BAD_PHONE}.
     */
    /**
     * The country a {@code toPhone} transfer recipient must be a mobile number of
     * ({@link #normalizeLocalMobile}): this cell's {@code innbucks.country}. Read by
     * the Super app's transfer-limits answer, so it names the country the refusal
     * actually checks.
     */
    public String recipientCountry() {
        return deploymentCountry;
    }

    public String normalizeLocalMobile(String raw) {
        return normalizeLocalMobile(raw, "Points can only be sent to a local mobile number.");
    }

    /** The FC-84 recipient code for a recipient that is not a local mobile. */
    public static final String RECIPIENT_NOT_LOCAL_MOBILE = "RECIPIENT_NOT_LOCAL_MOBILE";

    /** What a voucher recipient that is not a local mobile is told (2026-12-16). */
    public static final String VOUCHER_RECIPIENT_NOT_LOCAL_MOBILE =
            "Vouchers can only be sent to a local mobile number.";

    /**
     * {@link #normalizeLocalMobile(String)} with the refusal's own words: the
     * same {@code 400 RECIPIENT_NOT_LOCAL_MOBILE}, for a voucher recipient typed on
     * the portal or by a customer (2026-12-16). Unparseable stays {@code BAD_PHONE}.
     */
    public String normalizeLocalMobile(String raw, String message) {
        String e164 = normalizePhone(raw);
        if (!isLocalMobile(e164)) {
            throw LoyaltyException.badRequest(RECIPIENT_NOT_LOCAL_MOBILE, message);
        }
        return e164;
    }

    /** Whether an E.164 number is a mobile number of this cell's country. */
    public boolean isLocalMobile(String e164) {
        return MsisdnValidator.isLocalMobile(e164, deploymentCountry);
    }

    public static Dtos.UserResponse toResponse(LoyaltyUser u) {
        return new Dtos.UserResponse(u.getId(), u.getTenantId(), u.getPhoneNumber(),
                u.getRole().name(), u.getStatus().name());
    }
}

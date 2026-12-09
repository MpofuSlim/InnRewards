package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.LoyaltyRefreshToken;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyRefreshTokenRepository;
import com.innbucks.loyaltyservice.security.LoyaltySessionIssuer;
import com.innbucks.loyaltyservice.security.PhoneProof;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Issues and renews loyalty sessions (V43) — the half of the session story the
 * access token could not carry.
 *
 * <h2>What this fixes</h2>
 * {@link LoyaltySessionIssuer} mints a 12h phone-scoped access token, and that
 * TTL was doing double duty as the lifetime AND the whole revocation story
 * (the token has no {@code userId}, so the fleet's tokenVersion denylist cannot
 * reach it). The cost of that landed on the customer: registration is a
 * PERMANENT phone-level fact (V40), so a customer proves their phone once — but
 * with nothing able to renew the session, the app had to obtain a new proof
 * every twelve hours, and the only live proof channel is an SMS OTP. One SMS
 * per customer for life became one SMS per twelve hours, per device.
 *
 * <h2>Why not simply renew the access token from itself</h2>
 * Because then the access token IS the refresh credential, and a stolen copy
 * renews forever alongside the legitimate one. Both keep working, so there is
 * no moment at which the theft is observable. Rotation through a separate,
 * server-recorded credential is what makes a second holder detectable at all:
 * each refresh retires the presented row, so presenting a spent one means two
 * parties hold credentials from the same chain.
 *
 * <h2>The three operations</h2>
 * <ul>
 *   <li>{@link #start} — a customer holding a FRESH, phone-proved access token
 *       trades it for a chain, once per proof (FC-83). This is the bootstrap; it
 *       mints no proof and grants nothing the caller did not already hold.</li>
 *   <li>{@link #refresh} — rotate. Retires the presented row, issues its
 *       successor, and hands back a fresh access token.</li>
 *   <li>{@link #signOut} — revoke every chain of the token's phone (FC-83),
 *       and since 2026-12-09 every access token of the phone issued so far
 *       ({@code PhoneSessionRevocations}). Sign-out becomes an event rather than
 *       a wait.</li>
 * </ul>
 *
 * <h2>What a refresh is NOT allowed to do</h2>
 * It never re-proves a phone and never registers one. A refresh is only ever
 * the continuation of a proof someone already performed, which is why
 * {@link #refresh} re-asks {@link UserService#isPhoneRegistered} on every call:
 * an operator who revokes a registration (the V40 tombstone) has signed that
 * customer out, and a chain that kept minting access tokens past that point
 * would quietly outlive the decision.
 */
@Service
@Slf4j
public class LoyaltySessionService {

    /**
     * Human-visible prefix on the opaque token. It is not a credential and is
     * not parsed — it exists so a leaked value is identifiable at a glance in a
     * log, a bug report or a secret scanner, instead of reading as anonymous
     * base64.
     */
    static final String TOKEN_PREFIX = "LRT-";

    /**
     * 32 bytes of {@link SecureRandom}. Full entropy is what makes the bare
     * SHA-256 at rest correct rather than a shortcut — the fleet's keyed-HMAC
     * rule exists for LOW-entropy secrets (a six-digit OTP, a voucher code)
     * whose whole space can be walked through a fast hash. There is no such
     * space here.
     */
    private static final int TOKEN_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final LoyaltyRefreshTokenRepository tokens;
    private final LoyaltySessionIssuer sessionIssuer;
    private final UserService userService;
    private final LoyaltyMetrics metrics;
    /** Ends a phone's live ACCESS tokens too when it is signed out (2026-12-09). */
    private final com.innbucks.loyaltyservice.security.PhoneSessionRevocations accessRevocations;

    /**
     * How long an unused refresh token stays usable. SLIDING — every rotation
     * issues a successor with a fresh window — so an app in ordinary use never
     * re-proves, which is the entire point. An app untouched for the whole
     * window ages out and the customer proves the phone once more, which is the
     * bound that stops an abandoned device being a permanent credential.
     *
     * <p>Ninety days is chosen to sit well beyond any normal gap in use while
     * still being a real expiry. Shorten it to cut the value of a stolen device;
     * lengthening it should be a deliberate decision, not a convenience.
     */
    private final long refreshTtlDays;

    /**
     * How old a phone proof may be when it opens a chain (FC-83). The app calls
     * the exchange right after the OTP verify that minted the token, so a
     * minute is the real need; ten leave room for a slow network and a retry.
     * Past it, the token is a session someone has been holding, not a proof
     * that just happened, and it opens nothing.
     */
    private final Duration exchangeMaxAge;

    /** A token minted up to this far in the future (another pod's clock) still counts as fresh. */
    static final Duration CLOCK_SKEW = Duration.ofSeconds(60);

    public LoyaltySessionService(LoyaltyRefreshTokenRepository tokens,
                                 LoyaltySessionIssuer sessionIssuer,
                                 UserService userService,
                                 LoyaltyMetrics metrics,
                                 com.innbucks.loyaltyservice.security.PhoneSessionRevocations accessRevocations,
                                 @Value("${loyalty.session.refresh-ttl-days:90}") long refreshTtlDays,
                                 @Value("${loyalty.session.exchange-max-age-seconds:600}") long exchangeMaxAgeSeconds) {
        this.tokens = tokens;
        this.sessionIssuer = sessionIssuer;
        this.userService = userService;
        this.metrics = metrics;
        this.accessRevocations = accessRevocations;
        this.refreshTtlDays = refreshTtlDays;
        this.exchangeMaxAge = Duration.ofSeconds(exchangeMaxAgeSeconds > 0 ? exchangeMaxAgeSeconds : 600);
    }

    /**
     * What every one of the three operations hands back: a short-lived access
     * token for the loyalty API, and the refresh token that will renew it.
     *
     * <p>{@code phoneNumber} is included because on a refresh the caller sends
     * no phone at all — the row the presented token resolves to is the only
     * thing that knows whose session this is, and an app restarted from cold
     * storage would otherwise hold a live session it could not name.
     */
    public record Session(String phoneNumber,
                          String accessToken,
                          long expiresInSeconds,
                          String refreshToken,
                          long refreshExpiresInSeconds) {}

    /**
     * Trades a FRESH phone proof for a refresh chain (FC-83).
     *
     * <p><b>This grants no new authority.</b> The caller already holds a session
     * for this phone; the exchange only makes that session renewable. The
     * controller is what establishes that the caller holds one — it accepts the
     * call solely from a token carrying a phone-scoped scope marker, so a staff
     * token cannot walk this path.
     *
     * <p><b>Only a fresh proof, only once.</b> It used to accept any live
     * loyalty access token, so one captured 12-hour token opened as many
     * independent chains as its holder liked, each renewing for 90 days. Now
     * the presenting token must:
     * <ul>
     *   <li>have been minted within {@code exchangeMaxAge} (10 minutes: the app
     *       calls this right after the OTP verify);</li>
     *   <li>not have been handed out by a chain itself (an exchange's or a
     *       refresh's access token carries {@code sessionChain});</li>
     *   <li>never have opened a chain before: its {@code jti} is recorded on the
     *       chain's first row, checked under the phone's lock, and backed by a
     *       unique index.</li>
     * </ul>
     * Every refusal is one opaque {@code 401 SESSION_EXCHANGE_REJECTED}; the
     * reason is logged and counted, never returned. The fix for the client is
     * the same each time: verify the phone again.
     *
     * <p>A database row rather than a Redis key holds the "used once" fact: it
     * is written in the same transaction as the chain it guards (no window where
     * the proof is spent and no chain exists, or the reverse), and the exchange
     * needs no second store to answer.
     *
     * @param e164Phone the phone from the caller's OWN token claim, never a
     *                  request field — a body phone would let any holder of one
     *                  valid session open a chain on someone else's number.
     * @param originScope the presented token's scope marker, recorded on the
     *                  chain so it still names its proof channel months later.
     * @param proof     the presented token's {@code jti}, {@code iat} and chain
     *                  marker, as {@code JwtFilter} read them; null refuses.
     */
    @Transactional
    public Session start(String e164Phone, String originScope, PhoneProof proof) {
        Instant now = Instant.now();
        String refusal = exchangeRefusal(proof, now);
        if (refusal != null) {
            throw exchangeRefused(e164Phone, refusal);
        }
        String jtiHash = hash(proof.tokenId());
        tokens.lockPhone(e164Phone);
        if (tokens.existsByOriginJtiHash(jtiHash)) {
            throw exchangeRefused(e164Phone, "proof_reused");
        }
        UUID chainId = UUID.randomUUID();
        String refreshToken = persistNewToken(chainId, e164Phone, originScope, jtiHash);
        metrics.incLoyaltySession("started");
        log.info("Loyalty session chain started phone={} chain={} origin={}",
                MsisdnMasking.mask(e164Phone), chainId, originScope);
        return session(e164Phone, refreshToken);
    }

    /** Why this proof may not open a chain, or null when it may. Never throws. */
    String exchangeRefusal(PhoneProof proof, Instant now) {
        if (proof == null || proof.tokenId() == null || proof.tokenId().isBlank()) {
            return "no_token_id";
        }
        if (proof.fromChain()) {
            return "from_chain";
        }
        Instant issuedAt = proof.issuedAt();
        if (issuedAt == null) {
            return "no_issued_at";
        }
        if (issuedAt.isAfter(now.plus(CLOCK_SKEW))) {
            return "issued_in_future";
        }
        if (issuedAt.isBefore(now.minus(exchangeMaxAge))) {
            return "stale";
        }
        return null;
    }

    private LoyaltyException exchangeRefused(String e164Phone, String reason) {
        metrics.incLoyaltySessionRejected("exchange_" + reason);
        log.info("Loyalty session exchange refused phone={} reason={}", MsisdnMasking.mask(e164Phone), reason);
        return LoyaltyException.unauthorized("SESSION_EXCHANGE_REJECTED",
                "This sign-in can no longer start a session. Please verify your phone again.");
    }

    /**
     * Rotates a refresh token: retires the presented row, issues its successor
     * in the same chain, and returns a fresh access token.
     *
     * <h2>Reuse detection</h2>
     * A row that is already {@code usedAt} is not "not found" — it is a second
     * party presenting a credential the legitimate device already spent. Nothing
     * distinguishes the two holders, so the whole chain is revoked and both are
     * signed out; the customer proves their phone again. Treating this as an
     * ordinary rejection would leave the attacker's copy of the CURRENT token
     * working.
     *
     * <p>Every other failure — unknown, revoked, expired — answers the same
     * opaque 401. Which one it was is logged, never returned: telling a holder
     * that a token was revoked rather than unknown tells them something about an
     * account they may not own.
     *
     * <h2>The refusal COMMITS</h2>
     * {@code noRollbackFor = LoyaltyException.class} is load-bearing. Two
     * refusals write before they throw — the reuse revocation and the
     * registration-revoked revocation — and a plain {@code @Transactional}
     * rolled both back with the very exception that reported them: the chain
     * was logged and counted as revoked and stayed renewable, so the thief's copy
     * of the tip kept working. Every {@link LoyaltyException} thrown here is a
     * refusal ({@link #rejected()}), and none follows a write that should be
     * undone; anything else (a failed mint, a database error) still rolls back.
     * Pinned end to end by {@code TokenRetentionPurgeIT}.
     *
     * <h2>Races (FC-83)</h2>
     * The row is spent with ONE guarded UPDATE ({@code markUsed}: unused,
     * unrevoked, in date), under the phone's advisory lock, which every logout,
     * exchange and "sign out everywhere" takes too. So:
     * <ul>
     *   <li>two overlapping refreshes of one token: the first wins, the second
     *       finds the row spent and is a replay, which revokes the chain
     *       (stamped after its wait, so the first's successor goes too). The
     *       app must single-flight its refreshes;</li>
     *   <li>a refresh racing a revocation: either the refresh commits first and
     *       the revocation, starting after it, takes its successor; or the
     *       revocation commits first and the refresh finds its row revoked. No
     *       live successor survives a revocation either way.</li>
     * </ul>
     * Refused here after the spend (a revoked registration), the spent row
     * commits with the chain's revocation, which is harmless: the chain is dead.
     */
    @Transactional(noRollbackFor = LoyaltyException.class)
    public Session refresh(String presentedToken) {
        LoyaltyRefreshToken row = lookup(presentedToken)
                .orElseThrow(() -> {
                    metrics.incLoyaltySessionRejected("unknown");
                    return rejected();
                });

        // FC-83: every write of this phone's sessions queues here — another
        // refresh of the same token, a logout, a "sign out everywhere". The
        // clock is read AFTER the wait, so a revocation this refresh makes is
        // stamped later than anything the call it waited for wrote.
        tokens.lockPhone(row.getPhoneNumber());
        Instant now = Instant.now();

        // Spend the presented row with ONE guarded statement, never a save of
        // the copy read above: that save wrote its stale revoked_at = NULL back
        // over a revocation committed in between, and two overlapping refreshes
        // of one token both passed.
        if (tokens.markUsed(row.getId(), now) == 0) {
            LoyaltyRefreshTokenRepository.RowState state = tokens.findStateById(row.getId()).orElse(null);
            if (state == null || state.getRevokedAt() != null) {
                metrics.incLoyaltySessionRejected("revoked");
                log.info("Loyalty refresh refused: revoked chain phone={} chain={}",
                        MsisdnMasking.mask(row.getPhoneNumber()), row.getChainId());
                throw rejected();
            }
            if (state.getUsedAt() != null) {
                // The signal this whole design exists to produce: a credential
                // the chain already spent, presented again. Revoke the family,
                // not just this row: the other holder has the successor too.
                // This includes a second refresh that overlapped the first —
                // the first's successor is revoked with the rest.
                int revoked = tokens.revokeChain(row.getChainId(), now, "reuse_detected");
                metrics.incLoyaltySessionRejected("reuse_detected");
                log.warn("Loyalty refresh token REUSE detected — chain revoked phone={} chain={} rows={}",
                        MsisdnMasking.mask(row.getPhoneNumber()), row.getChainId(), revoked);
                throw rejected();
            }
            metrics.incLoyaltySessionRejected("expired");
            log.info("Loyalty refresh refused: expired chain phone={} chain={}",
                    MsisdnMasking.mask(row.getPhoneNumber()), row.getChainId());
            throw rejected();
        }

        // A refresh continues a proof; it never performs one. If the phone's
        // registration has been revoked since the chain started, the operator
        // has signed this customer out — a chain that kept minting access
        // tokens past that point would quietly outlive the decision.
        if (!userService.isPhoneRegistered(row.getPhoneNumber())) {
            tokens.revokeChain(row.getChainId(), now, "registration_revoked");
            metrics.incLoyaltySessionRejected("registration_revoked");
            log.warn("Loyalty refresh refused: phone no longer registered — chain revoked phone={} chain={}",
                    MsisdnMasking.mask(row.getPhoneNumber()), row.getChainId());
            throw rejected();
        }

        String successor = persistNewToken(row.getChainId(), row.getPhoneNumber(), row.getOriginScope(), null);
        metrics.incLoyaltySession("refreshed");
        return session(row.getPhoneNumber(), successor);
    }

    /**
     * Signs the presented token's phone out of EVERY loyalty session (FC-83):
     * every chain of that phone, on every device. It used to end only the
     * presented chain, so "sign out" on one phone left every other device (and
     * any chain a stolen token had opened) renewing for 90 days.
     *
     * <p>Deliberately idempotent and silent about what it found: an unknown or
     * already-dead token is a successful sign-out, because the outcome the
     * caller wanted — this credential no longer works — is true either way.
     * Answering otherwise would turn sign-out into an oracle for whether a token
     * exists. A token of the phone that is spent, revoked or expired still signs
     * the phone out: whoever holds one held that phone's session.
     */
    @Transactional
    public void signOut(String presentedToken) {
        lookup(presentedToken).ifPresent(row -> {
            tokens.lockPhone(row.getPhoneNumber());
            int revoked = tokens.revokeAllForPhone(row.getPhoneNumber(), Instant.now(), "signed_out");
            // ...and every access token of the phone issued so far, after commit
            // (security hardening batch, 2026-12-09). They used to live out 12 h.
            accessRevocations.revokeAfterCommit(row.getPhoneNumber());
            metrics.incLoyaltySession("signed_out");
            log.info("Loyalty session signed out everywhere phone={} chain={} rows={}",
                    MsisdnMasking.mask(row.getPhoneNumber()), row.getChainId(), revoked);
        });
    }

    /**
     * Revokes every chain of a phone — "sign this customer out everywhere".
     *
     * <p>The lever the access token's TTL was standing in for. Still not
     * reachable from the customer API: its one endpoint is the customer-support
     * sign-out ({@code POST /loyalty/support/lookups/{lookupId}/sign-out}), gated
     * on the {@code loyalty-support:manage} PERMISSION, logged, and aimed only at
     * the customer the agent looked up — the phone comes from that lookup, never
     * from the request. Callers pass a short machine reason (it is logged and
     * stored in a VARCHAR(64)); a support sign-out's typed reason is kept as a
     * support note instead.
     */
    @Transactional
    public int revokeAllForPhone(String e164Phone, String reason) {
        // The phone's lock first (FC-83): a refresh in flight either commits its
        // successor before this UPDATE starts (and is revoked by it), or waits
        // and then finds its row revoked.
        tokens.lockPhone(e164Phone);
        int revoked = tokens.revokeAllForPhone(e164Phone, Instant.now(), reason);
        // Every access token of the phone too, after commit, whether or not it
        // had a chain: an OTP session never exchanged has none and still lives
        // 12 hours (security hardening batch, 2026-12-09).
        accessRevocations.revokeAfterCommit(e164Phone);
        if (revoked > 0) {
            metrics.incLoyaltySession("revoked");
            log.warn("Loyalty sessions revoked for phone={} rows={} reason={}",
                    MsisdnMasking.mask(e164Phone), revoked, reason);
        }
        return revoked;
    }

    private Session session(String e164Phone, String refreshToken) {
        return new Session(
                e164Phone,
                sessionIssuer.issueForChain(e164Phone),
                sessionIssuer.ttlSeconds(),
                refreshToken,
                Duration.ofDays(refreshTtlDays).toSeconds());
    }

    /** Generates a token, stores only its hash, and returns the token ONCE. */
    private String persistNewToken(UUID chainId, String e164Phone, String originScope, String originJtiHash) {
        byte[] raw = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(raw);
        String token = TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);

        Instant now = Instant.now();
        LoyaltyRefreshToken row = new LoyaltyRefreshToken();
        row.setTokenHash(hash(token));
        row.setPhoneNumber(e164Phone);
        row.setChainId(chainId);
        row.setOriginScope(originScope);
        row.setOriginJtiHash(originJtiHash);
        row.setIssuedAt(now);
        row.setExpiresAt(now.plus(Duration.ofDays(refreshTtlDays)));
        tokens.save(row);
        return token;
    }

    private Optional<LoyaltyRefreshToken> lookup(String presentedToken) {
        if (presentedToken == null || presentedToken.isBlank()) {
            return Optional.empty();
        }
        return tokens.findByTokenHash(hash(presentedToken.trim()));
    }

    /**
     * SHA-256, lowercase hex. Bare rather than keyed because the input is 32
     * random bytes — see the class javadoc.
     */
    static String hash(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandated by the JDK; unreachable in practice.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * One answer for every refusal. The FE branches on the status, never on a
     * reason — and there is only one correct client behaviour anyway: obtain a
     * fresh phone proof.
     */
    private static LoyaltyException rejected() {
        return LoyaltyException.unauthorized("SESSION_REFRESH_REJECTED",
                "This session can no longer be renewed. Please sign in again.");
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.LoyaltyRefreshToken;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.LoyaltyRefreshTokenRepository;
import com.innbucks.loyaltyservice.security.LoyaltySessionIssuer;
import com.innbucks.loyaltyservice.security.PhoneProof;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The refresh path (V43) — what lets a customer's loyalty session outlive its
 * 12h access token without a second SMS.
 *
 * <p><b>What is actually at stake here.</b> The access token carries no
 * {@code userId}, so the fleet's tokenVersion denylist cannot reach it and its
 * TTL was the ONLY thing that ever ended it. The obvious fixes — a longer TTL,
 * or letting a token renew itself — both turn it into a bearer credential
 * nothing can withdraw, and a stolen copy would renew alongside the legitimate
 * one with no moment at which the theft became visible. The whole point of a
 * separate, rotating, server-recorded credential is that a second holder
 * becomes DETECTABLE. {@link #reusingASpentTokenRevokesTheWholeChain()} is that
 * property; if it ever goes green by accident this design has lost its reason
 * to exist.
 */
class LoyaltySessionServiceTest {

    private static final String PHONE = "+263777224008";
    private static final String OTP_SCOPE = "loyalty-otp";

    private LoyaltyRefreshTokenRepository tokens;
    private LoyaltySessionIssuer issuer;
    private UserService users;
    private LoyaltySessionService service;
    private final com.innbucks.loyaltyservice.security.PhoneSessionRevocations accessRevocations =
            mock(com.innbucks.loyaltyservice.security.PhoneSessionRevocations.class);

    /** Everything {@code save()} was handed, in order — the persisted rows. */
    private final List<LoyaltyRefreshToken> saved = new ArrayList<>();

    /** How many times each row id was handed to {@code save()}. */
    private final java.util.Map<UUID, Integer> saveCount = new java.util.HashMap<>();

    @BeforeEach
    void setUp() {
        tokens = mock(LoyaltyRefreshTokenRepository.class);
        issuer = mock(LoyaltySessionIssuer.class);
        users = mock(UserService.class);

        when(issuer.issueForChain(anyString())).thenReturn("access-token");
        when(issuer.ttlSeconds()).thenReturn(43200L);
        when(users.isPhoneRegistered(PHONE)).thenReturn(true);

        saved.clear();
        saveCount.clear();
        when(tokens.save(any(LoyaltyRefreshToken.class))).thenAnswer(inv -> {
            LoyaltyRefreshToken row = inv.getArgument(0);
            saveCount.merge(row.getId(), 1, Integer::sum);
            saved.removeIf(existing -> existing.getId().equals(row.getId()));
            saved.add(row);
            return row;
        });
        when(tokens.findByTokenHash(anyString())).thenAnswer(inv -> {
            String hash = inv.getArgument(0);
            return saved.stream().filter(r -> hash.equals(r.getTokenHash())).findFirst();
        });

        // The repository's guarded statements, with the SQL's semantics over
        // the rows above, so the service's decisions run as they do on Postgres.
        when(tokens.markUsed(any(UUID.class), any(Instant.class))).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            Instant now = inv.getArgument(1);
            return saved.stream().filter(r -> r.getId().equals(id) && r.isLive(now)).peek(r -> r.setUsedAt(now))
                    .toList().size();
        });
        when(tokens.findStateById(any(UUID.class))).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return saved.stream().filter(r -> r.getId().equals(id)).findFirst()
                    .map(r -> (LoyaltyRefreshTokenRepository.RowState) new LoyaltyRefreshTokenRepository.RowState() {
                        public Instant getUsedAt() { return r.getUsedAt(); }
                        public Instant getRevokedAt() { return r.getRevokedAt(); }
                    });
        });
        when(tokens.revokeChain(any(UUID.class), any(Instant.class), anyString())).thenAnswer(inv -> revoke(
                r -> r.getChainId().equals(inv.getArgument(0)), inv.getArgument(1), inv.getArgument(2)));
        when(tokens.revokeAllForPhone(anyString(), any(Instant.class), anyString())).thenAnswer(inv -> revoke(
                r -> r.getPhoneNumber().equals(inv.getArgument(0)), inv.getArgument(1), inv.getArgument(2)));
        when(tokens.existsByOriginJtiHash(anyString())).thenAnswer(inv ->
                saved.stream().anyMatch(r -> inv.getArgument(0).equals(r.getOriginJtiHash())));

        service = new LoyaltySessionService(tokens, issuer, users, mock(LoyaltyMetrics.class), accessRevocations, 90, 600);
    }

    // ---------------------------------------------------------------- start

    @Test
    @DisplayName("start opens a chain and hands back both credentials")
    void startOpensAChain() {
        LoyaltySessionService.Session session = service.start(PHONE, OTP_SCOPE, fresh());

        assertThat(session.phoneNumber()).isEqualTo(PHONE);
        assertThat(session.accessToken()).isEqualTo("access-token");
        assertThat(session.expiresInSeconds()).isEqualTo(43200L);
        assertThat(session.refreshToken()).startsWith("LRT-");
        assertThat(session.refreshExpiresInSeconds()).isEqualTo(Duration.ofDays(90).toSeconds());

        assertThat(saved).hasSize(1);
        LoyaltyRefreshToken row = saved.getFirst();
        assertThat(row.getPhoneNumber()).isEqualTo(PHONE);
        assertThat(row.getOriginScope()).isEqualTo(OTP_SCOPE);
        assertThat(row.getUsedAt()).isNull();
        assertThat(row.getRevokedAt()).isNull();
        assertThat(row.getExpiresAt()).isAfter(Instant.now().plus(Duration.ofDays(89)));
    }

    @Test
    @DisplayName("SECURITY: the token itself is never stored — only its SHA-256")
    void onlyTheHashIsStored() {
        String refreshToken = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();

        LoyaltyRefreshToken row = saved.getFirst();
        assertThat(row.getTokenHash())
                .isNotEqualTo(refreshToken)
                .doesNotContain(refreshToken)
                .hasSize(64)
                .matches("[0-9a-f]{64}");
        assertThat(row.getTokenHash()).isEqualTo(LoyaltySessionService.hash(refreshToken));
    }

    @Test
    @DisplayName("two chains for the same phone are independent")
    void chainsAreIndependent() {
        UUID first = chainOf(service.start(PHONE, OTP_SCOPE, fresh()).refreshToken());
        UUID second = chainOf(service.start(PHONE, OTP_SCOPE, fresh()).refreshToken());

        assertThat(first).isNotEqualTo(second);
    }

    // -------------------------------------------------------------- refresh

    @Test
    @DisplayName("refresh rotates: the presented token is spent and a successor is issued")
    void refreshRotates() {
        String first = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();

        LoyaltySessionService.Session renewed = service.refresh(first);

        assertThat(renewed.refreshToken()).isNotEqualTo(first);
        assertThat(renewed.phoneNumber()).isEqualTo(PHONE);
        assertThat(saved).hasSize(2);

        LoyaltyRefreshToken presented = rowFor(first);
        LoyaltyRefreshToken successor = rowFor(renewed.refreshToken());
        assertThat(presented.getUsedAt()).isNotNull();
        assertThat(successor.getUsedAt()).isNull();
        // Same family: reuse detection revokes a chain, so a rotation that
        // started a new one would leave the retired token's family unreachable.
        assertThat(successor.getChainId()).isEqualTo(presented.getChainId());
    }

    @Test
    @DisplayName("a chain still names the proof channel it came from after rotating")
    void originScopeSurvivesRotation() {
        String first = service.start(PHONE, "loyalty-session", fresh()).refreshToken();
        String second = service.refresh(first).refreshToken();

        assertThat(rowFor(second).getOriginScope()).isEqualTo("loyalty-session");
    }

    @Test
    @DisplayName("SECURITY: reusing a spent token revokes the WHOLE chain, not just that row")
    void reusingASpentTokenRevokesTheWholeChain() {
        String stolen = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        service.refresh(stolen);                       // the real device rotates
        UUID chainId = rowFor(stolen).getChainId();

        // The attacker replays the copy they captured before the rotation.
        assertThatThrownBy(() -> service.refresh(stolen))
                .isInstanceOf(LoyaltyException.class)
                .satisfies(e -> assertThat(((LoyaltyException) e).getStatus())
                        .isEqualTo(HttpStatus.UNAUTHORIZED));

        // The successor the attacker does NOT hold is killed too — that is the
        // point. Nothing distinguishes the two holders, so both are signed out
        // and the customer proves the phone again.
        verify(tokens).revokeChain(eq(chainId), any(Instant.class), eq("reuse_detected"));
    }

    @Test
    @DisplayName("SECURITY: refresh's refusals COMMIT — the revocation must not roll back with the 401")
    void refreshRefusalsDoNotRollBackTheirRevocation() throws NoSuchMethodException {
        // This mocked test cannot see a transaction: verify(revokeChain) above
        // passed while the real UPDATE rolled back with the refusal's exception.
        // The annotation is the fix; TokenRetentionPurgeIT proves it on Postgres.
        Transactional tx = LoyaltySessionService.class.getMethod("refresh", String.class)
                .getAnnotation(Transactional.class);
        assertThat(tx).isNotNull();
        assertThat(tx.noRollbackFor()).contains(LoyaltyException.class);
    }

    @Test
    @DisplayName("an unknown token is refused and writes nothing")
    void unknownTokenIsRefused() {
        assertThatThrownBy(() -> service.refresh("LRT-nothing-like-this"))
                .isInstanceOf(LoyaltyException.class);

        assertThat(saved).isEmpty();
        verify(tokens, never()).revokeChain(any(), any(), anyString());
    }

    @Test
    @DisplayName("a blank or null token is refused without a repository lookup")
    void blankTokenIsRefused() {
        assertThatThrownBy(() -> service.refresh("  ")).isInstanceOf(LoyaltyException.class);
        assertThatThrownBy(() -> service.refresh(null)).isInstanceOf(LoyaltyException.class);

        verify(tokens, never()).findByTokenHash(anyString());
    }

    @Test
    @DisplayName("a revoked token is refused")
    void revokedTokenIsRefused() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        rowFor(token).setRevokedAt(Instant.now());

        assertThatThrownBy(() -> service.refresh(token)).isInstanceOf(LoyaltyException.class);
    }

    @Test
    @DisplayName("an expired token is refused — the bound on an abandoned device")
    void expiredTokenIsRefused() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        rowFor(token).setExpiresAt(Instant.now().minusSeconds(1));

        assertThatThrownBy(() -> service.refresh(token)).isInstanceOf(LoyaltyException.class);
    }

    @Test
    @DisplayName("SECURITY: revoking the phone's registration ends the chain at the next refresh")
    void revokedRegistrationEndsTheChain() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        UUID chainId = rowFor(token).getChainId();
        // The operator revoked the V40 registration — a refresh continues a
        // proof, so it must not outlive the proof being withdrawn.
        when(users.isPhoneRegistered(PHONE)).thenReturn(false);

        assertThatThrownBy(() -> service.refresh(token)).isInstanceOf(LoyaltyException.class);

        verify(tokens).revokeChain(eq(chainId), any(Instant.class), eq("registration_revoked"));
    }

    @Test
    @DisplayName("every refusal answers with the same opaque code")
    void everyRefusalIsOpaque() {
        String revoked = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        rowFor(revoked).setRevokedAt(Instant.now());
        String expired = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        rowFor(expired).setExpiresAt(Instant.now().minusSeconds(1));

        for (String token : List.of(revoked, expired, "LRT-unknown")) {
            assertThatThrownBy(() -> service.refresh(token))
                    .isInstanceOf(LoyaltyException.class)
                    .satisfies(e -> {
                        LoyaltyException le = (LoyaltyException) e;
                        assertThat(le.getCode()).isEqualTo("SESSION_REFRESH_REJECTED");
                        assertThat(le.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    });
        }
    }

    // ------------------------------------------------ FC-83: refresh races

    @Test
    @DisplayName("FC-83: refresh spends the row with the guarded statement under the phone's lock, never a save of it")
    void refreshSpendsWithTheGuardedStatement() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        LoyaltyRefreshToken presented = rowFor(token);

        service.refresh(token);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(tokens);
        order.verify(tokens).lockPhone(PHONE);
        order.verify(tokens).markUsed(eq(presented.getId()), any(Instant.class));
        // Two saves: the chain's first row (when start created it) and the
        // successor. The presented row is never saved again, so nothing it read
        // can be written back.
        assertThat(saveCount).containsEntry(presented.getId(), 1);
        assertThat(saveCount.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(2);
    }

    @Test
    @DisplayName("FC-83: a sign-out committed while the refresh waited for the lock -> 401, no successor")
    void aRevocationWhileWaiting_isHonoured() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        // The refresh read the row live; while it waits for the phone's lock a
        // "sign out everywhere" commits.
        when(tokens.lockPhone(PHONE)).thenAnswer(inv -> {
            revoke(r -> r.getPhoneNumber().equals(PHONE), Instant.now(), "support_sign_out");
            return 1;
        });

        assertThatThrownBy(() -> service.refresh(token))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("SESSION_REFRESH_REJECTED"));

        assertThat(saved).hasSize(1);
        assertThat(rowFor(token).getUsedAt()).isNull();
        // Revoked is not reuse: nothing more is revoked and the reason stays.
        verify(tokens, never()).revokeChain(any(), any(), eq("reuse_detected"));
        assertThat(rowFor(token).getRevokedReason()).isEqualTo("support_sign_out");
    }

    @Test
    @DisplayName("FC-83: a refresh that overlapped another refresh of the same token is a replay and ends the chain")
    void anOverlappingRefresh_isAReplay() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        UUID chainId = chainOf(token);
        // While this refresh waits for the lock, the other one spends the row
        // and commits its successor.
        String[] winner = new String[1];
        boolean[] otherStarted = {false};
        when(tokens.lockPhone(PHONE)).thenAnswer(inv -> {
            if (!otherStarted[0]) {
                otherStarted[0] = true;
                winner[0] = service.refresh(token).refreshToken();
            }
            return 1;
        });

        assertThatThrownBy(() -> service.refresh(token)).isInstanceOf(LoyaltyException.class);

        verify(tokens).revokeChain(eq(chainId), any(Instant.class), eq("reuse_detected"));
        // The winner's successor is revoked with the rest, stamped after it was issued.
        LoyaltyRefreshToken successor = rowFor(winner[0]);
        assertThat(successor.getRevokedAt()).isNotNull();
        assertThat(successor.getRevokedAt()).isAfterOrEqualTo(successor.getIssuedAt());
        assertThatThrownBy(() -> service.refresh(winner[0])).isInstanceOf(LoyaltyException.class);
    }

    @Test
    @DisplayName("FC-83: the access tokens a chain hands out carry the chain marker")
    void chainAccessTokensAreMarked() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        service.refresh(token);

        verify(issuer, org.mockito.Mockito.times(2)).issueForChain(PHONE);
        verify(issuer, never()).issue(anyString());
    }

    // ---------------------------------------------- FC-83: exchange is a proof

    @Test
    @DisplayName("FC-83: one proof opens one chain; the second exchange is refused and writes nothing")
    void oneProofOpensOneChain() {
        PhoneProof proof = fresh();
        service.start(PHONE, OTP_SCOPE, proof);

        assertExchangeRefused(() -> service.start(PHONE, OTP_SCOPE, proof));
        assertThat(saved).hasSize(1);
        assertThat(saved.getFirst().getOriginJtiHash()).isEqualTo(LoyaltySessionService.hash(proof.tokenId()));
    }

    @Test
    @DisplayName("FC-83: a proof older than ten minutes, from a chain, with no jti or from the future opens nothing")
    void staleOrChainProofsAreRefused() {
        Instant now = Instant.now();
        List<PhoneProof> refused = List.of(
                new PhoneProof(UUID.randomUUID().toString(), now.minus(Duration.ofMinutes(11)), false),
                new PhoneProof(UUID.randomUUID().toString(), now, true),
                new PhoneProof(null, now, false),
                new PhoneProof(" ", now, false),
                new PhoneProof(UUID.randomUUID().toString(), null, false),
                new PhoneProof(UUID.randomUUID().toString(), now.plus(Duration.ofMinutes(5)), false));
        for (PhoneProof proof : refused) {
            assertExchangeRefused(() -> service.start(PHONE, OTP_SCOPE, proof));
        }
        assertExchangeRefused(() -> service.start(PHONE, OTP_SCOPE, null));

        assertThat(saved).isEmpty();
        verify(tokens, never()).lockPhone(anyString());
    }

    @Test
    @DisplayName("FC-83: a proof nine minutes old, or a little ahead of this clock, still opens a chain")
    void aRecentProofOpensAChain() {
        Instant now = Instant.now();
        service.start(PHONE, OTP_SCOPE, new PhoneProof("a", now.minus(Duration.ofMinutes(9)), false));
        service.start(PHONE, OTP_SCOPE, new PhoneProof("b", now.plusSeconds(30), false));

        assertThat(saved).hasSize(2);
        verify(tokens, org.mockito.Mockito.times(2)).lockPhone(PHONE);
    }

    private static void assertExchangeRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(LoyaltyException.class, e -> {
            assertThat(e.getCode()).isEqualTo("SESSION_EXCHANGE_REJECTED");
            assertThat(e.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(e.getMessage()).isEqualTo(
                    "This sign-in can no longer start a session. Please verify your phone again.");
        });
    }

    // ------------------------------------------------------------- sign-out

    @Test
    @DisplayName("FC-83: sign-out ends EVERY chain of the phone, not just the presented one")
    void signOutEndsEveryChainOfThePhone() {
        String thisDevice = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        String otherDevice = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        String someoneElse = service.start("+263771111111", OTP_SCOPE, fresh()).refreshToken();

        org.mockito.Mockito.clearInvocations(tokens);
        service.signOut(thisDevice);

        verify(tokens).lockPhone(PHONE);
        verify(tokens).revokeAllForPhone(eq(PHONE), any(Instant.class), eq("signed_out"));
        assertThat(rowFor(thisDevice).getRevokedAt()).isNotNull();
        assertThat(rowFor(otherDevice).getRevokedAt()).isNotNull();
        assertThat(rowFor(someoneElse).getRevokedAt()).isNull();
        assertThatThrownBy(() -> service.refresh(otherDevice)).isInstanceOf(LoyaltyException.class);
        // 2026-12-09: and the phone's live ACCESS tokens, not the other phone's.
        verify(accessRevocations).revokeAfterCommit(PHONE);
        verify(accessRevocations, never()).revokeAfterCommit("+263771111111");
    }

    @Test
    @DisplayName("sign-out with an unknown token succeeds silently — never an existence oracle")
    void signOutIsSilentOnUnknownTokens() {
        service.signOut("LRT-never-issued");
        service.signOut(null);

        verify(tokens, never()).revokeChain(any(), any(), anyString());
        verify(tokens, never()).revokeAllForPhone(anyString(), any(), anyString());
        verify(accessRevocations, never()).revokeAfterCommit(any());
    }

    @Test
    @DisplayName("revokeAllForPhone signs the customer out everywhere, under the phone's lock")
    void revokeAllForPhone() {
        service.start(PHONE, OTP_SCOPE, fresh());
        service.start(PHONE, OTP_SCOPE, fresh());

        assertThat(service.revokeAllForPhone(PHONE, "fraud_hold")).isEqualTo(2);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(tokens);
        order.verify(tokens).lockPhone(PHONE);
        order.verify(tokens).revokeAllForPhone(eq(PHONE), any(Instant.class), eq("fraud_hold"));
        verify(accessRevocations).revokeAfterCommit(PHONE);
    }

    @Test
    @DisplayName("2026-12-09: the support sign-out ends a phone's access tokens even when it has no chain")
    void revokeAllForPhone_withNoChain_stillEndsTheAccessTokens() {
        // An OTP session the app never exchanged has no refresh chain, and its
        // 12-hour access token is the whole session.
        assertThat(service.revokeAllForPhone("+263779999999", "support")).isZero();
        verify(accessRevocations).revokeAfterCommit("+263779999999");
    }

    // --------------------------------------------------------------- helpers

    private LoyaltyRefreshToken rowFor(String token) {
        return saved.stream()
                .filter(r -> LoyaltySessionService.hash(token).equals(r.getTokenHash()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row for the presented token"));
    }

    private UUID chainOf(String token) {
        return rowFor(token).getChainId();
    }

    /** A proof the OTP verify just minted: a new jti, issued now, not from a chain. */
    private static PhoneProof fresh() {
        return new PhoneProof(UUID.randomUUID().toString(), Instant.now(), false);
    }

    private int revoke(java.util.function.Predicate<LoyaltyRefreshToken> which, Instant now, String reason) {
        int n = 0;
        for (LoyaltyRefreshToken r : saved) {
            if (which.test(r) && r.getRevokedAt() == null) {
                r.setRevokedAt(now);
                r.setRevokedReason(reason);
                n++;
            }
        }
        return n;
    }

    /** Guards the fake: {@code findByTokenHash} must return spent rows too, or
     *  reuse detection would silently degrade into "unknown token". */
    @Test
    @DisplayName("the lookup returns a spent row rather than empty")
    void lookupReturnsSpentRows() {
        String token = service.start(PHONE, OTP_SCOPE, fresh()).refreshToken();
        service.refresh(token);

        Optional<LoyaltyRefreshToken> found = tokens.findByTokenHash(LoyaltySessionService.hash(token));
        assertThat(found).isPresent();
        assertThat(found.orElseThrow().getUsedAt()).isNotNull();
    }
}

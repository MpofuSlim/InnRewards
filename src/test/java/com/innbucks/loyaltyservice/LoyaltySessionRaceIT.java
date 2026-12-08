package com.innbucks.loyaltyservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.loyaltyservice.entity.PhoneRegistration;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.PhoneRegistrationRepository;
import com.innbucks.loyaltyservice.security.JwtUtil;
import com.innbucks.loyaltyservice.security.PhoneProof;
import com.innbucks.loyaltyservice.service.LoyaltySessionService;
import com.innbucks.loyaltyservice.testsupport.ControllerSecurityTestBase;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-83 against real Postgres and the real security chain: a sign-out can no
 * longer be outrun, overlapping refreshes no longer fork a chain, and one
 * token can no longer open endless chains.
 *
 * <p>The races are FORCED, not hoped for. A holder transaction takes the
 * phone's advisory lock and a row lock on the presented token before the calls
 * start, every call is let in until Postgres shows it waiting, and only then is
 * the holder committed. On the old code (a whole-row save, no lock) both forced
 * interleavings end with a live successor or two winners; here they cannot.
 */
class LoyaltySessionRaceIT extends ControllerSecurityTestBase {

    @Autowired LoyaltySessionService sessions;
    @Autowired PhoneRegistrationRepository registrations;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper json;

    // ----------------------------------------------------------- refresh races

    @Test
    void twoOverlappingRefreshesOfOneToken_exactlyOneWins_andTheOtherIsAReplayThatEndsTheChain()
            throws Exception {
        String phone = registeredPhone();
        String token = sessions.start(phone, "loyalty-otp", freshProof()).refreshToken();

        List<Object> outcomes = whileHeld(phone, token, 2, List.of(
                () -> sessions.refresh(token),
                () -> sessions.refresh(token)));

        long wins = outcomes.stream().filter(o -> o instanceof LoyaltySessionService.Session).count();
        assertThat(wins).as("exactly one refresh wins").isEqualTo(1);
        assertThat(outcomes).filteredOn(o -> o instanceof LoyaltyException)
                .singleElement()
                .satisfies(e -> assertThat(((LoyaltyException) e).getCode()).isEqualTo("SESSION_REFRESH_REJECTED"));

        // The loser was a replay: the whole chain is revoked, the winner's
        // successor included, so the winner's 200 renews nothing.
        String successor = outcomes.stream().filter(o -> o instanceof LoyaltySessionService.Session)
                .map(o -> ((LoyaltySessionService.Session) o).refreshToken()).findFirst().orElseThrow();
        assertThat(liveRows(phone)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM loyalty_refresh_tokens
                 WHERE phone_number = ? AND revoked_reason = 'reuse_detected'""", Integer.class, phone))
                .isEqualTo(2);
        assertRefused(() -> sessions.refresh(successor));
    }

    @Test
    void aRefreshRacingSignOutEverywhere_leavesNoLiveSuccessor() throws Exception {
        String phone = registeredPhone();
        String token = sessions.start(phone, "loyalty-otp", freshProof()).refreshToken();

        // The refresh starts waiting first, then the revocation: on the old code
        // the refresh's successor fell outside the revocation's snapshot (or its
        // save wrote revoked_at = NULL back) and came out live.
        List<Object> outcomes = whileHeld(phone, token, 2, List.of(
                () -> sessions.refresh(token),
                () -> sessions.revokeAllForPhone(phone, "support_sign_out")));

        assertThat(liveRows(phone)).as("no session of the phone can renew").isZero();
        if (outcomes.getFirst() instanceof LoyaltySessionService.Session s) {
            assertRefused(() -> sessions.refresh(s.refreshToken()));
        } else {
            assertThat(outcomes.getFirst()).isInstanceOf(LoyaltyException.class);
        }
    }

    @Test
    void aRevocationCommittedWhileARefreshWaited_refusesTheRefresh() throws Exception {
        String phone = registeredPhone();
        String token = sessions.start(phone, "loyalty-otp", freshProof()).refreshToken();

        // The holder revokes every chain of the phone inside its own transaction,
        // then commits: the refresh read the row live before it started waiting.
        List<Object> outcomes = whileHeld(phone, token, 1, List.of(() -> sessions.refresh(token)),
                () -> jdbc.update("""
                        UPDATE loyalty_refresh_tokens SET revoked_at = now(), revoked_reason = 'support_sign_out'
                         WHERE phone_number = ? AND revoked_at IS NULL""", phone));

        assertThat(outcomes.getFirst()).isInstanceOf(LoyaltyException.class);
        assertThat(liveRows(phone)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_refresh_tokens WHERE phone_number = ?",
                Integer.class, phone)).as("no successor was written").isEqualTo(1);
    }

    // --------------------------------------------------------------- logout

    @Test
    void logout_endsEveryChainOfThePhone() throws Exception {
        String phone = registeredPhone();
        String thisDevice = sessions.start(phone, "loyalty-otp", freshProof()).refreshToken();
        String otherDevice = sessions.start(phone, "loyalty-otp", freshProof()).refreshToken();

        mockMvc.perform(post("/loyalty/session/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + thisDevice + "\"}"))
                .andExpect(status().isOk());

        refresh(otherDevice).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REFRESH_REJECTED"));
        assertThat(liveRows(phone)).isZero();
    }

    // ------------------------------------------------------------- exchange

    @Test
    void anOtpTokenOpensOneChain_onceOnly_andNothingAChainHandsOutOpensAnother() throws Exception {
        String phone = registeredPhone();
        String otp = otpToken(phone, Instant.now());

        JsonNode first = data(exchange(otp).andExpect(status().isOk()));
        exchange(otp).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXCHANGE_REJECTED"));

        // The exchange's own access token, and a refresh's, are chain tokens.
        exchange(first.get("loyaltyToken").asText()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXCHANGE_REJECTED"));
        JsonNode renewed = data(refresh(first.get("refreshToken").asText()).andExpect(status().isOk()));
        exchange(renewed.get("loyaltyToken").asText()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXCHANGE_REJECTED"));

        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT chain_id) FROM loyalty_refresh_tokens WHERE phone_number = ?",
                Integer.class, phone)).isEqualTo(1);
    }

    @Test
    void anOtpTokenOlderThanTenMinutes_opensNothing() throws Exception {
        String phone = registeredPhone();

        exchange(otpToken(phone, Instant.now().minus(Duration.ofMinutes(11))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXCHANGE_REJECTED"));
        exchange(otpToken(phone, Instant.now().minus(Duration.ofMinutes(9)))).andExpect(status().isOk());
    }

    @Test
    void aRegistrationMintedLoyaltySessionToken_stillOpensAChain() throws Exception {
        // The partner registration's own session token (unmarked) is a proof too.
        String phone = registeredPhone();
        exchange(jwtUtil.generateLoyaltySessionToken(phone, "loyalty-session", 60_000)).andExpect(status().isOk());
    }

    // ----------------------------------------------------------------- helpers

    private interface Call {
        Object run() throws Exception;
    }

    /** {@link #whileHeld(String, String, int, List, Runnable)} with nothing done inside the holder. */
    private List<Object> whileHeld(String phone, String token, int waiters, List<Call> calls) throws Exception {
        return whileHeld(phone, token, waiters, calls, () -> { });
    }

    /**
     * Takes the phone's advisory lock and the token row's lock in a holder
     * transaction, starts each call in turn (each only once Postgres shows the
     * previous one waiting), runs {@code insideHolder} in the holder's
     * transaction, commits it, and returns each call's result or exception.
     */
    private List<Object> whileHeld(String phone, String token, int waiters, List<Call> calls,
                                   Runnable insideHolder) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size() + 1);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('loyalty-session-phone:' || ?, 0))",
                        Integer.class, phone);
                jdbc.queryForList("SELECT id FROM loyalty_refresh_tokens WHERE token_hash = ? FOR UPDATE",
                        LoyaltySessionServiceHashes.of(token));
                held.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                insideHolder.run();
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();

            List<Future<Object>> results = new ArrayList<>();
            int waiting = 0;
            for (Call call : calls) {
                results.add(pool.submit(() -> {
                    try {
                        return call.run();
                    } catch (Exception e) {
                        return e;
                    }
                }));
                waiting++;
                awaitWaiters(Math.min(waiting, waiters));
            }
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> f : results) {
                outcomes.add(f.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** Waits until at least {@code n} sessions of this database are blocked on a lock. */
    private void awaitWaiters(int n) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM pg_stat_activity
                     WHERE datname = current_database() AND wait_event_type = 'Lock'""", Integer.class);
            if (waiting != null && waiting >= n) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("expected " + n + " waiting session(s)");
    }

    private int liveRows(String phone) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM loyalty_refresh_tokens
                 WHERE phone_number = ? AND used_at IS NULL AND revoked_at IS NULL AND expires_at > now()""",
                Integer.class, phone);
        return n == null ? 0 : n;
    }

    private static void assertRefused(Call call) {
        try {
            call.run();
        } catch (LoyaltyException e) {
            assertThat(e.getCode()).isEqualTo("SESSION_REFRESH_REJECTED");
            return;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        throw new AssertionError("expected the refresh to be refused");
    }

    private String registeredPhone() {
        String phone = "+26377" + String.format("%07d", Math.floorMod(System.nanoTime(), 10_000_000L));
        PhoneRegistration r = new PhoneRegistration();
        r.setPhoneNumber(phone);
        r.setRegisteredAt(Instant.now());
        r.setSource(PhoneRegistration.Source.TICKETING_OTP);
        r.setCreatedAt(Instant.now());
        registrations.save(r);
        return phone;
    }

    private static PhoneProof freshProof() {
        return new PhoneProof(UUID.randomUUID().toString(), Instant.now(), false);
    }

    /** What user-service's OTP verify returns as {@code loyaltyToken} (generateScopedPhoneToken). */
    private String otpToken(String phone, Instant issuedAt) {
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(phone)
                .claim("roles", List.of())
                .claim("services", List.of("loyalty-otp"))
                .claim("phoneNumber", phone)
                .issuer(JwtUtil.TOKEN_ISSUER)
                .audience().add(JwtUtil.TOKEN_AUDIENCE).and()
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plus(Duration.ofHours(12))))
                .signWith(Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
    }

    private ResultActions exchange(String bearer) throws Exception {
        return mockMvc.perform(post("/loyalty/session/exchange").header("Authorization", bearer(bearer)));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mockMvc.perform(post("/loyalty/session/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"));
    }

    private JsonNode data(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }

    /** SHA-256 hex, as the service stores a refresh token. */
    private static final class LoyaltySessionServiceHashes {
        static String of(String token) {
            try {
                var md = java.security.MessageDigest.getInstance("SHA-256");
                return java.util.HexFormat.of().formatHex(md.digest(token.getBytes(StandardCharsets.UTF_8)));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}

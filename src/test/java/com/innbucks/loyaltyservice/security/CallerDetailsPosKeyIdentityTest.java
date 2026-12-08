package com.innbucks.loyaltyservice.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code isPosApiKey()} implies {@code currentUserId() != null}.
 *
 * <p>This is not a property anyone reads for its own sake — it is the reason
 * {@code TillReversalGuard.check} may dereference the key id. That method
 * early-returns unless {@link CallerDetails#isPosApiKey()}, then does
 * {@code CallerDetails.currentUserId().equals(orig.getPostedBy())} with no null
 * check of its own. Qodana's first clean run (2026-11-27) flagged exactly that
 * line as a possible {@code NullPointerException}: its data-flow pass cannot
 * carry the guarantee across two separate reads of a thread-local, so it
 * reports the dereference. It is safe only because {@code isPosApiKey()} tests
 * {@code userId != null} itself.
 *
 * <p>That makes the safety of a money-reversal authorization check depend on an
 * invariant held in a DIFFERENT class, enforced by nothing. Weaken
 * {@code isPosApiKey()} — derive POS-ness from the subject prefix alone, say —
 * and the guard starts throwing NPE (a 500) where it should answer 403. These
 * cases fail if that ever happens, so the "not a defect" verdict on that
 * finding cannot quietly stop being true.
 */
class CallerDetailsPosKeyIdentityTest {

    private static final UUID KEY_ID = UUID.randomUUID();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    /** Authenticate with the given subject, userId claim and roles. */
    private static void authenticate(String subject, UUID userId, String... roles) {
        var authorities = List.of(roles).stream().map(SimpleGrantedAuthority::new).toList();
        var auth = new UsernamePasswordAuthenticationToken(subject, null, authorities);
        auth.setDetails(new CallerDetails(null, null, null, userId));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    @DisplayName("a POS key's till token is recognised, and carries a non-null user id")
    void posKeyToken_isRecognised_andHasUserId() {
        authenticate(CallerDetails.POS_KEY_SUBJECT_PREFIX + KEY_ID, KEY_ID, "ROLE_SHOP_USER");

        assertThat(CallerDetails.isPosApiKey()).isTrue();
        // The dereference in TillReversalGuard.check is safe exactly here.
        assertThat(CallerDetails.currentUserId()).isNotNull().isEqualTo(KEY_ID);
    }

    @Test
    @DisplayName("a token with NO userId claim is never a POS API key")
    void noUserIdClaim_isNotAPosApiKey() {
        // A legacy token minted before the userId claim landed. The subject even
        // takes the pos-key shape, so only the null check can refuse it.
        authenticate(CallerDetails.POS_KEY_SUBJECT_PREFIX + KEY_ID, null, "ROLE_SHOP_USER");

        assertThat(CallerDetails.currentUserId()).isNull();
        assertThat(CallerDetails.isPosApiKey()).isFalse();
    }

    @Test
    @DisplayName("whenever the caller is a POS API key, the user id is non-null")
    void posKeyAlwaysImpliesAUserId() {
        // The invariant TillReversalGuard leans on, asserted as the implication
        // itself over the shapes a caller can take.
        record Caller(String subject, UUID userId, String role) {}
        var callers = List.of(
                new Caller(CallerDetails.POS_KEY_SUBJECT_PREFIX + KEY_ID, KEY_ID, "ROLE_SHOP_USER"),
                new Caller(CallerDetails.POS_KEY_SUBJECT_PREFIX + KEY_ID, null, "ROLE_SHOP_USER"),
                new Caller(CallerDetails.POS_KEY_SUBJECT_PREFIX + KEY_ID, KEY_ID, "ROLE_SHOP_ADMIN"),
                new Caller("cashier@example.com", KEY_ID, "ROLE_SHOP_USER"),
                new Caller("cashier@example.com", null, "ROLE_SHOP_USER"),
                new Caller(CallerDetails.POS_KEY_SUBJECT_PREFIX + UUID.randomUUID(), KEY_ID, "ROLE_SHOP_USER"));

        for (Caller c : callers) {
            SecurityContextHolder.clearContext();
            authenticate(c.subject(), c.userId(), c.role());

            if (CallerDetails.isPosApiKey()) {
                assertThat(CallerDetails.currentUserId())
                        .as("isPosApiKey() must imply a non-null userId for %s", c)
                        .isNotNull();
            }
        }
    }

    @Test
    @DisplayName("an unauthenticated caller is not a POS API key")
    void unauthenticated_isNotAPosApiKey() {
        SecurityContextHolder.clearContext();

        assertThat(CallerDetails.isPosApiKey()).isFalse();
        assertThat(CallerDetails.currentUserId()).isNull();
    }
}

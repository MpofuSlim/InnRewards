package com.innbucks.loyaltyservice.security;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class JwtFilter extends OncePerRequestFilter {

    /** MDC key for the customer's home-country routing tag, sourced from
     *  the {@code homeCountry} JWT claim. Distinct from {@code
     *  CountryMdcConfig.MDC_KEY} ("country"), which is the DEPLOYMENT pin. */
    public static final String HOME_COUNTRY_MDC_KEY = "homeCountry";

    private final JwtUtil jwtUtil;

    /** Shared cross-service logout denylist (Redis). Checked after the token
     *  passes signature/claim validation, so a logged-out token is rejected
     *  here fleet-wide instead of lingering until its short TTL expires. */
    private final RevokedTokenDenylist revokedTokenDenylist;

    /** Shared cross-service session-supersession store (Redis). Checked right
     *  after the denylist so a token superseded by a newer login / password
     *  change is rejected immediately instead of living out its TTL. */
    private final TokenVersionStore tokenVersionStore;

    /** Whether a token carrying a shop-staff pin may also wear its loyalty
     *  organization's merchant-admin hat — see {@link #wearsOrganizationHat}. */
    private final ShopPinOrganizationCheck shopPinOrganizationCheck;

    /** "Signed out everywhere" for phone-scoped sessions (2026-12-09): a token
     *  issued before the phone's last sign-out is refused like a revoked one. */
    private final PhoneSessionRevocations phoneSessionRevocations;

    /** This cell's country (INNBUCKS_COUNTRY). Compared against the JWT's
     *  {@code homeCountry} claim to spot wrong-cell requests. Non-final so
     *  Lombok's @RequiredArgsConstructor stays untouched — Spring sets it
     *  via field injection after construction. */
    @Value("${innbucks.country:ZW}")
    private String deploymentCountry;

    /**
     * The {@code services} marker on a token minted by user-service's
     * {@code LoyaltySessionTokenIssuer} — an OTP-proved, phone-scoped customer
     * session. Must stay character-identical to
     * {@code LoyaltySessionTokenIssuer.LOYALTY_OTP_SCOPE}; the two live in
     * different repositories, so nothing but this comment couples them, and a
     * drift presents as every app customer silently losing loyalty access.
     */
    static final String LOYALTY_OTP_SCOPE = "loyalty-otp";

    static final String MERCHANT_ADMIN = "MERCHANT_ADMIN";
    static final String LOYALTY_PRODUCT = "loyalty";
    private static final java.util.Set<String> RUNS_ORGANIZATION = java.util.Set.of("OWNER", "ADMIN");
    private static final java.util.Set<String> SHOP_ROLES = java.util.Set.of("SHOP_ADMIN", "SHOP_USER");

    /**
     * The second accepted marker: a session THIS service minted, after a proof
     * the customer performed themselves (the InnBucks / Veengu registration
     * modes). Read straight from {@link LoyaltySessionIssuer}, so unlike the
     * constant above there is no cross-repo drift to worry about.
     *
     * <p>Two markers rather than one reused value because they record different
     * proofs: an SMS code, versus a session with the customer's own bank. Both
     * mean exactly "phone-scoped, loyalty-only", which is why both grant the
     * same role — but if one channel ever has to be revoked in an incident, the
     * tokens it minted are identifiable.
     */
    static final String LOYALTY_SESSION_SCOPE = LoyaltySessionIssuer.LOYALTY_SESSION_SCOPE;

    private static final List<String> EXCLUDED_PATHS = List.of(
            "/swagger-ui",
            "/v3/api-docs",
            "/error",
            "/h2-console",
            "/actuator",
            "/loyalty/internal",
            // Partner registration (V40) authenticates its caller with a signed
            // assertion or a shared key, never a fleet JWT. Skipped outright so a
            // stale Authorization header left on the partner's HTTP client can't
            // 401 a call whose credential lives elsewhere — the same reasoning as
            // /loyalty/internal above. Nothing under this prefix reads the
            // caller's identity from the security context.
            //
            // WITH the trailing slash: these are prefix matches, and without it
            // the skip also swallowed /loyalty/partnerships (V68), whose bearer
            // then went unread and every call was a 401.
            "/loyalty/partner/",
            // Session renewal (V43). The credential on these two is the refresh
            // token in the BODY, and the access token they exist to replace is
            // normally expired by the time they are called — so an app whose
            // HTTP client attaches the stored bearer to every request would be
            // 401'd out of the very call that would have fixed it, which is the
            // one failure this endpoint must not have. Same reasoning as
            // /loyalty/partner above: nothing under these paths reads the
            // caller's identity from the security context.
            //
            // The exact paths, NOT the /loyalty/session prefix: the sibling
            // /loyalty/session/exchange authenticates with a real bearer and
            // MUST keep running through this filter.
            "/loyalty/session/refresh",
            "/loyalty/session/logout",
            // TEST-ONLY unauthenticated reads (PublicTestController). Skipped
            // outright rather than merely permitted, so a stale/rotated token
            // left in a test client's storage can't 401 an endpoint whose whole
            // point is that it needs no credential. Safe because nothing under
            // this prefix reads the caller's identity — see PublicTestController.
            "/loyalty/public"
    );

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // The decoded path Spring Security matches (FC-81), never the raw URI.
        String path = com.innbucks.loyaltyservice.util.RequestPaths.applicationPath(request);
        return EXCLUDED_PATHS.stream().anyMatch(path::startsWith);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        String authHeader = request.getHeader("Authorization");

        // No Authorization header — let the chain proceed. SecurityConfig decides
        // whether the path requires auth; missing-credential paths get their 401
        // from the entry point, not from us.
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(7);
        try {
            if (!jwtUtil.isTokenValid(token)) {
                // Token is present but bad (expired, tampered signature, malformed).
                // Reject immediately so clients can distinguish "refresh me" from
                // "you forgot to send a token" — instead of slipping through
                // unauthenticated and hitting a downstream 401/403 with the same
                // generic message.
                writeUnauthorized(request, response, "INVALID_TOKEN", "Token is invalid or expired");
                return;
            }

            // Shared cross-service logout denylist. A signature/claim-valid
            // token the user has explicitly logged out is rejected here
            // (fail-open on any Redis trouble — see RevokedTokenDenylist).
            if (revokedTokenDenylist.isRevoked(token)) {
                log.warn("Rejected revoked (logged-out) token path={}",
                        com.innbucks.loyaltyservice.util.RequestPaths.forLog(request.getRequestURI()));
                writeUnauthorized(request, response, "TOKEN_REVOKED", "Token has been revoked");
                return;
            }

            // Cross-service session supersession (OWASP A07 / CWE-613).
            // user-service publishes the user's current token_version to the
            // shared Redis (auth:tokenver:<userUuid>) whenever a newer login /
            // password change supersedes older sessions. Reject a token whose
            // tokenVersion claim is strictly below that value, exactly like a
            // revoked token — otherwise it keeps working here until its short
            // TTL elapses. Fail-open: a legacy token with no userUuid /
            // tokenVersion claim, or a Redis blip (currentVersion == null),
            // passes through unchanged so a store outage never 401s everyone.
            UUID userUuid = jwtUtil.extractUserId(token);
            if (userUuid != null) {
                Long currentVersion = tokenVersionStore.currentVersion(userUuid.toString());
                if (currentVersion != null) {
                    Long tokenVersion = jwtUtil.extractTokenVersion(token);
                    if (tokenVersion != null && tokenVersion < currentVersion) {
                        log.warn("Rejected superseded token (tokenVersion={} < current={}) path={}",
                                tokenVersion, currentVersion,
                                com.innbucks.loyaltyservice.util.RequestPaths.forLog(request.getRequestURI()));
                        writeUnauthorized(request, response, "TOKEN_REVOKED", "Token has been revoked");
                        return;
                    }
                }
            }

            // mustChangePassword gate. user-service mints tokens with this
            // claim for accounts that haven't rotated their temp password
            // yet; every other service rejects those tokens until the
            // rotation happens.
            if (jwtUtil.extractMustChangePassword(token)) {
                writePasswordChangeRequired(response);
                return;
            }

            String email = jwtUtil.extractEmail(token);
            List<String> roles = jwtUtil.extractRoles(token);
            List<String> services = jwtUtil.extractServices(token);
            Integer tier = jwtUtil.extractTier(token);
            Boolean verified = jwtUtil.extractVerified(token);

            // A business acts in loyalty through its ORGANIZATION (user-service
            // V39): the session's orgId, when the caller is that organization's
            // OWNER or ADMIN and it holds the loyalty product. That — and only
            // that — is what makes a caller a MERCHANT_ADMIN here (and, on a
            // token with shop scope, only where that organization owns the
            // pinned merchant: see wearsOrganizationHat below). The role in
            // the token's roles claim is deliberately NOT honoured: it is granted
            // by BOTH the loyalty and the marketplace bundles, so trusting it let
            // a marketplace-only business administer loyalty, and it could not
            // say WHICH business the caller speaks for. Deriving it means an
            // admin colleague added through /organizations works here without a
            // platform role, and a STAFF member or a business without loyalty
            // gets nothing.
            UUID loyaltyOrganizationId = loyaltyOrganizationOf(
                    jwtUtil.extractOrganizationId(token),
                    jwtUtil.extractOrganizationRole(token),
                    jwtUtil.extractProducts(token));

            UUID merchantId = jwtUtil.extractMerchantId(token);
            UUID shopId = jwtUtil.extractShopId(token);
            // One hat per token: a shop-staff pin and another organization's
            // merchant-admin grant never meet. See wearsOrganizationHat.
            if (loyaltyOrganizationId != null
                    && !wearsOrganizationHat(roles, merchantId, shopId, loyaltyOrganizationId)) {
                loyaltyOrganizationId = null;
            }

            List<SimpleGrantedAuthority> authorities = new ArrayList<>();
            for (String role : roles) {
                if (role != null && !role.isBlank() && !MERCHANT_ADMIN.equals(role)) {
                    authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
                }
            }
            if (loyaltyOrganizationId != null) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + MERCHANT_ADMIN));
            }
            for (String service : services) {
                if (service != null && !service.isBlank()) {
                    authorities.add(new SimpleGrantedAuthority("SERVICE_" + service.toUpperCase()));
                }
            }
            if (tier != null) {
                for (int i = 1; i <= tier && i <= 4; i++) {
                    authorities.add(new SimpleGrantedAuthority("TIER_" + i));
                }
            }
            if (Boolean.TRUE.equals(verified)) {
                authorities.add(new SimpleGrantedAuthority("VERIFIED"));
            }

            String phoneNumber = jwtUtil.extractPhoneNumber(token);
            UUID userId = jwtUtil.extractUserId(token);

            // The OTP-proved, phone-scoped customer session (user-service's
            // LoyaltySessionTokenIssuer). The customer app authenticates
            // against InnBucks, not against our fleet, so its customers have no
            // user row and no password to log in with — an OTP is the strongest
            // phone-ownership proof available to us, and this is where that
            // proof becomes a loyalty caller.
            //
            // user-service mints it with NO roles precisely so it is inert in
            // every other service (they all gate on hasRole('CUSTOMER')), and
            // loyalty is the one place that grants a role for it. That
            // asymmetry is the safety property, so the three conditions below
            // are all load-bearing:
            //
            //   roles.isEmpty()   — can only ever GRANT, never elevate. A token
            //                       that already carries roles is untouched, so
            //                       this can never widen a staff caller.
            //                       (Note it is roles, not authorities: the
            //                       services loop above has already added
            //                       SERVICE_LOYALTY-OTP, so authorities is
            //                       never empty here.)
            //   the scope marker  — a purpose-minted token, not any token that
            //                       happens to list "loyalty" among its
            //                       services.
            //   phoneNumber       — every ownership check downstream
            //                       (requireCallerOwns and friends) compares
            //                       the caller's PROVEN phone, which is this
            //                       token's phone once it holds ROLE_CUSTOMER
            //                       alone (CallerDetails.currentProvenPhone).
            //                       Granting the role without one would
            //                       produce a customer who owns nothing and
            //                       matches nothing.
            //
            // EITHER marker qualifies: user-service's OTP-proved session, or a
            // session this service minted after the customer proved the phone
            // with their own InnBucks login. The proofs differ; what the token
            // GRANTS is identical, so widening this to an OR grants nothing new
            // — the same role, on the same three conditions, to a token of the
            // same shape.
            boolean phoneScopedSession =
                    services.contains(LOYALTY_OTP_SCOPE) || services.contains(LOYALTY_SESSION_SCOPE);
            // Whether this token PROVED its phone (2026-12-16): the scoped session
            // below, or a fleet token user-service marked phoneProof (FC-90).
            // Ownership reads it through CallerDetails.currentProvenPhone().
            boolean phoneProven = jwtUtil.extractPhoneProof(token);
            if (roles.isEmpty()
                    && phoneScopedSession
                    && phoneNumber != null && !phoneNumber.isBlank()) {
                // Security hardening batch (2026-12-09): a phone-scoped token
                // issued before its phone was signed out everywhere (logout, the
                // support sign-out) is refused at once, not at its 12-hour
                // expiry. Its iat against the phone's cutoff; Redis unable to
                // answer = allowed (the TTL is the bound), as for tokenVersion.
                if (phoneSessionRevocations.isRevoked(phoneNumber, jwtUtil.extractIssuedAt(token))) {
                    log.warn("Rejected a phone-scoped token issued before its phone was signed out path={}",
                            com.innbucks.loyaltyservice.util.RequestPaths.forLog(request.getRequestURI()));
                    writeUnauthorized(request, response, "TOKEN_REVOKED", "Token has been revoked");
                    return;
                }
                authorities.add(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
                phoneProven = true;
                // What POST /loyalty/session/exchange checks before it opens a
                // chain: how fresh the proof is, that it is used once, and that
                // it was not itself handed out by a chain (FC-83).
                request.setAttribute(PhoneProof.REQUEST_ATTRIBUTE, new PhoneProof(
                        jwtUtil.extractTokenId(token),
                        jwtUtil.extractIssuedAt(token),
                        jwtUtil.extractSessionChain(token)));
            }

            // Permissions (the `perms` claim) — user-service resolves them from
            // the caller's roles at mint time; SUPER_ADMIN's `*` arrives already
            // expanded into concrete codes. Bare authorities, no prefix, and only
            // entries shaped like a permission code: see permissionAuthorities.
            // They only ever ADD a permission — none can equal a ROLE_/SERVICE_/
            // TIER_/VERIFIED authority, so no role or scope check can be
            // satisfied through this claim, and TenantContext's plain-customer
            // test (which looks at ROLE_ authorities only) cannot see them.
            //
            // Never on a phone-scoped session: that token is a customer's proof
            // of their phone, minted with nothing but a scope marker, and the
            // one place a permission cannot legitimately come from.
            if (!phoneScopedSession) {
                authorities.addAll(permissionAuthorities(jwtUtil.extractPermissions(token)));
            }

            var auth = new UsernamePasswordAuthenticationToken(email, null, authorities);
            auth.setDetails(new CallerDetails(merchantId, shopId, phoneNumber, userId, loyaltyOrganizationId,
                    phoneProven));
            SecurityContextHolder.getContext().setAuthentication(auth);
            // For the access log line (CallerSummary): it runs outside the
            // security chain, whose context is gone by the time it writes.
            request.setAttribute(CallerSummary.AUTHENTICATION_ATTRIBUTE, auth);
            // TRACE, not DEBUG: this line carries the subject (email = PII) plus
            // the caller's roles on every authenticated request. Keep it off by
            // default in every environment (prod log level is INFO; even a DEBUG
            // investigation shouldn't spill identity + authz into the logs).
            log.trace("JWT authenticated subject={} roles={} merchantId={} shopId={} path={}",
                    email, roles, merchantId, shopId,
                    com.innbucks.loyaltyservice.util.RequestPaths.forLog(request.getRequestURI()));
        } catch (Exception e) {
            // Defensive: if claim extraction blows up for any reason (corrupt
            // payload, etc.) treat it the same as an invalid token rather than
            // letting the request leak through unauthenticated.
            log.warn("JWT validation error path={} message={}",
                    com.innbucks.loyaltyservice.util.RequestPaths.forLog(request.getRequestURI()), e.getMessage());
            writeUnauthorized(request, response, "INVALID_TOKEN", "Token is invalid or expired");
            return;
        }

        // Push the customer's homeCountry into MDC for the downstream chain.
        // JwtUtil.extractHomeCountry returns null on any failure / missing
        // claim (legacy tokens, staff tokens), so we just skip the put in
        // those cases. Cleared in finally so request-thread recycling doesn't
        // leak it into the next request.
        String homeCountry = jwtUtil.extractHomeCountry(token);
        // Step 7 — wrong-cell defence in depth. A JWT minted by another cell
        // that somehow reached this one (misrouted client, stale base URL) is
        // rejected with 409 wrong_cell so the FE can switch base URL and retry.
        // The homeBaseUrl is left null here — only user-service holds the cell
        // registry; the FE either has the URL cached from /cells/lookup or
        // calls it again. Local-cell JWTs and legacy tokens with no
        // homeCountry claim pass through unchanged.
        if (homeCountry != null && !homeCountry.isBlank()
                && !homeCountry.equalsIgnoreCase(deploymentCountry)) {
            writeWrongCell(response, homeCountry);
            return;
        }

        boolean mdcSet = false;
        if (homeCountry != null && !homeCountry.isBlank()) {
            MDC.put(HOME_COUNTRY_MDC_KEY, homeCountry);
            mdcSet = true;
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            if (mdcSet) {
                MDC.remove(HOME_COUNTRY_MDC_KEY);
            }
        }
    }

    private void writeUnauthorized(HttpServletRequest request, HttpServletResponse response,
                                   String code, String message) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"data\":null}"
        );
    }

    /** 403 with errorCode=password_change_required — matches user-service's
     *  envelope so the FE branches on the same shape regardless of which
     *  service rejected the request. */
    private void writePasswordChangeRequired(HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"code\":\"403 FORBIDDEN\",\"message\":\"Password change required before " +
                "this account can use the rest of the app\",\"data\":{\"errorCode\":\"password_change_required\"}}"
        );
    }

    /** 409 wrong_cell when a JWT's homeCountry claim doesn't match this cell.
     *  Shape matches user-service's GlobalExceptionHandler envelope so the FE
     *  has one branch to handle. homeBaseUrl is null here — only user-service
     *  holds the cell registry; the FE either has it cached from /cells/lookup
     *  or calls it again. */
    private void writeWrongCell(HttpServletResponse response, String homeCountry) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_CONFLICT);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"code\":\"409 CONFLICT\",\"message\":\"Wrong cell \u2014 this request belongs to "
                        + homeCountry + "\",\"data\":{\"errorCode\":\"wrong_cell\",\"homeCountry\":\""
                        + homeCountry + "\",\"homeBaseUrl\":null}}"
        );
    }

    /**
     * The {@code perms} claim as authorities: each entry that matches
     * {@link SupportPermissions#CODE_SHAPE} becomes a bare
     * {@link SimpleGrantedAuthority} carrying the code itself; anything else is
     * dropped silently (counted at DEBUG, never echoed — it is caller-shaped).
     *
     * <p><b>The shape check is load-bearing.</b> Without it a {@code perms}
     * entry {@code "ROLE_SUPER_ADMIN"} would become the very authority
     * {@code hasRole('SUPER_ADMIN')} checks for, and {@code "SERVICE_LOYALTY-OTP"}
     * the scope marker {@code /loyalty/session/exchange} is gated on. A code is
     * lowercase and colon-namespaced; every authority this filter mints from
     * roles, services, tier and verification is uppercase, so the two sets can
     * never meet. {@code *} is dropped too: user-service expands SUPER_ADMIN's
     * wildcard before minting, and a raw one reaching us is not a grant.
     *
     * <p>There is no roles-to-permissions backfill here (that bridge lives only
     * in user-service): a token minted before the claim existed simply holds no
     * permission until its holder signs in again.
     */
    static List<SimpleGrantedAuthority> permissionAuthorities(List<String> perms) {
        if (perms == null || perms.isEmpty()) {
            return List.of();
        }
        java.util.LinkedHashSet<String> accepted = new java.util.LinkedHashSet<>();
        int dropped = 0;
        for (String code : perms) {
            if (code != null && SupportPermissions.CODE_SHAPE.matcher(code).matches()) {
                accepted.add(code);
            } else {
                dropped++;
            }
        }
        if (dropped > 0) {
            log.debug("Dropped {} perms claim entr{} not shaped like a permission code",
                    dropped, dropped == 1 ? "y" : "ies");
        }
        return accepted.stream().map(SimpleGrantedAuthority::new).toList();
    }

    /**
     * The organization a caller may act for in loyalty: {@code orgId} when they
     * are its OWNER or ADMIN and it holds the loyalty product, else null. Every
     * part is required — a STAFF member, a business without loyalty, or a
     * session that has not chosen an organization gets nothing.
     */
    static UUID loyaltyOrganizationOf(UUID orgId, String orgRole, List<String> products) {
        if (orgId == null || orgRole == null || products == null) return null;
        if (!RUNS_ORGANIZATION.contains(orgRole)) return null;
        return products.contains(LOYALTY_PRODUCT) ? orgId : null;
    }

    /**
     * Whether a token that has a loyalty organization may wear its merchant-admin
     * hat. A token with no shop scope always may. One with shop scope — a shop
     * role, a {@code merchantId} or a {@code shopId} claim — may only when that
     * organization owns the pinned merchant: the employer promoted its own shop
     * staff. Otherwise it is shop staff here and nothing more.
     *
     * <p>Why: user-service mints the shop claims for any holder of a shop role,
     * next to whatever organization the session acts for, and
     * {@link MerchantAuthz} honours the pin before the organization, for any
     * role. So a cashier whom any loyalty business added as OWNER/ADMIN was a
     * merchant admin pinned to their EMPLOYER — and refused on the business
     * that actually granted it. Any part of the shop scope counts, not just
     * the pin, so a token shaped differently can't slip between the two.
     */
    private boolean wearsOrganizationHat(List<String> roles, UUID merchantId, UUID shopId,
                                         UUID loyaltyOrganizationId) {
        boolean shopScoped = merchantId != null || shopId != null
                || roles.stream().anyMatch(r -> r != null && SHOP_ROLES.contains(r));
        return !shopScoped || shopPinOrganizationCheck.organizationOwnsPin(loyaltyOrganizationId, merchantId);
    }
}

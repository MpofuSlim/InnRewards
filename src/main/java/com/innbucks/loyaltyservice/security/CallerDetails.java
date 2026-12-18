package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.exception.LoyaltyException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

/**
 * Extra claims pulled from the authenticated JWT. Attached to the request's
 * Authentication as {@code details} by {@link JwtFilter}.
 *
 * <p>{@code merchantId} is set for principals whose JWT carries the claim —
 * SHOP_ADMIN and SHOP_USER only. A merchant admin's token carries none (their
 * scope is {@code organizationId}); they supply the merchant in the request
 * body, and write endpoints use {@link #resolveMerchantId(UUID)} to pick the
 * right source.
 *
 * <p>{@code shopId} is set only for SHOP_ADMIN and SHOP_USER (cashiers and
 * outlet supervisors). It identifies the specific outlet the principal works
 * at, which lets shop-staff endpoints scope results to that outlet without
 * exposing other outlets of the same merchant chain.
 *
 * <p>{@code phoneClaim} is the token's {@code phoneNumber} claim, AS SENT, on
 * whatever token carries one. <b>It is not proof the caller holds that
 * phone</b> (FC-77): user-service puts a phone on staff and business accounts
 * that nobody proved. A SHOP_ADMIN or MERCHANT_ADMIN types it when creating
 * shop staff, {@code /auth/register} takes it as typed, and a gate scanner's
 * session carries one too. So it is read through two accessors, never directly:
 * <ul>
 *   <li>{@link #currentProvenPhone()} — the phone the caller is PROVEN to hold,
 *       or {@code null}. Every ownership decision ("is this wallet, voucher, QR
 *       or {@code /me} list the caller's own?") uses this one.</li>
 *   <li>{@link #currentUnprovenPhoneClaim()} — the raw claim, for the few places
 *       where an unproven phone can only make a check REFUSE more (the
 *       SELF_EARN, STAFF_RECIPIENT and SELF_CONFIRM guards) or is merely
 *       recorded (the issuer columns). {@code UnprovenPhoneClaimInventoryTest}
 *       lists them and fails on a new one.</li>
 * </ul>
 *
 * <p>{@code userId} is the caller's stable cross-service UUID (JWT {@code
 * userId} claim). It's the primary key for tenant membership — {@code
 * TenantContext} admits a caller when this UUID matches a {@code tenant_members}
 * row, falling back to the email (principal name) for legacy rows. Null on
 * tokens minted before the claim landed.
 *
 * <p>{@code organizationId} is the business the caller may act for IN LOYALTY:
 * the session's {@code orgId}, set by {@link JwtFilter} only when the caller is
 * that organization's OWNER or ADMIN and it holds the {@code loyalty} product.
 * It is the ownership key for merchants ({@code merchants.organization_id}) and
 * one way into a tenant. Null for everyone else — including a STAFF member, and
 * a business whose organization has no loyalty product.
 *
 * <p><b>It is set beside a shop-staff {@code merchantId}/{@code shopId} only when
 * that organization owns the pinned merchant</b> (the employer promoted its own
 * shop staff; {@link ShopPinOrganizationCheck}). A cashier that some OTHER
 * business made its OWNER/ADMIN is shop staff here and nothing more — otherwise
 * {@link MerchantAuthz}, which honours the pin first, would spend that business's
 * merchant-admin grant on the cashier's employer.
 */
public record CallerDetails(UUID merchantId, UUID shopId, String phoneClaim, UUID userId,
                            UUID organizationId, boolean phoneProven) {

    /**
     * For TESTS: a caller whose phone counts as proven. Main code builds the
     * canonical form and says whether the token proved its phone
     * ({@code CallerDetailsConstructionTest} fails the build otherwise).
     */
    public CallerDetails(UUID merchantId, UUID shopId, String phoneClaim, UUID userId,
                         UUID organizationId) {
        this(merchantId, shopId, phoneClaim, userId, organizationId, true);
    }

    /** For TESTS: a caller with no loyalty organization whose phone counts as proven. */
    public CallerDetails(UUID merchantId, UUID shopId, String phoneClaim, UUID userId) {
        this(merchantId, shopId, phoneClaim, userId, null, true);
    }

    /**
     * The phone claim masked to its last four digits ({@code ****4567}), for a
     * log line ONLY (the access log names a caller with no {@code userUuid} by
     * it, 2026-12-18), or {@code null} without one. Masked, so it is neither a
     * decision nor a stamp: never compare it with anything.
     */
    public String maskedPhoneForLog() {
        return phoneClaim == null || phoneClaim.isBlank()
                ? null : com.innbucks.loyaltyservice.util.MsisdnMasking.mask(phoneClaim.strip());
    }

    /**
     * The organization the caller may act for in loyalty, or {@code null}. See
     * the class doc: only an OWNER or ADMIN of an organization with the loyalty
     * product ever has one.
     */
    public static UUID currentOrganizationId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return null;
        Object details = auth.getDetails();
        if (details instanceof CallerDetails cd) return cd.organizationId();
        return null;
    }

    public static UUID currentMerchantId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return null;
        Object details = auth.getDetails();
        if (details instanceof CallerDetails cd) return cd.merchantId();
        return null;
    }

    /** JWT shopId claim, or {@code null} when the token doesn't carry one. */
    public static UUID currentShopId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return null;
        Object details = auth.getDetails();
        if (details instanceof CallerDetails cd) return cd.shopId();
        return null;
    }

    /**
     * The phone the caller is PROVEN to hold, or {@code null}. <b>The accessor
     * for every ownership check</b> — whose wallet, voucher, QR or {@code /me}
     * list this is (FC-77).
     *
     * <p>Only a plain customer's token proves its phone: role set exactly
     * {@code {CUSTOMER}} ({@link #isPlainCustomer()}, the same rule
     * {@code TenantContext} uses). That covers every way a customer reaches
     * loyalty:
     * <ul>
     *   <li>user-service's phone-proof sessions (the super app's
     *       {@code /auth/exchange}, the OTP login), which it mints with the
     *       roles narrowed to {@code [CUSTOMER]};</li>
     *   <li>a customer account's own sign-in — user-service creates a CUSTOMER
     *       only after an OTP, an exchange assertion or an SMS code proved the
     *       number;</li>
     *   <li>the {@code loyalty-otp} / {@code loyalty-session} scoped tokens,
     *       which {@link JwtFilter} turns into {@code ROLE_CUSTOMER} and
     *       nothing else.</li>
     * </ul>
     * Everyone else gets {@code null}: shop staff and merchant admins (a
     * supervisor types a cashier's phone; {@code /auth/register} takes it as
     * typed), a GATE_SCANNER session (scan only), and a token mixing CUSTOMER
     * with any other role. A {@code null} matches nothing, so the caller is
     * treated as owning no phone; staff keep whatever their ROLE allows.
     *
     * <p>Role-set equality, not a deny-list, so a role invented later fails
     * closed.
     *
     * <p><b>And the token must say a phone proved it (2026-12-16, the bot-abuse
     * review):</b> {@link #phoneProven()}, which {@link JwtFilter} sets for a
     * {@code loyalty-otp} / {@code loyalty-session} scoped session and for a fleet
     * token carrying user-service's {@code phoneProof: true} (FC-90: the Super
     * app's {@code /auth/exchange}, kept across refreshes). The role set alone was
     * the only signal until user-service added that claim, and it let through
     * every {@code [CUSTOMER]} token minted WITHOUT a phone proof: a password
     * sign-in after an email reset, an account an admin set to {@code [CUSTOMER]},
     * a business account whose business role a suspension withheld. Each names a
     * phone that was only ever typed.
     */
    public static String currentProvenPhone() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!isPlainCustomer(auth)) return null;
        if (!(auth.getDetails() instanceof CallerDetails cd) || !cd.phoneProven()) return null;
        String phone = cd.phoneClaim();
        return phone == null || phone.isBlank() ? null : phone;
    }

    /**
     * The token's {@code phoneNumber} claim as sent, PROVEN OR NOT, or
     * {@code null}. <b>Never use it to decide that something is the caller's
     * own</b> — that is {@link #currentProvenPhone()}.
     *
     * <p>Allowed only where an unproven phone can do no harm: a guard that
     * REFUSES when the caller's phone matches (SELF_EARN, STAFF_RECIPIENT,
     * SELF_CONFIRM: a staff member's typed phone is still the phone they would
     * credit themselves on), and stamping who issued or confirmed something.
     * {@code UnprovenPhoneClaimInventoryTest} lists every such site.
     */
    public static String currentUnprovenPhoneClaim() {
        return phoneClaimOf(SecurityContextHolder.getContext().getAuthentication());
    }

    private static String phoneClaimOf(Authentication auth) {
        if (auth == null) return null;
        Object details = auth.getDetails();
        if (details instanceof CallerDetails cd) return cd.phoneClaim();
        return null;
    }

    /** The authenticated principal's email (the JWT subject / login name), or
     *  {@code null} when there is no authentication on the context. Used to
     *  stamp a human-readable issuer identity on issued vouchers. */
    public static String currentEmail() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : null;
    }

    /** JWT userId claim (caller's stable cross-service UUID), or {@code null}
     *  when the token doesn't carry one (legacy tokens). */
    public static UUID currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return null;
        Object details = auth.getDetails();
        if (details instanceof CallerDetails cd) return cd.userId();
        return null;
    }

    /**
     * The subject user-service gives a POS API key's till token (ticketing V51):
     * {@code "pos-key:" + key id}, with the key id also in the {@code userUuid}
     * claim.
     */
    public static final String POS_KEY_SUBJECT_PREFIX = "pos-key:";

    /**
     * True when the caller is a POS API key's till token rather than a person.
     *
     * <p>Three things must agree: the subject is {@code pos-key:<id>}, the
     * {@code userUuid} claim is that same id, and the caller is a SHOP_USER (the
     * only role a key's token carries). A person's subject is an email address or
     * a phone number, neither of which can take that shape, and only user-service
     * holds the key that signs fleet tokens.
     */
    public static boolean isPosApiKey() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        UUID userId = currentUserId();
        return auth != null && userId != null
                && (POS_KEY_SUBJECT_PREFIX + userId).equals(auth.getName())
                && hasAnyRole("ROLE_SHOP_USER");
    }

    /** True iff the current authentication carries any of the given authorities
     *  (e.g. {@code "ROLE_SUPER_ADMIN"}). Null-safe: returns {@code false} when
     *  unauthenticated. Centralises role checks so callers never touch the
     *  {@link Authentication} (or its nullable {@code getAuthority()}) directly. */
    public static boolean hasAnyRole(String... roles) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return false;
        java.util.Set<String> wanted = java.util.Set.of(roles);
        return auth.getAuthorities().stream()
                .anyMatch(a -> wanted.contains(a.getAuthority()));
    }

    /**
     * True when the current caller's ROLE authorities are exactly
     * {@code {ROLE_CUSTOMER}} — an ordinary customer acting for themselves, with
     * no staff or admin hat. False when unauthenticated.
     *
     * <p>Only {@code ROLE_*} authorities are compared: {@code JwtFilter} also
     * grants {@code SERVICE_*}, {@code TIER_*}, {@code VERIFIED} and bare
     * permission codes, which describe the token, not a role. Equality rather
     * than a deny-list of known staff roles, so a role invented later fails
     * closed (is treated as staff) instead of inheriting customer treatment.
     */
    public static boolean isPlainCustomer() {
        return isPlainCustomer(SecurityContextHolder.getContext().getAuthentication());
    }

    /**
     * What kind of token is writing a transaction row, for
     * {@code loyalty_transactions.posted_by_staff} (V74, FC-78): {@code null}
     * with no caller (the service-to-service paths and jobs carry no token),
     * {@code false} for a plain customer ({@link #isPlainCustomer()}) and for a
     * token that holds no role at all, {@code true} for any other token: a POS
     * key, a cashier, a shop or merchant admin, InnBucks staff, and a token that
     * mixes CUSTOMER with another role.
     *
     * <p>Read from the verified token only, never from a request, so a customer
     * cannot set it. It is consulted only on a burn (REDEMPTION) row, and the
     * burn refuses a caller that is not a plain customer unless it administers
     * or works for that merchant ({@code MerchantAuthz.requireCallerAdministersMerchant}),
     * so {@code true} on a merchant's burn means one of that merchant's own
     * tills, staff or InnBucks wrote it.
     */
    public static Boolean currentPosterIsStaff() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()
                || auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken) {
            return null;
        }
        if (isPlainCustomer(auth)) {
            return false;
        }
        return auth.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .anyMatch(a -> a != null && a.startsWith("ROLE_"));
    }

    /** {@link #isPlainCustomer()} for an explicit authentication. */
    public static boolean isPlainCustomer(Authentication auth) {
        if (auth == null) return false;
        java.util.Set<String> roles = auth.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .filter(a -> a != null && a.startsWith("ROLE_"))
                .collect(java.util.stream.Collectors.toSet());
        return roles.equals(java.util.Set.of("ROLE_CUSTOMER"));
    }

    /**
     * Returns the JWT merchantId claim if present, otherwise the supplied body value.
     * Throws BAD_REQUEST if neither is set. Used by write endpoints that need a
     * merchant scope and accept callers from both classes:
     * <ul>
     *   <li>SHOP_ADMIN — claim is set in the JWT, {@code bodyMerchantId} is ignored.</li>
     *   <li>MERCHANT_ADMIN — no claim, must supply the value in the request body.</li>
     * </ul>
     */
    public static UUID resolveMerchantId(UUID bodyMerchantId) {
        UUID merged = merchantIdOrBody(bodyMerchantId);
        if (merged == null) {
            throw LoyaltyException.badRequest("MERCHANT_REQUIRED",
                    "merchantId must be supplied in the request body when the caller's JWT carries no merchant scope");
        }
        return merged;
    }

    /**
     * Same merging logic as {@link #resolveMerchantId(UUID)} but returns {@code null}
     * when neither source supplies a value, instead of throwing. Used by endpoints
     * where a null merchantId is meaningful — rule/campaign/voucher-template creation
     * treats it as "tenant-wide".
     */
    public static UUID merchantIdOrBody(UUID bodyMerchantId) {
        UUID fromJwt = currentMerchantId();
        return fromJwt != null ? fromJwt : bodyMerchantId;
    }
}

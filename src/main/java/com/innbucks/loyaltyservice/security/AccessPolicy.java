package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.exception.LoyaltyException;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * <b>Every per-resource authorization rule of this service, in one place</b>
 * (2026-12-09). "May this caller act on, or read, THIS merchant, shop, wallet,
 * voucher, order, phone?" is answered here and nowhere else.
 *
 * <p>Why it exists: every hole the 2026-12-08 review found (FC-77 phone trust,
 * FC-79 codes, FC-80 invoices, FC-82 purchases, FC-84 brand vouchers, FC-96
 * viewed marks and shops) was one endpoint forgetting an ownership check, or
 * making it differently from its neighbours. The rules lived in
 * {@link MerchantAuthz}, {@code UserService.requireCallerOwns*},
 * {@code VoucherService}'s private checks, {@link VoucherCodeVisibility},
 * {@link PartnerVoucherCodes}, {@link ReportsPermissions},
 * {@link FeesPermissions}, {@code ShopService}, {@code RuleAdminService},
 * {@code VoucherPurchaseService} and controller helpers. Those helpers now
 * delegate here, unchanged in signature, codes, statuses and messages: this
 * class was a move, not a rule change.
 *
 * <p><b>What lives where:</b>
 * <ul>
 *   <li>Who the caller IS (roles, claims, the proven phone) is
 *       {@link CallerDetails}: facts read off the verified token.</li>
 *   <li>What the caller may DO to a resource is here. Loading the resource
 *       (and the tenant-scoped 404) stays with whoever loads it
 *       ({@link MerchantAuthz}, the services); the rule they then apply is one
 *       of these methods.</li>
 *   <li>The role gate of an endpoint is its {@code @PreAuthorize}; tenant
 *       membership is {@link TenantContext}. Neither answers a per-resource
 *       question, so neither counts as one.</li>
 * </ul>
 *
 * <p><b>The rule for a new endpoint:</b> its handler reaches a
 * {@link Decision} method of this class (directly, or through a helper that
 * delegates here), or it carries {@link NoResourceCheck} with the reason it
 * has no per-resource decision. {@code AuthorizationPolicyEnforcementTest}
 * reads the bytecode call graph and fails the build otherwise.
 *
 * <p>Every public method carries exactly one of two markers:
 * <ul>
 *   <li>{@link Decision}: an access question (may act, may read, whose is
 *       it). Reaching one is what the enforcement test asks of a handler.</li>
 *   <li>{@link Redaction}: what of a resource the caller already reached is
 *       shown (voucher codes, fee authors). A mapper applies these to every
 *       response, so they never count as an access check, and they must never
 *       call a {@link Decision} (the enforcement test checks that too, or every
 *       mapper would make every handler look checked).</li>
 * </ul>
 */
public final class AccessPolicy {

    private AccessPolicy() {
    }

    /** An access decision: the enforcement test's gate. */
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Decision {
    }

    /** What of an already-reached resource is shown; never an access check. */
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Redaction {
    }

    private static final String SUPER_ADMIN = "ROLE_SUPER_ADMIN";

    /**
     * Roles that oversee a whole tenant and act on any merchant of it: shop
     * writes, merchant-scoped rule and campaign writes, partnership merchants.
     * {@link #requireActsOnMerchant} exempts only SUPER_ADMIN, so applying it
     * there would 403 a TENANT_ADMIN managing its own tenant. Nothing in the
     * fleet mints TENANT_ADMIN or PLATFORM_ADMIN today.
     */
    private static final String[] TENANT_LEVEL_ROLES =
            {"ROLE_SUPER_ADMIN", "ROLE_PLATFORM_ADMIN", "ROLE_TENANT_ADMIN"};

    /** Roles that read every merchant of the tenant. Same members, its own list
     *  because {@link #TENANT_LEVEL_ROLES} is about writes (shops, rules). */
    private static final String[] READS_EVERY_MERCHANT_ROLES =
            {"ROLE_SUPER_ADMIN", "ROLE_TENANT_ADMIN", "ROLE_PLATFORM_ADMIN"};

    /**
     * Who may write the tenant STANDARD (the global rule and global campaigns):
     * the tenant-level roles plus MERCHANT_ADMIN. Owner decision (2026-10-08):
     * the tenant is the BRAND, and its merchant admin runs every merchant under
     * it, so it sets the brand's standard. Which tenant is still bounded by
     * {@link TenantContext}. A SHOP_ADMIN is not the tenant and stays refused.
     */
    private static final String[] TENANT_STANDARD_WRITERS =
            {"ROLE_SUPER_ADMIN", "ROLE_PLATFORM_ADMIN", "ROLE_TENANT_ADMIN", "ROLE_MERCHANT_ADMIN"};

    /** Roles that may burn a customer's points on their behalf at a till. */
    private static final String[] REDEEM_ON_BEHALF_ROLES =
            {"ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER"};

    /** Roles that redeem a voucher as staff, for the customer standing there. */
    private static final String[] VOUCHER_REDEEM_STAFF_ROLES = REDEEM_ON_BEHALF_ROLES;

    // =====================================================================
    // Merchants and shops
    // =====================================================================

    /**
     * May the caller ACT on (write to, or use) this already-loaded merchant?
     * SUPER_ADMIN any; shop staff only the merchant pinned in their token; a
     * merchant admin the merchants its organization owns. A merchant no
     * organization owns is SUPER_ADMIN's alone. Throws 403
     * {@code NOT_MERCHANT_OWNER} otherwise.
     */
    @Decision
    public static void requireActsOnMerchant(Merchant merchant) {
        if (CallerDetails.hasAnyRole(SUPER_ADMIN)) {
            return;
        }
        // SHOP_ADMIN / SHOP_USER are pinned to the single merchant in their token.
        UUID scopedMerchant = CallerDetails.currentMerchantId();
        if (scopedMerchant != null) {
            if (scopedMerchant.equals(merchant.getId())) {
                return;
            }
            throw notMerchantOwner();
        }
        // MERCHANT_ADMIN: ownership is the organization. Both sides must be
        // present: a null on either is a refusal, never a match.
        UUID callerOrganization = CallerDetails.currentOrganizationId();
        if (callerOrganization != null && callerOrganization.equals(merchant.getOrganizationId())) {
            return;
        }
        throw notMerchantOwner();
    }

    /**
     * Which organization a new merchant is onboarded under (V51): SUPER_ADMIN
     * names any (or none: an unowned merchant); anyone else its OWN, 403
     * {@code ORGANIZATION_SCOPE_MISSING} when acting for none, and 403
     * {@code ORGANIZATION_NOT_PERMITTED} for naming another, refused rather
     * than ignored.
     */
    @Decision
    public static UUID organizationForNewMerchant(UUID requested) {
        if (CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN")) {
            return requested;
        }
        UUID callerOrganization = CallerDetails.currentOrganizationId();
        if (callerOrganization == null) {
            throw LoyaltyException.forbidden("ORGANIZATION_SCOPE_MISSING",
                    "Your session isn't acting for a business with loyalty. "
                            + "Choose your organization and try again.");
        }
        if (requested != null && !requested.equals(callerOrganization)) {
            throw LoyaltyException.forbidden("ORGANIZATION_NOT_PERMITTED",
                    "Only a platform admin can onboard a merchant for another business. "
                            + "Omit organizationId to onboard it for your own.");
        }
        return callerOrganization;
    }

    /**
     * The shop half of {@link #requireActsOnMerchant}, for an already-loaded
     * shop: {@code true} = admitted outright (SUPER_ADMIN, or the shop pinned
     * in the token); {@code false} = no shop pin, the shop's MERCHANT decides
     * (the caller then runs {@link #requireActsOnMerchant} on it). A token
     * pinned to another shop is 403 {@code NOT_SHOP_MEMBER}.
     */
    @Decision
    public static boolean shopPinAdmits(Shop shop) {
        if (CallerDetails.hasAnyRole(SUPER_ADMIN)) {
            return true;
        }
        UUID scopedShop = CallerDetails.currentShopId();
        if (scopedShop != null) {
            if (scopedShop.equals(shop.getId())) {
                return true;
            }
            throw notShopMember();
        }
        return false;
    }

    /**
     * True when the caller READS every merchant of the tenant: SUPER_ADMIN,
     * TENANT_ADMIN, PLATFORM_ADMIN, and read-only platform access
     * ({@link ReportsPermissions#READ}) on a GET or HEAD.
     */
    @Decision
    public static boolean readsEveryMerchant() {
        return CallerDetails.hasAnyRole(READS_EVERY_MERCHANT_ROLES)
                || ReportsPermissions.readsOnThisRequest();
    }

    /**
     * The read-twin widening of a single-merchant or single-shop read: read-only
     * platform access on a GET or HEAD reads any merchant or shop of the
     * tenant. Everyone else gets the act-on check. Never widens a write.
     */
    @Decision
    public static boolean readsAnyMerchantOnThisRequest() {
        return ReportsPermissions.readsOnThisRequest();
    }

    /**
     * May the caller READ this merchant's figures? Non-throwing, for filtering
     * tenant-wide lists: every merchant for {@link #readsEveryMerchant()}; the
     * pinned merchant for shop staff; the organization's merchants for a
     * merchant admin.
     */
    @Decision
    public static boolean mayReadMerchant(Merchant m) {
        if (readsEveryMerchant()) {
            return true;
        }
        UUID scopedMerchant = CallerDetails.currentMerchantId();
        if (scopedMerchant != null) {
            return scopedMerchant.equals(m.getId());
        }
        UUID callerOrganization = CallerDetails.currentOrganizationId();
        return callerOrganization != null && callerOrganization.equals(m.getOrganizationId());
    }

    /**
     * True when the caller acts on ANY merchant (and shop) of the tenant, its
     * existence and tenant checked and nothing more: SUPER_ADMIN, PLATFORM_ADMIN,
     * TENANT_ADMIN. Applies to shop writes, merchant-scoped rule and campaign
     * writes, and the merchants a tenant puts into a partnership. Everywhere
     * else {@link #requireActsOnMerchant} applies (SUPER_ADMIN only).
     */
    @Decision
    public static boolean actsOnEveryMerchantOfTheTenant() {
        return CallerDetails.hasAnyRole(TENANT_LEVEL_ROLES);
    }

    /**
     * May the caller create or change the tenant's own STANDARD (a tenant-wide
     * rule or campaign, no merchant)? Tenant-level roles and MERCHANT_ADMIN;
     * never a SHOP_ADMIN.
     */
    @Decision
    public static boolean writesTenantStandard() {
        return CallerDetails.hasAnyRole(TENANT_STANDARD_WRITERS);
    }

    /** The shop the caller's token pins it to for shop reads, or null.
     *  SUPER_ADMIN is never pinned. */
    @Decision
    public static UUID shopPin() {
        return CallerDetails.hasAnyRole(SUPER_ADMIN) ? null : CallerDetails.currentShopId();
    }

    /** The merchant the caller's token pins it to for shop reads, or null.
     *  SUPER_ADMIN is never pinned. */
    @Decision
    public static UUID merchantPin() {
        return CallerDetails.hasAnyRole(SUPER_ADMIN) ? null : CallerDetails.currentMerchantId();
    }

    /**
     * May the caller NAME a shop it is not pinned to on a shop-feed read
     * ({@code GET /transactions/my-shop?shopId=})? SUPER_ADMIN, and read-only
     * platform access on a GET. The named shop is then checked with the
     * shop read twin.
     */
    @Decision
    public static boolean namesAnyShop() {
        return CallerDetails.hasAnyRole(SUPER_ADMIN) || ReportsPermissions.readsOnThisRequest();
    }

    /**
     * Must a points burn be pinned to a merchant the caller acts on? Everyone
     * but a plain customer, who burns only their own points (the wallet check
     * comes first) at any merchant.
     */
    @Decision
    public static boolean burnIsMerchantPinned() {
        return !CallerDetails.isPlainCustomer();
    }

    // =====================================================================
    // Phones, wallets and the caller's own things
    // =====================================================================

    /**
     * The phone whose wallets, vouchers and QR codes the caller OWNS, or
     * {@code null}: only a plain customer's token proves a phone (FC-77).
     */
    @Decision
    public static String ownedPhone() {
        return CallerDetails.currentProvenPhone();
    }

    /** True when {@code phone} is exactly the caller's proven phone (FC-77). */
    @Decision
    public static boolean ownsPhone(String phone) {
        String proven = CallerDetails.currentProvenPhone();
        return proven != null && proven.equals(phone);
    }

    /**
     * Strict owner check: the caller acts on its OWN loyalty account. No admin
     * bypass (points transfer, transfer-QR issue, QR consume). 403
     * {@code NOT_WALLET_OWNER} otherwise.
     */
    @Decision
    public static void requireOwnsWallet(LoyaltyUser target) {
        String callerPhone = CallerDetails.currentProvenPhone();
        if (callerPhone == null || !callerPhone.equals(target.getPhoneNumber())) {
            throw notWalletOwner();
        }
    }

    /**
     * The owner, or SUPER_ADMIN / MERCHANT_ADMIN / SHOP_ADMIN acting on the
     * customer's behalf ({@code GET /users/{id}/transactions}). 403
     * {@code NOT_WALLET_OWNER} otherwise.
     */
    @Decision
    public static void requireOwnsWalletOrIsAdmin(LoyaltyUser target) {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder
                        .getContext().getAuthentication();
        if (auth != null) {
            for (var ga : auth.getAuthorities()) {
                String role = ga.getAuthority();
                if ("ROLE_SUPER_ADMIN".equals(role)
                        || "ROLE_MERCHANT_ADMIN".equals(role)
                        || "ROLE_SHOP_ADMIN".equals(role)) {
                    return; // admin acting on behalf is allowed
                }
            }
        }
        String callerPhone = CallerDetails.currentProvenPhone();
        if (callerPhone == null || !callerPhone.equals(target.getPhoneNumber())) {
            throw notWalletOwner();
        }
    }

    /**
     * Who may burn the points of the wallet on {@code e164Phone}: its owner, or
     * staff (SUPER_ADMIN, MERCHANT_ADMIN, SHOP_ADMIN, SHOP_USER) serving the
     * customer, who are then merchant-pinned by {@link #burnIsMerchantPinned}.
     * 403 {@code NOT_WALLET_OWNER} otherwise.
     */
    @Decision
    public static void requireMayRedeemForPhone(String e164Phone) {
        String callerPhone = CallerDetails.currentProvenPhone();
        if (callerPhone != null && callerPhone.equals(e164Phone)) {
            return; // the wallet's own holder
        }
        if (CallerDetails.hasAnyRole(REDEEM_ON_BEHALF_ROLES)) {
            return; // staff serving a customer: merchant-pinned by the caller
        }
        throw notWalletOwner();
    }

    /**
     * May the caller present a customer's PRESENCE CODE (2026-12-09, security
     * item #14)? Staff serving a customer at a till (SUPER_ADMIN, MERCHANT_ADMIN,
     * SHOP_ADMIN, SHOP_USER, so a POS key), never a plain customer: the code is
     * what the customer SHOWS a till, and a customer who held another customer's
     * code would otherwise spend that customer's points as if present. The till is
     * still pinned to its merchant and shop by the endpoint's own checks.
     */
    @Decision
    public static boolean mayPresentPresenceCode() {
        return !CallerDetails.isPlainCustomer() && CallerDetails.hasAnyRole(REDEEM_ON_BEHALF_ROLES);
    }

    /** What a phone-keyed voucher list may show the caller. */
    public enum PhoneVoucherAccess { WITH_CODES, WITHOUT_CODES }

    /**
     * Who may list the vouchers held on {@code phoneNumber}: its proven owner
     * and SUPER_ADMIN / MERCHANT_ADMIN / SHOP_ADMIN with codes (narrowed
     * afterwards by {@link VoucherCodeVisibility}); a SHOP_USER without codes;
     * anyone else 403 {@code NOT_PHONE_OWNER}.
     */
    @Decision
    public static PhoneVoucherAccess phoneVoucherAccess(String phoneNumber) {
        String callerPhone = CallerDetails.currentProvenPhone();
        if (callerPhone != null && callerPhone.equals(phoneNumber)) {
            return PhoneVoucherAccess.WITH_CODES;
        }
        if (CallerDetails.hasAnyRole(
                "ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN")) {
            return PhoneVoucherAccess.WITH_CODES;
        }
        if (CallerDetails.hasAnyRole("ROLE_SHOP_USER")) {
            return PhoneVoucherAccess.WITHOUT_CODES;
        }
        throw LoyaltyException.forbidden(
                "NOT_PHONE_OWNER", "you can only view vouchers for your own phone");
    }

    // =====================================================================
    // Vouchers
    // =====================================================================

    /**
     * Whether the caller may record a VIEW of a voucher (FC-96): {@code true} =
     * mark it; {@code false} = staff with no right to it, answered like an
     * unknown code; a caller who is neither the holder nor staff is 403
     * {@code NOT_VOUCHER_OWNER}. Order: the holder (proven phone), SUPER_ADMIN,
     * then staff of the voucher's own merchant. A partner voucher, or one with
     * no merchant, is the holder's and SUPER_ADMIN's alone.
     *
     * @param holder             the voucher's resolved holder phone, read only
     *                           when the caller has a proven phone
     * @param administers        "does the caller act on this merchant?", as a
     *                           yes/no that never throws
     */
    @Decision
    public static boolean mayMarkVoucherViewed(Supplier<String> holder, UUID partnerId, UUID merchantId,
                                               Predicate<UUID> administers) {
        // Not Objects.equals, which would pass two nulls.
        String callerPhone = CallerDetails.currentProvenPhone();
        if (callerPhone != null && callerPhone.equals(holder.get())) {
            return true;
        }
        if (CallerDetails.hasAnyRole(SUPER_ADMIN)) {
            return true;
        }
        if (CallerDetails.hasAnyRole("ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN", "ROLE_SHOP_USER")) {
            // A partner voucher is the holder's and SUPER_ADMIN's alone (FC-79).
            if (partnerId != null || merchantId == null) {
                return false;
            }
            return administers.test(merchantId);
        }
        throw notVoucherOwner();
    }

    /**
     * Who may hand a voucher on: {@code false} when the caller IS the holder
     * (proven phone); {@code true} when SUPER_ADMIN, or a MERCHANT_ADMIN /
     * SHOP_ADMIN acting on the voucher's merchant, acts for the holder. A
     * voucher with no merchant: SUPER_ADMIN only (403 {@code NOT_MERCHANT_OWNER}).
     * Anyone else 403 {@code NOT_VOUCHER_OWNER}. A SHOP_USER is not staff here.
     *
     * @param requireActsOn throws when the caller does not act on the merchant
     */
    @Decision
    public static boolean voucherTransferIsByStaff(Supplier<String> holder, UUID merchantId,
                                                   Consumer<UUID> requireActsOn) {
        String callerPhone = CallerDetails.currentProvenPhone();
        if (callerPhone != null && callerPhone.equals(holder.get())) {
            return false;
        }
        if (CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN")) {
            if (merchantId != null) {
                requireActsOn.accept(merchantId);
            } else if (!CallerDetails.hasAnyRole(SUPER_ADMIN)) {
                // No merchant to pin the admin to: only a platform operator.
                throw notMerchantOwner();
            }
            return true;
        }
        throw notVoucherOwner();
    }

    /**
     * True when a CUSTOMER named a voucher that exists and is not theirs, and
     * must be answered exactly as if it did not exist (2026-12-17): the caller
     * holds {@code ROLE_CUSTOMER}, none of {@code staffRoles} (the endpoint's
     * own staff, who keep their answers), and its proven phone is not the
     * voucher's holder (a voucher with no holder is nobody's, so not theirs).
     * Without this a 403 for a real code and a 404 for an unknown one told a
     * customer which codes and ids exist. The holder is read only for such a
     * caller.
     */
    @Decision
    public static boolean customerNamesAnotherHoldersVoucher(Supplier<String> holder, String... staffRoles) {
        if (!CallerDetails.hasAnyRole("ROLE_CUSTOMER") || CallerDetails.hasAnyRole(staffRoles)) {
            return false;
        }
        String callerPhone = CallerDetails.currentProvenPhone();
        // Do NOT rewrite as Objects.equals: that is true for two nulls.
        return callerPhone == null || !callerPhone.equals(holder.get());
    }

    /** True when the caller redeems a voucher as staff, for the customer at the till. */
    @Decision
    public static boolean redeemsVoucherAsStaff() {
        return CallerDetails.hasAnyRole(VOUCHER_REDEEM_STAFF_ROLES);
    }

    /**
     * True when a CUSTOMER caller that is not staff redeems a voucher that is
     * not held on its proven phone: the redeem must refuse it
     * ({@code NOT_VOUCHER_OWNER}, counted). A voucher with no holder refuses
     * every customer. The holder is read only for such a caller.
     */
    @Decision
    public static boolean customerRedeemsAnotherHoldersVoucher(boolean staffCaller, Supplier<String> holder) {
        if (CallerDetails.hasAnyRole("ROLE_CUSTOMER") && !staffCaller) {
            String callerPhone = CallerDetails.currentProvenPhone();
            String holderPhone = holder.get();
            // Do NOT rewrite as Objects.equals: that is true for two nulls.
            return callerPhone == null || !callerPhone.equals(holderPhone);
        }
        return false;
    }

    /**
     * True when the caller is a plain customer and a PARTNER voucher is held on
     * their proven phone (any stored spelling, exactly as {@link #seesPartnerCode}
     * compares it, so the holder who sees the voucher's code and its
     * {@code redeemableIn} marker is the one told where to spend it,
     * 2026-12-14). Staff, POS keys, mixed tokens and S2S: always false.
     */
    @Decision
    public static boolean holdsPartnerVoucher(UUID partnerId, String holderPhone) {
        if (partnerId == null || holderPhone == null || holderPhone.isBlank()) {
            return false;
        }
        String proven = CallerDetails.currentProvenPhone();
        return proven != null && com.innbucks.loyaltyservice.util.PhoneSpellings.of(proven).contains(holderPhone);
    }

    /**
     * True when the caller is a plain customer HOLDING this voucher: their proven
     * phone is its resolved holder, compared exactly as the customer redeem does
     * ({@link #customerRedeemsAnotherHoldersVoucher}), or, for a partner voucher,
     * in any stored spelling as {@link #holdsPartnerVoucher} does. For the Super
     * app's "where can I spend this voucher?" read (2026-12-14): a voucher that is
     * not the caller's, or does not exist, is then the same 404. A voucher with no
     * holder (bulk stock) is nobody's. Staff, POS keys, mixed tokens: false.
     *
     * @param holder the voucher's resolved holder phone, read only for a caller
     *               with a proven phone
     */
    @Decision
    public static boolean holdsVoucher(UUID partnerId, Supplier<String> holder) {
        String proven = CallerDetails.currentProvenPhone();
        if (proven == null) {
            return false;
        }
        String holderPhone = holder.get();
        if (holderPhone == null || holderPhone.isBlank()) {
            return false;
        }
        return proven.equals(holderPhone) || holdsPartnerVoucher(partnerId, holderPhone);
    }

    // =====================================================================
    // Customer support (/loyalty/support/**)
    // =====================================================================

    /**
     * A support lookup is reachable only by the agent who made it, and only
     * while it is live: every support read and action names the customer by
     * such a lookup, never by a phone or id in the request. The caller passes
     * the query that already binds both (the agent's own uuid and the live
     * window, {@code SupportActivityService.requireLiveLookup}); anything else
     * is the same 404 {@code lookup_not_found} as an unknown lookup, so no agent
     * learns another's lookup exists.
     */
    @Decision
    public static <T> T requireOwnLiveSupportLookup(Supplier<java.util.Optional<T>> agentsOwnLiveLookup) {
        return agentsOwnLiveLookup.get()
                .orElseThrow(() -> new LoyaltyException(org.springframework.http.HttpStatus.NOT_FOUND,
                        "lookup_not_found", "This lookup has expired or does not exist. Look the customer up again."));
    }

    // =====================================================================
    // Fraud holds
    // =====================================================================

    /** How a caller lifts a fraud hold: see {@link #fraudHoldLifter()}. */
    public enum FraudHoldLifter {
        /** Unbound, in the tenant the request names. */
        SUPER_ADMIN,
        /** Bound to the agent's own live support lookup of the account's phone. */
        SUPPORT
    }

    /**
     * Who may lift a fraud hold (owner decision, 2026-12-09): SUPER_ADMIN, and
     * the InnBucks support team holding {@link SupportPermissions#SUPERVISE},
     * the permission the support console's unblock has required since V55. A
     * support caller must also name its own live lookup of the account's phone
     * (the caller checks that). Nobody else: not a MERCHANT_ADMIN, whose
     * business never owned the account (a loyalty account belongs to the
     * tenant, not a merchant), and not shop staff. Refused with
     * {@link org.springframework.security.access.AccessDeniedException}, so the
     * body is the same 403 as an {@code @PreAuthorize} refusal. A SUPER_ADMIN
     * holds every support permission through its wildcard, and is SUPER_ADMIN
     * here.
     */
    @Decision
    public static FraudHoldLifter fraudHoldLifter() {
        if (CallerDetails.hasAnyRole(SUPER_ADMIN)) {
            return FraudHoldLifter.SUPER_ADMIN;
        }
        if (CallerDetails.hasAnyRole(SupportPermissions.SUPERVISE)) {
            return FraudHoldLifter.SUPPORT;
        }
        throw new org.springframework.security.access.AccessDeniedException(
                "Lifting a fraud hold needs SUPER_ADMIN or " + SupportPermissions.SUPERVISE);
    }

    /** How a caller places a fraud hold: see {@link #fraudHoldPlacer()}. */
    public enum FraudHoldPlacer {
        /** Unbound, on the account the request names in the tenant it names. */
        SUPER_ADMIN,
        /** Bound to the agent's own live support lookup of the phone. */
        SUPPORT
    }

    /**
     * Who may PLACE a fraud hold on a phone (V82, 2026-12-16): SUPER_ADMIN, and
     * the InnBucks support team holding {@link SupportPermissions#MANAGE}, the
     * permission an agent already signs a customer out with. Placing a hold is
     * the protective half: an agent who sees fraud freezes it at once, and the
     * hold is recorded with the agent's reason. LIFTING it stays
     * {@link #fraudHoldLifter()}'s (a supervisor or SUPER_ADMIN), so one agent
     * can stop a phone but never free one. Nobody else, a merchant above all: a
     * hold reaches the phone in every tenant, which no business owns.
     */
    @Decision
    public static FraudHoldPlacer fraudHoldPlacer() {
        if (CallerDetails.hasAnyRole(SUPER_ADMIN)) {
            return FraudHoldPlacer.SUPER_ADMIN;
        }
        if (CallerDetails.hasAnyRole(SupportPermissions.MANAGE)) {
            return FraudHoldPlacer.SUPPORT;
        }
        throw new org.springframework.security.access.AccessDeniedException(
                "Placing a fraud hold needs SUPER_ADMIN or " + SupportPermissions.MANAGE);
    }

    // =====================================================================
    // Partners (the InnBucks middleware selling a merchant's vouchers, V62)
    // =====================================================================

    /**
     * A partner acts only for a merchant it is linked to, by an ACTIVE link
     * found under its OWN partner id ({@code null} = no such link). 403
     * {@code MERCHANT_NOT_PERMITTED} otherwise.
     */
    @Decision
    public static void requireActivePartnerLink(com.innbucks.loyaltyservice.entity.VoucherPartnerMerchant link) {
        if (link == null || link.getStatus() != com.innbucks.loyaltyservice.entity.VoucherPartner.Status.ACTIVE) {
            throw LoyaltyException.forbidden("MERCHANT_NOT_PERMITTED", "This merchant is not set up for you.");
        }
    }

    /** A partner sees only orders, payments and uses it made: the row's
     *  partner is the verified caller's. A row of no partner is nobody's. */
    @Decision
    public static boolean partnerOwns(UUID callerPartnerId, UUID rowPartnerId) {
        return callerPartnerId.equals(rowPartnerId);
    }

    // =====================================================================
    // Voucher purchase orders
    // =====================================================================

    /** Shop staff (cashier or shop admin) not also holding an admin role. */
    @Decision
    public static boolean isShopStaffOnly() {
        return CallerDetails.hasAnyRole("ROLE_SHOP_USER", "ROLE_SHOP_ADMIN")
                && !CallerDetails.hasAnyRole("ROLE_SUPER_ADMIN", "ROLE_MERCHANT_ADMIN");
    }

    /**
     * The OUTLET pin on a purchase order, after the merchant check: shop staff
     * whose token names a shop reach only orders raised at that shop (an order
     * with no shop stays reachable). {@code true} = outside the caller's shop,
     * which the caller answers as the order's 404.
     */
    @Decision
    public static boolean orderIsOutsideCallersShop(UUID orderShopId) {
        UUID callerShop = CallerDetails.currentShopId();
        return callerShop != null && orderShopId != null && !callerShop.equals(orderShopId)
                && !CallerDetails.hasAnyRole(SUPER_ADMIN);
    }

    // =====================================================================
    // Fees
    // =====================================================================

    /** May the caller set fees (InnBucks' commercial terms)? SUPER_ADMIN or
     *  {@link FeesPermissions#MANAGE}. Never a merchant. */
    @Decision
    public static boolean maySetFees() {
        return CallerDetails.hasAnyRole(SUPER_ADMIN, FeesPermissions.MANAGE);
    }

    /** Platform staff reading fees see who set them. Written out rather than
     *  through {@link #maySetFees()}: a {@link Redaction} never calls a
     *  {@link Decision}. */
    @Redaction
    public static boolean seesFeeAuthors() {
        return CallerDetails.hasAnyRole(SUPER_ADMIN, FeesPermissions.MANAGE) || ReportsPermissions.holdsRead();
    }

    // =====================================================================
    // Customer phones on the per-shop points report (2026-12-17)
    // =====================================================================

    /** Who reads {@code GET /loyalty/reports/points/shop/{shopId}}, for its phone numbers. */
    public enum ShopReportReader {
        /** Shop and merchant admins, SUPER_ADMIN, read-only platform access: whole phones. */
        STAFF,
        /** A till's POS API key token: whole phones unless the host masks them. */
        POS_KEY,
        /** A SHOP_USER signed in as a person (a cashier): masked phones, always. */
        CASHIER
    }

    /**
     * Who is reading the per-shop points report, for what its customer phones
     * show. Staff above the till (SHOP_ADMIN, MERCHANT_ADMIN, SUPER_ADMIN,
     * {@code loyalty-reports:read}) first, whatever else the token holds; then a
     * POS key ({@link CallerDetails#isPosApiKey()}); anyone else is a cashier,
     * so a role invented later fails closed (masked).
     */
    @Redaction
    public static ShopReportReader shopReportReader() {
        if (CallerDetails.hasAnyRole(SUPER_ADMIN, "ROLE_MERCHANT_ADMIN", "ROLE_SHOP_ADMIN")
                || ReportsPermissions.holdsRead()) {
            return ShopReportReader.STAFF;
        }
        if (CallerDetails.isPosApiKey()) {
            return ShopReportReader.POS_KEY;
        }
        return ShopReportReader.CASHIER;
    }

    // =====================================================================
    // Voucher codes (FC-79)
    // =====================================================================

    /**
     * Read-only platform access never sees a voucher code: true when the
     * caller holds {@link ReportsPermissions#READ} and is not SUPER_ADMIN.
     */
    @Redaction
    public static boolean codesWithheldFromReader() {
        return ReportsPermissions.holdsRead() && !CallerDetails.hasAnyRole(SUPER_ADMIN);
    }

    /** On a phone list, the caller's own PROVEN phone keeps every code. */
    @Redaction
    public static boolean seesEveryCodeOnPhone(String phoneNumber) {
        String proven = CallerDetails.currentProvenPhone();
        return proven != null && proven.equals(phoneNumber);
    }

    /** A PARTNER voucher's code is withheld from everyone but SUPER_ADMIN and
     *  its holder on their proven phone. Always false for an ordinary voucher. */
    @Redaction
    public static boolean partnerCodeWithheld(UUID partnerId, String holderPhone) {
        return partnerId != null && !seesPartnerCode(holderPhone);
    }

    /** SUPER_ADMIN, or the holder on their proven phone (any stored spelling). */
    @Redaction
    public static boolean seesPartnerCode(String holderPhone) {
        if (CallerDetails.hasAnyRole(SUPER_ADMIN)) {
            return true;
        }
        String proven = CallerDetails.currentProvenPhone();
        if (proven == null || holderPhone == null || holderPhone.isBlank()) {
            return false;
        }
        // The holder's phone is stored canonical (E.164); the spellings cover
        // a row written as typed. An unparseable proven phone matches exactly.
        return com.innbucks.loyaltyservice.util.PhoneSpellings.of(proven).contains(holderPhone);
    }

    /** Every code on the fraud feed, and a code search that matches partner
     *  vouchers: SUPER_ADMIN only (FC-79). */
    @Redaction
    public static boolean seesEveryVoucherCode() {
        return CallerDetails.hasAnyRole(SUPER_ADMIN);
    }

    /** A withheld partner code's last 4 go only to the voucher merchant's own
     *  staff: a caller whose readable merchants hold it ({@code null} = no). */
    @Redaction
    public static boolean partnerLast4Shown(Set<UUID> readable, UUID merchantId) {
        return readable != null && merchantId != null && readable.contains(merchantId);
    }

    // =====================================================================
    // Refusals, one wording each
    // =====================================================================

    private static LoyaltyException notMerchantOwner() {
        return LoyaltyException.forbidden("NOT_MERCHANT_OWNER",
                "You can only act on merchants you administer.");
    }

    private static LoyaltyException notShopMember() {
        return LoyaltyException.forbidden("NOT_SHOP_MEMBER",
                "You can only access shops you are assigned to.");
    }

    private static LoyaltyException notWalletOwner() {
        return LoyaltyException.forbidden("NOT_WALLET_OWNER",
                "you can only act on your own loyalty account");
    }

    private static LoyaltyException notVoucherOwner() {
        return LoyaltyException.forbidden("NOT_VOUCHER_OWNER",
                "you can only act on your own vouchers");
    }
}

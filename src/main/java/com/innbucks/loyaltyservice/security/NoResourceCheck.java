package com.innbucks.loyaltyservice.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an HTTP handler (or every handler of a controller) that makes no
 * per-resource authorization decision, with the reason (2026-12-09).
 *
 * <p>Every handler of a {@code @RestController} must either reach an
 * {@link AccessPolicy.Decision} or carry this annotation;
 * {@code AuthorizationPolicyEnforcementTest} fails the build otherwise, and
 * also fails on an exemption that is no longer needed (the handler reaches the
 * policy after all), so the list stays true.
 *
 * <p>The reason says why there is nothing to decide per resource, e.g. a
 * public catalogue, a self-scoped read keyed only by the token, a platform-only
 * endpoint whose {@code @PreAuthorize} admits only roles that act on every
 * resource, or an internal endpoint authenticated by {@code X-Internal-Token}.
 * Never use it to silence the test on an endpoint that takes a merchant, shop,
 * account, voucher or phone from the request: that endpoint needs a decision.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface NoResourceCheck {

    /** Why this handler has no per-resource decision. Never blank. */
    String value();

    /**
     * {@code true} for a TEMPORARY exemption: the handler acts on, or lists,
     * resources it should narrow to the caller (a merchant admin reading every
     * merchant of a multi-business tenant, say) and does not yet. Each one is a
     * known, documented gap with its own follow-up. The enforcement test pins
     * the set, so it can only shrink: a new handler may never be added to it.
     */
    boolean knownGap() default false;

    /** Platform-only endpoints. */
    String PLATFORM_ONLY = "Platform-only: @PreAuthorize admits only SUPER_ADMIN (and, where it names it, "
            + "read-only platform access on a GET), which reach every resource. No per-resource decision.";

    /** Internal service-to-service endpoints. */
    String INTERNAL = "Internal service-to-service endpoint: X-Internal-Token (constant-time compare), "
            + "permitAll in SecurityConfig, edge-denied at the gateway. The calling service authorized its user.";

    /** Tenant-level settings. */
    String TENANT_LEVEL = "Tenant-level setting written only by tenant-level roles (TENANT_ADMIN, PLATFORM_ADMIN, "
            + "SUPER_ADMIN), which act on every merchant of the tenant; TenantContext checks the tenant.";

    /** The unauthenticated staging surface. */
    String PUBLIC_STAGING = "Staging-only unauthenticated surface (/loyalty/public/**, loyalty.public-test.enabled, "
            + "optional x-api-key): no caller to check, documented as proof of nothing.";

    /** Platform-wide values. */
    String SAME_FOR_EVERY_CALLER = "Returns the same platform-wide value to every caller: no resource of anyone's.";
}

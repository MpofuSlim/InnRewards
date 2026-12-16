package com.innbucks.loyaltyservice.testsupport;

import io.jsonwebtoken.Jwts;

import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * Mints HS256 JWTs that loyalty-service's {@code JwtFilter} will accept. Mirrors
 * the claim shape produced by user-service's {@code JwtUtil#generateToken} so
 * what the tests sign is what production signs.
 *
 * <p>Pass the same secret the service is configured with — for tests we
 * use the value from {@code application-test.yaml}'s {@code jwt.secret}.
 *
 * <p>Convenience static factories cover the common test personas. Use the
 * builder for one-offs:
 * <pre>
 * String token = TestJwtFactory.builder("shopkeep@example.com")
 *     .role("SHOP_ADMIN")
 *     .merchantId(merchantId)
 *     .shopId(shopId)
 *     .sign(secret);
 * </pre>
 */
public final class TestJwtFactory {

    private TestJwtFactory() {}

    public static Builder builder(String email) {
        return new Builder(email);
    }

    /** SUPER_ADMIN with verified=true, tier=4, no tenant scoping. */
    public static String superAdmin(String secret) {
        return builder("super@test.local").role("SUPER_ADMIN").tier(4).verified(true).sign(secret);
    }

    /**
     * The organization a MERCHANT_ADMIN token acts for unless the test says
     * otherwise. Since loyalty ownership moved to organizations (V51), a merchant
     * admin is precisely an OWNER or ADMIN of an organization holding the loyalty
     * product — the bare role in the roles claim grants nothing — so every
     * merchant-admin token a test mints carries this unless it opts out with
     * {@link Builder#withoutOrganization()}.
     */
    public static final UUID DEFAULT_ORGANIZATION = UUID.fromString("7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e5f");

    /** MERCHANT_ADMIN acting for {@link #DEFAULT_ORGANIZATION}. No merchantId — they pass it in the body. */
    public static String merchantAdmin(String email, String secret) {
        return builder(email).role("MERCHANT_ADMIN").sign(secret);
    }

    /** SHOP_ADMIN scoped to the given merchant + shop. */
    public static String shopAdmin(String email, UUID merchantId, UUID shopId, String secret) {
        return builder(email).role("SHOP_ADMIN").merchantId(merchantId).shopId(shopId).sign(secret);
    }

    /** SHOP_USER scoped to the given merchant + shop. */
    public static String shopUser(String email, UUID merchantId, UUID shopId, String secret) {
        return builder(email).role("SHOP_USER").merchantId(merchantId).shopId(shopId).sign(secret);
    }

    /**
     * A POS API key's till token, shaped as user-service mints it (ticketing
     * V51): subject {@code pos-key:<key id>}, the key id as {@code userUuid},
     * SHOP_USER only, and the key's merchant and shop. No phone.
     */
    public static String posKey(UUID keyId, UUID merchantId, UUID shopId, String secret) {
        return builder("pos-key:" + keyId).role("SHOP_USER").merchantId(merchantId).shopId(shopId)
                .userId(keyId).sign(secret);
    }

    /** CUSTOMER with the given tier. */
    public static String customer(String email, int tier, String secret) {
        return builder(email).role("CUSTOMER").tier(tier).verified(true).sign(secret);
    }

    public static final class Builder {
        private final String email;
        private List<String> roles = List.of();
        private List<String> services = List.of();
        private int tier = 0;
        private boolean verified = false;
        private String phoneNumber;
        private UUID merchantId;
        private UUID shopId;
        private UUID userId;
        private UUID organizationId;
        private String organizationRole;
        private List<String> products;
        private boolean withoutOrganization;
        private List<String> permissions;
        private Boolean phoneProof;
        // Default: token is valid for 1 hour from now.
        private long ttlMillis = 3_600_000L;

        private Builder(String email) {
            this.email = email;
        }

        public Builder role(String role) {
            this.roles = role == null ? List.of() : List.of(role);
            return this;
        }

        public Builder roles(List<String> roles) {
            this.roles = roles == null ? List.of() : List.copyOf(roles);
            return this;
        }

        public Builder services(List<String> services) {
            this.services = services == null ? List.of() : List.copyOf(services);
            return this;
        }

        public Builder tier(int tier) {
            this.tier = tier;
            return this;
        }

        public Builder verified(boolean verified) {
            this.verified = verified;
            return this;
        }

        public Builder phoneNumber(String phoneNumber) {
            this.phoneNumber = phoneNumber;
            return this;
        }

        /**
         * The {@code phoneProof} claim (user-service FC-90). Left unset, a token
         * whose roles are exactly {@code [CUSTOMER]} carries {@code true}: that is
         * the Super app's {@code /auth/exchange} session, the only CUSTOMER-only
         * session our clients use. Pass {@code false} for a customer account's
         * password sign-in, whose phone nobody proved.
         */
        public Builder phoneProof(boolean phoneProof) {
            this.phoneProof = phoneProof;
            return this;
        }

        public Builder merchantId(UUID merchantId) {
            this.merchantId = merchantId;
            return this;
        }

        public Builder shopId(UUID shopId) {
            this.shopId = shopId;
            return this;
        }

        /** Sets the caller's stable cross-service UUID. Emitted as the
         *  {@code userUuid} claim — the one user-service mints and
         *  loyalty-service keys tenant membership on. */
        public Builder userId(UUID userId) {
            this.userId = userId;
            return this;
        }

        /**
         * The {@code perms} claim, as user-service's {@code PermissionResolver}
         * mints it — the concrete permission codes the caller's roles hold.
         * Emitted verbatim, so a test can also put a malformed entry on the
         * wire and prove {@code JwtFilter} drops it. Null (the default) omits
         * the claim entirely, which is the shape of a pre-permissions token.
         */
        public Builder permissions(List<String> permissions) {
            this.permissions = permissions == null ? null : List.copyOf(permissions);
            return this;
        }

        /** The session's organization claims, as user-service mints them (V39). */
        public Builder organization(UUID organizationId, String organizationRole, List<String> products) {
            this.organizationId = organizationId;
            this.organizationRole = organizationRole;
            this.products = products;
            return this;
        }

        /** A MERCHANT_ADMIN role with NO organization claims — the shape loyalty must refuse. */
        public Builder withoutOrganization() {
            this.withoutOrganization = true;
            return this;
        }

        /** Token issued in the past with expiry also in the past — for expired-token tests. */
        public Builder expired() {
            this.ttlMillis = -60_000L;
            return this;
        }

        public String sign(String secret) {
            SecretKey key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
            var builder = Jwts.builder()
                    .subject(email)
                    .issuer("innbucks-ticketing")
                    .audience().add("innbucks-app").and()
                    .claim("roles", roles)
                    .claim("services", services)
                    .claim("tier", tier)
                    .claim("verified", verified);
            if (phoneNumber != null && !phoneNumber.isBlank()) {
                builder.claim("phoneNumber", phoneNumber);
            }
            if (phoneProof != null ? phoneProof : roles.equals(List.of("CUSTOMER"))) {
                builder.claim("phoneProof", true);
            }
            if (merchantId != null) {
                builder.claim("merchantId", merchantId.toString());
            }
            if (shopId != null) {
                builder.claim("shopId", shopId.toString());
            }
            if (userId != null) {
                builder.claim("userUuid", userId.toString());
            }
            if (permissions != null) {
                builder.claim("perms", permissions);
            }
            UUID org = organizationId;
            String orgRole = organizationRole;
            List<String> orgProducts = products;
            if (org == null && !withoutOrganization && roles.contains("MERCHANT_ADMIN")) {
                org = DEFAULT_ORGANIZATION;
                orgRole = "OWNER";
                orgProducts = List.of("loyalty");
            }
            if (org != null) {
                builder.claim("orgId", org.toString());
                if (orgRole != null) builder.claim("orgRole", orgRole);
                builder.claim("products", orgProducts == null ? List.of() : orgProducts);
            }
            long now = System.currentTimeMillis();
            return builder
                    .issuedAt(new Date(now - 1_000L))
                    .expiration(new Date(now + ttlMillis))
                    .signWith(key, Jwts.SIG.HS256)
                    .compact();
        }
    }
}

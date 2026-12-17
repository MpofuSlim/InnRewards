package com.innbucks.loyaltyservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "loyalty")
public record LoyaltyProperties(
        Voucher voucher,
        Qr qr,
        Integration integration,
        Invoice invoice,
        Earn earn,
        Adjustment adjustment,
        EarnRate earnRate
) {
    public LoyaltyProperties {
        if (voucher == null) voucher = new Voucher("change-me-voucher-secret-change-me-voucher-secret", 365, 5, 60);
        if (qr == null) qr = new Qr("change-me-qr-secret-change-me-qr-secret-change-me", 300);
        if (integration == null) integration = new Integration(false);
        if (invoice == null) invoice = new Invoice("INV", null, null);
        if (earn == null) earn = new Earn(true, true, true, 300);
        if (adjustment == null) adjustment = new Adjustment(
                new java.math.BigDecimal("5000"), new java.math.BigDecimal("20000"));
        if (earnRate == null) earnRate = new EarnRate(
                new java.math.BigDecimal("1000"), new java.math.BigDecimal("100"));
    }

    /**
     * Platform ceilings on how RICH an earn rule may be — the backstop on the
     * points the platform can be made liable for by a merchant-set rate.
     *
     * <p>A merchant sets its own {@code pointsPerUnit} and campaign multipliers,
     * but InnBucks carries the liability for every point issued, so an
     * unbounded rate is an unbounded liability: a merchant (or a compromised
     * merchant-admin token) could set {@code pointsPerUnit = 1_000_000} and mint
     * an arbitrary balance on a $1 sale. These caps are enforced at rule/campaign
     * WRITE time — the earliest point — so a rule that would breach them is
     * refused rather than silently minting later.
     *
     * <p>Deliberately generous (defaults 1000 / 100x): they exist to stop the
     * absurd, not to second-guess a merchant's commercial rate. A legitimate
     * "1 point per $1" rate or a "2x weekend" promo sits far below them. Raise
     * per cell via {@code LOYALTY_EARN_RATE_MAX_POINTS_PER_UNIT} /
     * {@code LOYALTY_EARN_RATE_MAX_MULTIPLIER} if a real arrangement needs it.
     *
     * <p>Non-positive disables a ceiling (same convention as {@link Adjustment}),
     * for a cell that deliberately wants no cap.
     *
     * @param maxPointsPerUnit ceiling on a rule's {@code pointsPerUnit}.
     * @param maxMultiplier    ceiling on a rule's {@code multiplier} AND a
     *                         campaign's multiplier (both stack into the same
     *                         liability, so they share the cap).
     */
    public record EarnRate(java.math.BigDecimal maxPointsPerUnit,
                           java.math.BigDecimal maxMultiplier) {}

    /**
     * @param purchaseOrderTtl how long a voucher purchase order (V47) stays
     *                         payable before it lapses. payment-service
     *                         extends it while a payment instrument is live.
     */
    /**
     * @param cardPosCurrencies comma-separated currencies the tills' own card
     *                          machines settle in (V54, default {@code USD,ZWG}).
     *                          A voucher order priced in anything else cannot be
     *                          confirmed as paid by card: the machine would charge
     *                          the same number in its own currency.
     * @param bulkMaxQuantity   the most vouchers one {@code POST /loyalty/vouchers/issue-bulk}
     *                          may create ({@code LOYALTY_VOUCHER_BULK_MAX_QUANTITY},
     *                          default {@value #DEFAULT_BULK_MAX_QUANTITY}). One
     *                          request is one transaction; an unbounded quantity
     *                          could tie up a pod and a database connection for as
     *                          long as it ran. Non-positive means the default:
     *                          the cap cannot be switched off.
     */
    public record Voucher(String secret, int defaultValidityDays, int fraudVelocityThreshold,
                          int fraudWindowSeconds, java.time.Duration purchaseOrderTtl,
                          String cardPosCurrencies, int bulkMaxQuantity) {
        public static final int DEFAULT_BULK_MAX_QUANTITY = 1000;

        /**
         * The constructor Spring binds {@code loyalty.voucher.*} through. It MUST
         * carry {@code @ConstructorBinding}: with the back-compat constructors
         * below, Spring Boot cannot tell which one to bind, binds none, and
         * {@link LoyaltyProperties} falls back to its placeholder defaults, so
         * every {@code LOYALTY_VOUCHER_*} value a host set was ignored and vouchers
         * were signed with the public placeholder secret (found 2026-12-16).
         * {@code VoucherPropertiesBindingTest} pins it.
         */
        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public Voucher {
            if (purchaseOrderTtl == null) purchaseOrderTtl = java.time.Duration.ofMinutes(30);
            if (cardPosCurrencies == null || cardPosCurrencies.isBlank()) cardPosCurrencies = "USD,ZWG";
            if (bulkMaxQuantity <= 0) bulkMaxQuantity = DEFAULT_BULK_MAX_QUANTITY;
        }

        /** Back-compat for callers built against the V54 arity. */
        public Voucher(String secret, int defaultValidityDays, int fraudVelocityThreshold,
                       int fraudWindowSeconds, java.time.Duration purchaseOrderTtl,
                       String cardPosCurrencies) {
            this(secret, defaultValidityDays, fraudVelocityThreshold, fraudWindowSeconds,
                    purchaseOrderTtl, cardPosCurrencies, 0);
        }

        /** Back-compat for callers built against the V47 arity. */
        public Voucher(String secret, int defaultValidityDays, int fraudVelocityThreshold,
                       int fraudWindowSeconds, java.time.Duration purchaseOrderTtl) {
            this(secret, defaultValidityDays, fraudVelocityThreshold, fraudWindowSeconds, purchaseOrderTtl, null, 0);
        }

        /** Back-compat for callers built against the pre-V47 arity. */
        public Voucher(String secret, int defaultValidityDays,
                       int fraudVelocityThreshold, int fraudWindowSeconds) {
            this(secret, defaultValidityDays, fraudVelocityThreshold, fraudWindowSeconds, null, null, 0);
        }
    }

    /**
     * Ceilings on manual point adjustments — the ONE path that mints points
     * from nothing. Earning is bounded by a real transaction amount and a
     * rule's earn rate; redemption is bounded by the balance. An adjustment
     * has no natural bound at all, so without these a single SHOP_ADMIN could
     * credit an arbitrary figure to any account in their tenant — including one
     * they control — and redeem it immediately. Every existing control on this
     * path (postedBy attribution, the customer notification, the reports) is
     * after the fact; these are the only ones that stop it happening.
     *
     * <p>SUPER_ADMIN is exempt from both. The point is not to make large
     * corrections impossible, it is to make them require someone who is
     * accountable for them — a shop manager can still fix a small counter
     * mistake without raising a ticket.
     *
     * <p>Both are compared on the ABSOLUTE value: a large debit is as much a
     * red flag as a large credit (wiping a balance is the shape a disgruntled
     * operator uses), and it is the movement's size that matters, not its sign.
     *
     * @param maxPerAdjustment ceiling on one adjustment. Non-positive disables
     *                         the check.
     * @param maxDailyPerOperator ceiling on the summed absolute adjustments one
     *                         operator may post across a rolling 24h. Catches
     *                         the obvious evasion — slicing one large
     *                         adjustment into many small ones. Non-positive
     *                         disables the check.
     * @param maxCountPerOperator {@code LOYALTY_MAX_ADJUSTMENTS_PER_OPERATOR} (default 200):
     *                         how MANY adjustments one operator may post on the
     *                         merchant screen in a rolling 24h (2026-12-16). Each one
     *                         texts the customer, and the points ceiling alone let
     *                         20,000 one-point adjustments a day through. 0 = off.
     * @param maxCountPerCustomer {@code LOYALTY_MAX_ADJUSTMENTS_PER_CUSTOMER} (default 10):
     *                         how many adjustments one customer account may receive
     *                         on the merchant screen in a rolling 24h. 0 = off.
     */
    public record Adjustment(java.math.BigDecimal maxPerAdjustment,
                             java.math.BigDecimal maxDailyPerOperator,
                             Integer maxCountPerOperator,
                             Integer maxCountPerCustomer) {
        // Bound explicitly: with the back-compat constructor below, Spring Boot
        // cannot pick the record's own one by itself, and an unbound Adjustment
        // silently falls back to every default (MessageLimitsBindingTest).
        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public Adjustment {
            if (maxCountPerOperator == null) maxCountPerOperator = 200;
            if (maxCountPerCustomer == null) maxCountPerCustomer = 10;
        }

        /** Back-compat for callers built before the count caps (2026-12-16): defaults. */
        public Adjustment(java.math.BigDecimal maxPerAdjustment, java.math.BigDecimal maxDailyPerOperator) {
            this(maxPerAdjustment, maxDailyPerOperator, null, null);
        }
    }
    public record Qr(String secret, int ttlSeconds) {}
    public record Integration(boolean mpesaEnabled) {}
    /**
     * Invoice numbering and how far back the nightly run looks for a billing
     * period it missed (FC-80).
     *
     * @param prefix       the invoice number prefix.
     * @param catchUpDays  the run bills, besides the period that closed most
     *                     recently, every earlier closed period of the merchant's
     *                     cycle that ended within this many days and has no
     *                     invoice. Default 35, so a missed month is retried for
     *                     the whole of the next month, as before. 1 to 366.
     * @param catchUpFrom  no period that ended before this date (ISO, UTC) is
     *                     walked back to. Unset means {@link #DEFAULT_CATCH_UP_FROM},
     *                     the day the walk-back shipped, so it reaches no history
     *                     the old run had already decided; blank means no floor.
     *                     The most recently closed period is billed whatever it
     *                     says, exactly as before.
     */
    public record Invoice(String prefix, Integer catchUpDays, String catchUpFrom) {

        public static final int DEFAULT_CATCH_UP_DAYS = 35;
        public static final String DEFAULT_CATCH_UP_FROM = "2026-12-08";

        public Invoice {
            if (prefix == null || prefix.isBlank()) prefix = "INV";
            if (catchUpDays == null) catchUpDays = DEFAULT_CATCH_UP_DAYS;
            if (catchUpDays < 1 || catchUpDays > 366) {
                throw new IllegalArgumentException(
                        "loyalty.invoice.catch-up-days must be 1 to 366, was " + catchUpDays);
            }
            if (catchUpFrom == null) catchUpFrom = DEFAULT_CATCH_UP_FROM;
            catchUpFrom = catchUpFrom.trim();
            if (!catchUpFrom.isEmpty()) {
                try {
                    java.time.LocalDate.parse(catchUpFrom);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new IllegalArgumentException(
                            "loyalty.invoice.catch-up-from must be an ISO date (2026-12-08) or blank, was \""
                                    + catchUpFrom + "\"", e);
                }
            }
        }

        /** The earliest end date the walk-back reaches, or {@code null} for no floor. */
        public java.time.LocalDate catchUpFloor() {
            return catchUpFrom.isEmpty() ? null : java.time.LocalDate.parse(catchUpFrom);
        }
    }

    /**
     * Earn-integrity guards on the TYPED_PHONE channel (the one where staff
     * key the recipient). Both default ON — fail closed; the flags exist as
     * an operational escape hatch, not as the expected state.
     *
     * @param selfBlock        refuse an earn whose recipient phone matches the
     *                         authenticated caller's own phone (SELF_EARN).
     * @param requireReference refuse a staff-typed PURCHASE / CARD_PAYMENT
     *                         earn that names no receipt reference
     *                         (REFERENCE_REQUIRED) — without it the earn can
     *                         never be reconciled against the till's sales.
     * @param staffRecipientBlock refuse a staff-typed earn whose recipient
     *                         phone belongs to ANY staff member of the same
     *                         merchant (STAFF_RECIPIENT) — the
     *                         colleague-crediting shape SELF_EARN cannot see.
     *                         Fails open when user-service is unreachable.
     * @param staffCacheSeconds TTL of the per-merchant staff-phone cache. Also
     *                         bounds how long the guard stays degraded after a
     *                         failed lookup, and how long a staff-list change
     *                         takes to propagate.
     */
    public record Earn(boolean selfBlock, boolean requireReference,
                       boolean staffRecipientBlock, int staffCacheSeconds) {}
}

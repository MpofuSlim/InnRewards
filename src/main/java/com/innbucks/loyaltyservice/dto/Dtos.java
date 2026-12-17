package com.innbucks.loyaltyservice.dto;

import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherTemplate;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class Dtos {

    public record TenantRequest(
            @Schema(example = "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                    description = "UUID of the user to attach as the tenant's first member. On registration " +
                                  "the tenant is created AND this user is added as a member in one call — no " +
                                  "separate join step is needed.")
            @NotNull UUID id,
            @Schema(example = "simbisa-brands", description = "Short unique name for the tenant, sent as X-Tenant-Code in " +
                    "place of the id: 2 to 50 lowercase letters, digits and hyphens. Not the country: every tenant " +
                    "on a cell is in that cell's country. Lower-cased on the way in; unique, letter case ignored.")
            @NotBlank String code,
            @Schema(example = "Innbucks Financial Services")
            @NotBlank @Size(max = 200) String name
    ) {}

    public record TenantResponse(UUID id, String code, String name, String status,
                                 String voucherRedeemScope) {
        /** Back-compat constructor for the pre-V72 shape. */
        public TenantResponse(UUID id, String code, String name, String status) {
            this(id, code, name, status, null);
        }
    }

    /** Body of PUT /loyalty/tenants/{id}/voucher-redeem-scope (V72). */
    public record VoucherRedeemScopeRequest(
            @Schema(example = "BRAND", description = "MERCHANT — a voucher is spent only at the merchant "
                    + "that issued it. BRAND — at every merchant of this brand, less the issuing merchant's "
                    + "own exclusions. Applies to vouchers issued FROM NOW ON: the scope is frozen on each "
                    + "voucher at issue, so switching back to MERCHANT never narrows one already in a "
                    + "customer's hands.")
            @NotNull com.innbucks.loyaltyservice.entity.VoucherRedeemScope scope) {}

    public record TenantMemberResponse(UUID id, UUID tenantId, UUID userId, String email, Instant joinedAt) {}

    /**
     * Per-voucher fee configuration on the merchant. {@code type} selects
     * which of {@code fixed} / {@code percentage} applies (or both for
     * {@code FIXED_PLUS_PERCENTAGE}). {@code percentage} is expressed as a
     * whole-number percent — 2.5 means 2.5%.
     */
    public record FeeModel(
            @Schema(example = "FIXED_PLUS_PERCENTAGE", description = "How the per-voucher fee is computed.")
            Merchant.FeeType type,
            @Schema(example = "0.30", description = "Flat amount in the merchant's currency. Used when type is FIXED or FIXED_PLUS_PERCENTAGE.", nullable = true)
            BigDecimal fixed,
            @Schema(example = "2.5", description = "Whole-number percent applied to the voucher's face value. 2.5 means 2.5%. Used when type is PERCENTAGE or FIXED_PLUS_PERCENTAGE.", nullable = true)
            BigDecimal percentage
    ) {}

    /**
     * Optional at-onboarding override of the tenant's standard loyalty terms.
     * Supplying it creates the merchant's own {@code loyalty_rules} row in the
     * same call, so an operator never has to onboard the merchant and then
     * remember to POST a rule. Every field is optional — omit one and the
     * merchant keeps inheriting the tenant's global rule for it.
     */
    public record MerchantRuleOverride(
            @Schema(example = "PURCHASE", nullable = true,
                    description = "Transaction type the override applies to. Defaults to PURCHASE — the type "
                            + "the earning floor and the voucher fee schedules ride on.")
            TransactionType transactionType,
            @Schema(example = "2.000000", nullable = true,
                    description = "Points awarded per 1 unit of currency spent at this merchant. Defaults to 1.")
            BigDecimal pointsPerUnit,
            @Schema(example = "1.0000", nullable = true, description = "Multiplier applied on top of pointsPerUnit. Defaults to 1.")
            BigDecimal multiplier,
            @Schema(example = "500.0000", nullable = true, description = "Cap on points earnable in a single transaction. Null = uncapped.")
            BigDecimal maxPointsPerTxn,
            @Schema(example = "MAIN", nullable = true, description = "Target wallet pocket for earned points.")
            String pocket,
            @Schema(example = "5.00", nullable = true,
                    description = "Earning floor for this merchant: a transaction strictly below it earns ZERO "
                            + "points. Omit to inherit the tenant's global floor.")
            BigDecimal minTransactionAmount,
            @Schema(nullable = true,
                    description = "InnBucks only (loyalty-fees:manage or SUPER_ADMIN; anyone else gets 403 "
                            + "FEES_PLATFORM_ONLY). Leave it out: InnBucks sets fees through /loyalty/fees, and "
                            + "those beat a fee on the merchant's rule.")
            FeeModel feeIssued,
            @Schema(nullable = true,
                    description = "InnBucks only, as feeIssued.")
            FeeModel feeRedeemed,
            @Schema(example = "30", nullable = true,
                    description = "Days until this merchant's vouchers expire, overriding the tenant "
                            + "standard. Omit to inherit the global rule's validity (or the platform "
                            + "default of 365 when no rule sets one).")
            @Positive Integer voucherValidityDays
    ) {
        /** Back-compat constructor for the pre-V45 shape (no voucher validity). */
        public MerchantRuleOverride(TransactionType transactionType, BigDecimal pointsPerUnit,
                                    BigDecimal multiplier, BigDecimal maxPointsPerTxn, String pocket,
                                    BigDecimal minTransactionAmount, FeeModel feeIssued,
                                    FeeModel feeRedeemed) {
            this(transactionType, pointsPerUnit, multiplier, maxPointsPerTxn, pocket,
                    minTransactionAmount, feeIssued, feeRedeemed, null);
        }
    }

    public record MerchantRequest(
            @Schema(example = "Innbucks Westgate", description = "Display name of the merchant outlet (e.g. \"Chicken Inn Westgate\").")
            @NotBlank @Size(max = 200) String name,
            @Schema(example = "Coffee", nullable = true, description = "Business category (e.g. Coffee, Grocery, Fuel).")
            @Size(max = 100) String category,
            @Schema(example = "USD", nullable = true, description = "ISO 4217 currency code. Defaults to this cell's currency (ZW=USD, KE=KES) when omitted.")
            String currency,
            @Schema(example = "MONTHLY", allowableValues = {"DAILY", "WEEKLY", "MONTHLY"},
                    description = "Billing period the merchant is invoiced on. Defaults to MONTHLY when omitted. "
                            + "DAILY bills each completed day, WEEKLY the previous Mon–Sun week, MONTHLY the previous calendar month.")
            Merchant.BillingCycle billingCycle,
            @Schema(description = "Legacy per-merchant voucher-issue fee written onto the merchant record. "
                    + "InnBucks only (loyalty-fees:manage or SUPER_ADMIN): anyone else sending a fee other than "
                    + "FIXED 0/0 gets 403 FEES_PLATFORM_ONLY. Leave it out; InnBucks sets fees through "
                    + "/loyalty/fees.", nullable = true)
            FeeModel feeIssued,
            @Schema(description = "Legacy per-merchant voucher-redeem fee. InnBucks only, as feeIssued.",
                    nullable = true)
            FeeModel feeRedeemed,
            @Schema(nullable = true,
                    description = "Override the tenant's standard loyalty terms for this merchant at onboarding. "
                            + "Creates the merchant's own rule in the same call. Omit it entirely and the merchant "
                            + "inherits every global rule as-is.")
            MerchantRuleOverride loyaltyOverride,
            @Schema(example = "false", nullable = true,
                    description = "Record that this merchant is deliberately unbilled, with a reason. InnBucks "
                            + "only (loyalty-fees:manage or SUPER_ADMIN; anyone else sending true gets 403 "
                            + "FEES_PLATFORM_ONLY). A waiver only marks the merchant as free on purpose in "
                            + "GET /loyalty/merchants/fee-audit. Requires waiveFeesReason.")
            Boolean waiveFees,
            @Schema(example = "Pilot partner - free for the first quarter, revisit 2026-10", nullable = true,
                    description = "Why billing was waived. Required when waiveFees is true; it is what makes the "
                            + "zero-fee audit readable months later.")
            @Size(max = 200) String waiveFeesReason,
            @Schema(example = "7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e5f", nullable = true,
                    description = "The organization (business) that will OWN this merchant: its owners and "
                            + "admins manage it here and receive its invoices. Omit it to onboard the merchant "
                            + "for the organization your session acts for. Only a SUPER_ADMIN may name another "
                            + "- anyone else naming a different organization is refused with "
                            + "ORGANIZATION_NOT_PERMITTED. A SUPER_ADMIN who omits it creates an unowned merchant.")
            UUID organizationId
    ) {
        /** Back-compat constructor for the shape without an organization. */
        public MerchantRequest(String name, String category, String currency,
                               Merchant.BillingCycle billingCycle,
                               FeeModel feeIssued, FeeModel feeRedeemed,
                               MerchantRuleOverride loyaltyOverride,
                               Boolean waiveFees, String waiveFeesReason) {
            this(name, category, currency, billingCycle, feeIssued, feeRedeemed, loyaltyOverride,
                    waiveFees, waiveFeesReason, null);
        }

        /** Back-compat constructor for the pre-override shape. */
        public MerchantRequest(String name, String category, String currency,
                               Merchant.BillingCycle billingCycle,
                               FeeModel feeIssued, FeeModel feeRedeemed) {
            this(name, category, currency, billingCycle, feeIssued, feeRedeemed, null, null, null);
        }

        /** Back-compat constructor for the pre-waiver shape. */
        public MerchantRequest(String name, String category, String currency,
                               Merchant.BillingCycle billingCycle,
                               FeeModel feeIssued, FeeModel feeRedeemed,
                               MerchantRuleOverride loyaltyOverride) {
            this(name, category, currency, billingCycle, feeIssued, feeRedeemed, loyaltyOverride, null, null);
        }
    }

    public record MerchantResponse(UUID id, UUID tenantId, String name, String category,
                                   String currency, Merchant.BillingCycle billingCycle,
                                   Merchant.Status status,
                                   FeeModel feeIssued, FeeModel feeRedeemed,
                                   @Schema(nullable = true,
                                           description = "Id of the merchant-specific rule created from loyaltyOverride "
                                                   + "at onboarding. Null when the merchant was onboarded without an "
                                                   + "override; not populated on list/get — read GET /loyalty/rules for "
                                                   + "the merchant's current rules.")
                                   UUID loyaltyRuleId,
                                   @Schema(example = "false",
                                           description = "True when this merchant was deliberately onboarded with no "
                                                   + "billing. See the zero-fee audit at GET /loyalty/merchants/fee-audit.")
                                   boolean feeWaived,
                                   @Schema(nullable = true, description = "Why billing was waived, when it was.")
                                   String feeWaivedReason,
                                   @Schema(nullable = true, example = "7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e5f",
                                           description = "The organization that owns this merchant. Null for a "
                                                   + "merchant no business has been assigned yet (reachable by a "
                                                   + "SUPER_ADMIN only).")
                                   UUID organizationId) {}

    /** One row of the zero-fee audit: a merchant we issue vouchers for free today. */
    public record ZeroFeeMerchant(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789") UUID merchantId,
            @Schema(example = "Innbucks Westgate") String name,
            @Schema(example = "ACTIVE") String status,
            @Schema(example = "false",
                    description = "False means nobody chose this — it is a merchant we onboarded and forgot to price.")
            boolean waived,
            @Schema(nullable = true, example = "Pilot partner - free for the first quarter") String waivedReason,
            @Schema(example = "true", description = "Whether redemption is also free. Reported, never refused.")
            boolean redeemsForFree) {}

    /**
     * InnBucks' fee schedule for a tenant's default or one merchant (V67): both
     * sides, always together. Only holders of {@code loyalty-fees:manage} (or
     * SUPER_ADMIN) may send it.
     */
    public record FeeScheduleRequest(
            @Schema(description = "Fee charged when a voucher is issued. type is required; a zero fee "
                    + "(FIXED 0 or PERCENTAGE 0) is allowed.")
            @NotNull @Valid FeeModel feeIssued,
            @Schema(description = "Fee charged on each redemption: the fixed part on a voucher's first use, "
                    + "the percentage on every use's amount. type is required.")
            @NotNull @Valid FeeModel feeRedeemed,
            @Schema(example = "Signed rate card, Nov 2026", nullable = true,
                    description = "Why. Kept in the history.")
            @Size(max = 500) String note) {}

    /** One fee decision by InnBucks, as the history shows it. */
    public record FeeScheduleEntry(
            UUID id,
            @Schema(example = "MERCHANT", allowableValues = {"TENANT", "MERCHANT"},
                    description = "TENANT = the tenant's default; MERCHANT = one merchant's own fees.")
            String scope,
            UUID tenantId,
            @Schema(nullable = true) UUID merchantId,
            @Schema(description = "True when this entry withdrew the schedule: the merchant falls back to its "
                    + "tenant's default, and a tenant default falls back to the fees set before InnBucks "
                    + "managed them. Both fee models are null on such an entry.")
            boolean cleared,
            @Schema(nullable = true) FeeModel feeIssued,
            @Schema(nullable = true) FeeModel feeRedeemed,
            @Schema(nullable = true) String note,
            @Schema(nullable = true, description = "Who set it. Shown to InnBucks staff only; null for a "
                    + "merchant reading its own fees.")
            String setBy,
            Instant setAt) {}

    /** What a merchant pays InnBucks today, where each fee comes from, and the history of its own fees. */
    public record MerchantFees(
            UUID merchantId,
            UUID tenantId,
            String merchantName,
            FeeModel feeIssued,
            @Schema(example = "TENANT_SCHEDULE", allowableValues = {"MERCHANT_SCHEDULE", "TENANT_SCHEDULE",
                    "MERCHANT_RULE", "MERCHANT_RECORD", "TENANT_RULE", "NONE"},
                    description = "Where feeIssued comes from. MERCHANT_SCHEDULE and TENANT_SCHEDULE are set "
                            + "by InnBucks; MERCHANT_RULE, MERCHANT_RECORD and TENANT_RULE are fees set before "
                            + "InnBucks managed them, which apply until InnBucks sets a schedule; NONE means "
                            + "no fee.")
            String feeIssuedSource,
            FeeModel feeRedeemed,
            @Schema(example = "TENANT_SCHEDULE", description = "Where feeRedeemed comes from. Same values.")
            String feeRedeemedSource,
            @Schema(nullable = true, description = "This merchant's own schedule from InnBucks, when it has one.")
            FeeScheduleEntry merchantSchedule,
            @Schema(nullable = true, description = "The tenant's default from InnBucks, when it has one.")
            FeeScheduleEntry tenantSchedule,
            @Schema(description = "Every change to this merchant's own fees, newest first (at most 50).")
            List<FeeScheduleEntry> history) {}

    /** A tenant's default fees from InnBucks, and their history. */
    public record TenantFees(
            UUID tenantId,
            String tenantName,
            @Schema(nullable = true, description = "The default in force: null when InnBucks has not set one, "
                    + "or withdrew it.")
            FeeScheduleEntry current,
            @Schema(description = "Every change to the default, newest first (at most 50).")
            List<FeeScheduleEntry> history) {}

    /** The zero-fee audit: every merchant issuing for free, and how many were deliberate. */
    public record ZeroFeeAudit(
            @Schema(example = "12", description = "Merchants examined.") int merchantsExamined,
            @Schema(example = "3", description = "Issuing vouchers for free today.") int issuingForFree,
            @Schema(example = "1", description = "Of those, deliberately waived.") int waived,
            @Schema(example = "2", description = "Of those, unexplained — the ones to price.") int unwaived,
            List<ZeroFeeMerchant> merchants) {}

    // A Shop is a physical outlet under a Merchant. e.g. "Pizza Inn Avondale"
    // and "Pizza Inn Westgate" are two shops under the "Pizza Inn" merchant.
    // Shops inherit their merchant's rules; if the merchant has none, they
    // fall back to global tenant-wide rules (handled transparently by
    // RulesEngine when transactions reference the shop's merchantId).
    public record ShopRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789",
                    description = "Merchant this shop belongs to.")
            @NotNull UUID merchantId,
            @Schema(example = "Pizza Inn Avondale", description = "Display name of the shop outlet.")
            @NotBlank @Size(max = 200) String name,
            @Schema(example = "123 King George Rd, Avondale, Harare", nullable = true)
            @Size(max = 500) String address
    ) {}

    public record ShopResponse(UUID id, UUID tenantId, UUID merchantId, String name,
                               String address,
                               com.innbucks.loyaltyservice.entity.Shop.Status status,
                               Instant createdAt) {}

    // CSV bulk-upload result. Each row gets its own DB transaction, so a
    // bad row in the middle of a 100-row file doesn't block the rest —
    // the FE can show "82 created, 18 failed" and the failure list lets
    // the operator fix the bad rows and re-upload just those.
    public record BulkShopUploadResult(
            @Schema(example = "100", description = "Total data rows attempted (excludes the header).")
            int processed,
            @Schema(example = "82", description = "Rows that created a shop successfully.")
            int created,
            @Schema(example = "18", description = "Rows that failed validation or persistence.")
            int failed,
            @ArraySchema(
                    arraySchema = @Schema(description = "Per-row failure detail. Empty on a fully clean upload."),
                    schema = @Schema(implementation = BulkShopRowFailure.class))
            List<BulkShopRowFailure> failures
    ) {}

    public record BulkShopRowFailure(
            @Schema(example = "5", description = "1-based row number in the uploaded CSV (header is row 1; first data row is 2).")
            int row,
            @Schema(example = "Pizza Inn Belgravia", nullable = true,
                    description = "The `name` value from the row, if it was parseable.")
            String name,
            @Schema(example = "name is required", description = "Human-readable reason the row was rejected.")
            String error
    ) {}

    // The till's shop checkout. The shop/merchant is the authenticated caller;
    // the customer is identified by phoneNumber alone. The bill is split the way
    // the customer asks: cashAmount (cash or card) earns points, pointsValue is
    // paid with points. Either may be absent; a cash-only checkout needs no
    // account (a PENDING wallet is created and receives the points), while a
    // points leg needs a registered customer with the balance. The merchant is
    // derived from the shop, so it is NOT part of the request — the controller
    // enforces ownership from the caller's JWT merchant scope instead.
    @CustomerAtTill.PhoneOrPresenceCode
    public record GuestShopCheckoutRequest(
            @Schema(example = "+263771234567", nullable = true,
                    description = "Customer's phone number (E.164). Points accrue against this phone; " +
                                  "no registration required to earn. Required unless `presenceCode` is sent; " +
                                  "send exactly one of the two.")
            String phoneNumber,
            @Schema(example = "7.00", nullable = true,
                    description = "Part of the bill paid in cash or by card. Points are earned on this per " +
                                  "the merchant's loyalty rules. Omit or 0 when the whole bill is paid with points.")
            @PositiveOrZero BigDecimal cashAmount,
            @Schema(example = "5.00", nullable = true,
                    description = "Part of the bill paid with points, as money in `currency` (e.g. 5.00 = $5 " +
                                  "off). The server converts it to points at the platform redemption rate and " +
                                  "burns them BEFORE the cash earn, so this sale's own points can't pay for it. " +
                                  "Needs an existing, registered customer with enough points. Omit for cash only.")
            @Positive BigDecimal pointsValue,
            @Schema(example = "USD", nullable = true,
                    description = "ISO 4217 currency of both amounts. Defaults to the merchant's currency.")
            @Size(max = 3) String currency,
            @Schema(example = "PURCHASE", nullable = true, allowableValues = {"PURCHASE", "CARD_PAYMENT"},
                    description = "How the cash part was paid: PURCHASE (cash, the default) or CARD_PAYMENT. " +
                                  "The earn uses the rule for this type.")
            TransactionType transactionType,
            @Schema(example = "POS-0042-20261020-0117", nullable = true,
                    description = "The till's receipt reference, unique per sale. A retry with the same " +
                                  "reference and phone returns the original checkout (replayed: true) and moves " +
                                  "nothing. Omitted = the server generates one, and a retry is a new sale.")
            @Size(max = 64) String reference,
            @Schema(example = "IBPC1.q2Vx0bT7kH4mN9pR1sW3yA", nullable = true,
                    description = "The customer presence code, in place of `phoneNumber` (2026-12-09): what the " +
                                  "till scans from the customer's InnBucks app (`IBPC1.` + 22 characters), or the " +
                                  "6 digits the customer reads out. Proves the customer is at the till. Send " +
                                  "exactly one of `phoneNumber` and `presenceCode`. Required for a points part " +
                                  "once the cell turns presence on (400 PRESENCE_CODE_REQUIRED).")
            @Size(max = 64) String presenceCode
    ) implements CustomerAtTill {
        /** Back-compat constructor for the cash-only shape. */
        public GuestShopCheckoutRequest(String phoneNumber, BigDecimal cashAmount) {
            this(phoneNumber, cashAmount, null, null, null, null, null);
        }

        /** The POS guide v2.6 shape: the customer named by phone. */
        public GuestShopCheckoutRequest(String phoneNumber, BigDecimal cashAmount, BigDecimal pointsValue,
                                        String currency, TransactionType transactionType, String reference) {
            this(phoneNumber, cashAmount, pointsValue, currency, transactionType, reference, null);
        }
    }

    public record GuestShopCheckoutResponse(
            @Schema(example = "11111111-aaaa-bbbb-cccc-222222222222")
            UUID shopId,
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789")
            UUID merchantId,
            @Schema(example = "99999999-8888-7777-6666-555555555555",
                    description = "Loyalty user the checkout belongs to. PENDING (receive-only) until the phone registers.")
            UUID loyaltyUserId,
            @Schema(example = "7.00", description = "Cash (or card) amount the points were earned on; 0 when none.")
            BigDecimal cashAmount,
            @Schema(example = "0", description = "Points awarded on the cash part (0 below the earning minimum).")
            BigDecimal pointsEarned,
            @Schema(example = "1500.0000", description = "Customer's wallet balance after the checkout.")
            BigDecimal walletBalanceAfter,
            @Schema(example = "7a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9", nullable = true,
                    description = "Ledger transaction id of the earn; null when there was no cash part.")
            UUID purchaseTransactionId,
            @Schema(example = "500", description = "Points burned for the points part; 0 when none.")
            BigDecimal pointsRedeemed,
            @Schema(example = "5.00", description = "Bill value the points paid, in `currency`; 0 when none.")
            BigDecimal pointsValue,
            @Schema(example = "USD", description = "Currency of cashAmount and pointsValue.")
            String currency,
            @Schema(example = "8b2c3d4e-5f60-7182-93a4-b5c6d7e8f9a0", nullable = true,
                    description = "Ledger transaction id of the burn; null when there was no points part.")
            UUID redemptionTransactionId,
            @Schema(example = "false",
                    description = "True when this reference was already checked out: the original result is " +
                                  "returned and nothing moved.")
            boolean replayed
    ) {
        /** Back-compat constructor for the cash-only shape. */
        public GuestShopCheckoutResponse(UUID shopId, UUID merchantId, UUID loyaltyUserId, BigDecimal cashAmount,
                                         BigDecimal pointsEarned, BigDecimal walletBalanceAfter,
                                         UUID purchaseTransactionId) {
            this(shopId, merchantId, loyaltyUserId, cashAmount, pointsEarned, walletBalanceAfter,
                    purchaseTransactionId, BigDecimal.ZERO, BigDecimal.ZERO, null, null, false);
        }
    }

    // The till's balance lookup: what a customer can pay with points at this
    // shop, before the checkout. The phone rides the body so it stays out of
    // URL logs, as in the support lookup.
    @CustomerAtTill.PhoneOrPresenceCode
    public record TillBalanceRequest(
            @Schema(example = "+263771234567", nullable = true,
                    description = "Customer's phone number, any spelling the earn accepts. Required unless " +
                                  "`presenceCode` is sent; send exactly one of the two.")
            String phoneNumber,
            @Schema(example = "482913", nullable = true,
                    description = "The customer presence code, in place of `phoneNumber` (2026-12-09): the QR " +
                                  "payload scanned from the customer's InnBucks app, or the 6 digits they read " +
                                  "out. The lookup does not use the code up: the same till then sends it with " +
                                  "the checkout or burn. Required once the cell turns presence on.")
            @Size(max = 64) String presenceCode
    ) implements CustomerAtTill {
        /** The POS guide v2.6 shape: the customer named by phone. */
        public TillBalanceRequest(String phoneNumber) {
            this(phoneNumber, null);
        }
    }

    public record TillBalanceResponse(
            @Schema(example = "****4567", description = "The phone, last four digits only.")
            String phoneMasked,
            @Schema(example = "970", description = "Points the customer can spend: their MAIN wallet, the one a " +
                    "burn debits. One wallet per phone across every brand on the platform. Always 0 when " +
                    "`accountStatus` is NONE: what a phone earned at other brands is not shown here.")
            BigDecimal points,
            @Schema(example = "9.70", description = "The most those points can take off a bill here, in `currency`. " +
                    "Send it as the checkout's `pointsValue` to use them all; it never needs more points than " +
                    "the customer holds.")
            BigDecimal pointsValue,
            @Schema(example = "USD", description = "The shop's merchant currency.")
            String currency,
            @Schema(example = "100.0000", description = "The platform redemption rate: points per USD.")
            BigDecimal pointsPerUnit,
            @Schema(example = "ACTIVE", allowableValues = {"ACTIVE", "PENDING", "BLOCKED", "INACTIVE", "NONE"},
                    description = "The customer's account at this brand. NONE = never earned here (a points " +
                            "payment answers 404 until a sale here creates the account).")
            String accountStatus,
            @Schema(example = "true", description = "True only for ACTIVE. Otherwise take the bill in cash or card.")
            boolean canSpendHere
    ) {}

    // Loyalty enrolment is by phone number only — name/email/nationalId belong
    // to user-service. Loyalty validates the phone exists there before
    // creating its local LoyaltyUser projection.
    public record UserEnrolRequest(
            @Schema(example = "+263771234567", description = "Customer's phone number (E.164 format). Must exist in user-service.")
            @NotBlank String phoneNumber,
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Merchant this user is attached to (e.g. a cashier). Null for plain customer enrolment.")
            UUID merchantId,
            @Schema(example = "END_USER", allowableValues = {"END_USER", "MERCHANT_ADMIN", "MERCHANT_FINANCE", "TENANT_ADMIN", "PLATFORM_ADMIN", "AUDITOR"})
            LoyaltyUser.Role role
    ) {}

    public record UserResponse(UUID id, UUID tenantId, String phoneNumber,
                               String role, String status) {}

    public record WalletResponse(UUID id, UUID userId, String label, String type,
                                 String pocket, BigDecimal balance, LocalDate lockedUntil) {}

    public record SubWalletRequest(
            @Schema(example = "Holiday Savings", description = "Human-readable wallet label.")
            @NotBlank String label,
            @Schema(example = "SAVINGS", nullable = true, description = "Named pocket within the wallet for rule targeting.")
            String pocket,
            @Schema(example = "LOCKED", nullable = true, allowableValues = {"STANDARD", "LOCKED"},
                    description = "LOCKED wallets cannot be spent until lockedUntil.")
            String type,
            @Schema(example = "2025-12-31", nullable = true,
                    description = "Date until which the wallet is locked (LOCKED type only). ISO-8601 date.")
            LocalDate lockedUntil
    ) {}

    // merchantId is taken from the JWT for SHOP_ADMIN (who carry the claim) and from
    // the request body for MERCHANT_ADMIN (who do not). When both are absent the rule
    // is created as a tenant-wide global baseline. CallerDetails.resolveMerchantId
    // centralises the source-of-truth selection.
    public record RuleRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Merchant the rule applies to. Required for MERCHANT_ADMIN callers; " +
                                  "ignored when the JWT carries a merchantId (SHOP_ADMIN). Null/omitted " +
                                  "by TENANT_ADMIN+ creates a tenant-wide global rule.")
            UUID merchantId,
            @Schema(example = "PURCHASE")
            @NotNull TransactionType transactionType,
            @Schema(example = "1.000000", description = "Points awarded per 1 unit of currency spent. Must be positive "
                    + "and within the platform ceiling (loyalty.earn-rate.max-points-per-unit).")
            @NotNull @Positive BigDecimal pointsPerUnit,
            @Schema(example = "2.0000", nullable = true, description = "Multiplier applied on top of pointsPerUnit (e.g. 2x "
                    + "during a promo). When present must be positive and within the platform ceiling.")
            @Positive BigDecimal multiplier,
            @Schema(example = "500.0000", nullable = true, description = "Cap on points earnable in a single transaction.")
            @Positive BigDecimal maxPointsPerTxn,
            @Schema(example = "MAIN", nullable = true, description = "Target wallet pocket for earned points.")
            String pocket,
            @Schema(example = "2026-06-01T00:00:00Z", nullable = true, description = "When this rule becomes active (null = immediately).")
            Instant startsAt,
            @Schema(example = "2026-12-31T23:59:59Z", nullable = true, description = "When this rule expires (null = no expiry).")
            Instant endsAt,
            @Schema(example = "5.00", nullable = true,
                    description = "Earning floor: a transaction amount strictly below this earns ZERO points. " +
                                  "Null on a merchant rule inherits the global rule's floor; null everywhere = no floor.")
            BigDecimal minTransactionAmount,
            @Schema(nullable = true,
                    description = "Voucher-issue fee at rule level. InnBucks only (loyalty-fees:manage or " +
                                  "SUPER_ADMIN; anyone else gets 403 FEES_PLATFORM_ONLY). A fee schedule InnBucks " +
                                  "sets through /loyalty/fees beats it. Null = not configured at this level.")
            FeeModel feeIssued,
            @Schema(nullable = true,
                    description = "Voucher-redeem fee at rule level. InnBucks only, as feeIssued.")
            FeeModel feeRedeemed,
            @Schema(example = "30", nullable = true,
                    description = "Days from issue until a voucher expires (V45 — replaces the retired "
                            + "template's validityDays). On a GLOBAL rule this is the tenant STANDARD; on a "
                            + "merchant rule it overrides the standard for that merchant. Null = inherit; "
                            + "null everywhere = the platform default (365).")
            @Positive Integer voucherValidityDays,
            @Schema(nullable = true,
                    description = "Merchants of this brand where vouchers issued by THIS merchant must NOT be "
                            + "spent, despite the brand being BRAND-scoped (V72). Null or empty — the usual "
                            + "case — means every merchant of the brand. On a GLOBAL rule this is the tenant "
                            + "standard; on a merchant rule it overrides it. Ignored while the tenant is "
                            + "MERCHANT-scoped, since nothing is shared to exclude from.")
            java.util.List<UUID> voucherExcludedMerchantIds
    ) {
        /** Back-compat constructor for the pre-V72 shape (no brand exclusions). */
        public RuleRequest(UUID merchantId, TransactionType transactionType, BigDecimal pointsPerUnit,
                           BigDecimal multiplier, BigDecimal maxPointsPerTxn, String pocket,
                           Instant startsAt, Instant endsAt, BigDecimal minTransactionAmount,
                           FeeModel feeIssued, FeeModel feeRedeemed, Integer voucherValidityDays) {
            this(merchantId, transactionType, pointsPerUnit, multiplier, maxPointsPerTxn,
                    pocket, startsAt, endsAt, minTransactionAmount, feeIssued, feeRedeemed,
                    voucherValidityDays, null);
        }

        /** Back-compat constructor for the pre-V29 shape (no floor, no rule-level fees). */
        public RuleRequest(UUID merchantId, TransactionType transactionType, BigDecimal pointsPerUnit,
                           BigDecimal multiplier, BigDecimal maxPointsPerTxn, String pocket,
                           Instant startsAt, Instant endsAt) {
            this(merchantId, transactionType, pointsPerUnit, multiplier, maxPointsPerTxn,
                    pocket, startsAt, endsAt, null, null, null, (Integer) null);
        }

        /** Back-compat constructor for the pre-V45 shape (no voucher validity). */
        public RuleRequest(UUID merchantId, TransactionType transactionType, BigDecimal pointsPerUnit,
                           BigDecimal multiplier, BigDecimal maxPointsPerTxn, String pocket,
                           Instant startsAt, Instant endsAt, BigDecimal minTransactionAmount,
                           FeeModel feeIssued, FeeModel feeRedeemed) {
            this(merchantId, transactionType, pointsPerUnit, multiplier, maxPointsPerTxn,
                    pocket, startsAt, endsAt, minTransactionAmount, feeIssued, feeRedeemed, null);
        }
    }

    // merchantId follows the same rules as RuleRequest.
    public record CampaignRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Merchant the campaign applies to. See RuleRequest.merchantId for source selection.")
            UUID merchantId,
            @Schema(example = "Weekend 2x Points")
            @NotBlank @Size(max = 200) String name,
            @Schema(example = "2.0000", description = "Points multiplier during the campaign window. Must be positive "
                    + "and within the platform ceiling (loyalty.earn-rate.max-multiplier).")
            @NotNull @Positive BigDecimal multiplier,
            @Schema(example = "PURCHASE", nullable = true)
            TransactionType transactionType,
            @Schema(example = "2026-06-04T00:00:00Z")
            @NotNull Instant startsAt,
            @Schema(example = "2026-06-08T23:59:59Z")
            @NotNull Instant endsAt
    ) {}

    // merchantId from JWT (SHOP_ADMIN) or request body (MERCHANT_ADMIN); see CallerDetails.resolveMerchantId.
    // Recipient is identified by EITHER userId (registered customer) or assigneePhone
    // (unregistered — a PENDING LoyaltyUser is auto-created so points can accrue). Exactly one is required.
    public record TransactionRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Merchant the transaction posts against. Required when the caller's JWT " +
                                  "carries no merchantId claim (MERCHANT_ADMIN). Ignored otherwise.")
            UUID merchantId,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Loyalty user ID of the recipient. Mutually exclusive with assigneePhone; exactly one must be set.")
            UUID userId,
            @Schema(example = "+263771234567", nullable = true,
                    description = "Phone number of the recipient. If no LoyaltyUser exists yet, one is auto-created in PENDING status so points accrue against the phone until the customer registers.")
            String assigneePhone,
            @Schema(example = "PURCHASE", allowableValues = {"PURCHASE", "BILL_PAYMENT", "QR_PAY", "WALLET_TOPUP", "POINTS_PURCHASE",
                    "PROMO", "REFUND", "TRANSFER", "REDEMPTION", "ADJUSTMENT", "CARD_PAYMENT"})
            @NotNull TransactionType type,
            @Schema(example = "100.00", nullable = true,
                    description = "Transaction amount in the merchant's currency. Must be zero or positive " +
                                  "when supplied (a negative amount would mint points via a later reversal — OWASP A04). " +
                                  "Optional: omit it for types that don't accrue on a cash amount.")
            @PositiveOrZero(message = "amount must be zero or positive")
            BigDecimal amount,
            @Schema(example = "USD", nullable = true, description = "ISO 4217 currency code; defaults to the merchant's currency when omitted.")
            String currency,
            @Schema(example = "POS-20260504-0001", nullable = true,
                    description = "The till's receipt reference. REQUIRED for staff-posted PURCHASE / "
                                  + "CARD_PAYMENT earns (400 REFERENCE_REQUIRED without it) so every sale "
                                  + "earn reconciles against a receipt; optional for other types and for "
                                  + "the QR flow. Unique per merchant — a duplicate replays as 409 "
                                  + "DUPLICATE_REFERENCE rather than double-earning. At most 96 characters "
                                  + "(POS guide v2.4).")
            // At most 96 (FC-66): the column holds 100, and a longer value used to fail at the
            // insert and read back as a misleading "already being processed".
            @Size(max = 96) String reference
    ) {}

    public record TransactionResponse(UUID id, TransactionType type, BigDecimal amount,
                                      BigDecimal pointsDelta, BigDecimal balanceAfter,
                                      UUID ruleId, UUID campaignId, UUID shopId,
                                      // Attribution (additive, V32): which staff/customer account
                                      // created the row (null = server-side or legacy), and which
                                      // channel an EARN arrived through (TYPED_PHONE / QR_PRESENCE /
                                      // CHECKOUT_S2S; null for non-earn and legacy rows).
                                      UUID postedBy, com.innbucks.loyaltyservice.entity.EarnChannel channel,
                                      String reference, Instant createdAt,
                                      // Billing back-reference (additive, V33 / IN-9): the invoice
                                      // whose period covered this row. Null = not billed — either the
                                      // period isn't invoiced yet, or the merchant had no billable
                                      // voucher activity so no invoice was raised at all.
                                      UUID invoiceId,
                                      // Multi-currency (additive, V37). `currency` is the currency of
                                      // `amount` — always render the two together, never `amount`
                                      // alone. `baseAmount` is the USD value points were awarded on,
                                      // frozen at the rate in force when the row was written; null
                                      // means not known in USD (a pre-V37 non-USD row), never zero.
                                      String currency, BigDecimal baseAmount) {}

    // Sender (fromUserId) MUST be a registered LoyaltyUser — you can't spend a
    // pending balance. Recipient may be either a registered user (toUserId) or
    // an unregistered phone (toPhone); exactly one must be set.
    public record TransferRequest(
            @Schema(example = "11111111-2222-3333-4444-555555555555", description = "Sender's loyalty user ID.")
            @NotNull UUID fromUserId,
            @Schema(example = "66666666-7777-8888-9999-000000000000", nullable = true,
                    description = "Recipient's loyalty user ID. Mutually exclusive with toPhone.")
            UUID toUserId,
            @Schema(example = "+263771234567", nullable = true,
                    description = "Recipient's phone number. If no LoyaltyUser exists, a PENDING one is created — the gift becomes spendable once they register.")
            String toPhone,
            @Schema(example = "250.0000", description = "Points to transfer.")
            @Positive BigDecimal points,
            @Schema(example = "Birthday gift", nullable = true, maxLength = 100,
                    description = "Optional note, at most 100 characters (2026-12-14: it is stored as the "
                            + "reference of both ledger rows, which hold 100). Longer is 400 Validation failed, "
                            + "`data.reason`.")
            @Size(max = 100) String reason
    ) {}

    // merchantId from JWT (SHOP_ADMIN) or request body (MERCHANT_ADMIN); see CallerDetails.resolveMerchantId.
    public record RedemptionRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Merchant performing the redemption. Required for MERCHANT_ADMIN; ignored " +
                                  "when JWT carries merchantId.")
            UUID merchantId,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Loyalty user ID whose points are burned. Mutually exclusive with " +
                                  "assigneePhone; exactly one must be set (400 RECIPIENT_REQUIRED otherwise).")
            UUID userId,
            @Schema(example = "500.0000", nullable = true,
                    description = "Points to redeem. Provide EITHER this or `amount` (the currency value " +
                                  "to cover). When `amount` is given the server computes the points from the " +
                                  "platform redemption rate and this field is optional; if you send both, they " +
                                  "must agree at the current rate or the call is rejected (RATE_MISMATCH). " +
                                  "Prefer `amount` — it lets the platform, not the caller, decide a point's value.")
            @Positive BigDecimal points,
            @Schema(example = "Counter redemption by cashier", nullable = true)
            @Size(max = 1000) String reason,
            @Schema(example = "a3b9c1d2-1234-5678-9abc-def012345678", nullable = true,
                    description = "Idempotency key — a stable, caller-supplied reference for this logical " +
                                  "redemption (e.g. the booking id). A repeat redeem with the same " +
                                  "(merchant, reference) for the SAME customer replays the original instead of " +
                                  "debiting the wallet again, so a retry can't double-spend; the same reference " +
                                  "for a DIFFERENT customer, or one a customer or another shop's till posted, is 409 " +
                                  "DUPLICATE_REFERENCE. A CUSTOMER's reference is kept as their own " +
                                  "(`C:<loyalty user id>:<reference>`), never the merchant's. Omit for one-off " +
                                  "redemptions. At most 96 characters (POS guide v2.4).")
            @Size(max = 96) String reference,
            @Schema(example = "5.0000", nullable = true,
                    description = "Currency value to redeem (e.g. $5.00 off), expressed in `currency`. When " +
                                  "present the server converts it to USD, then to a whole-points debit at the " +
                                  "platform redemption rate — the correct direction for the model, since the " +
                                  "platform sets what a point is worth. Provide EITHER this or `points`.")
            @Positive BigDecimal amount,
            @Schema(example = "ZWG", nullable = true,
                    description = "ISO 4217 currency of `amount`, and the currency the redemption's value is " +
                                  "recorded in. Defaults to the merchant's currency when omitted. Must be in " +
                                  "the cell's supported set, and a non-USD currency needs an in-force exchange " +
                                  "rate (NO_FX_RATE otherwise).")
            String currency,
            @Schema(example = "+263771234567", nullable = true,
                    description = "Phone of the customer whose points are burned — what a till has when " +
                                  "the customer is standing at it. Mutually exclusive with userId; exactly " +
                                  "one must be set (a blank phone counts as absent). Resolved within the " +
                                  "X-Tenant-Id tenant, in any common spelling (0771234567, 771234567, " +
                                  "+263771234567). An unknown phone is 404 — a burn NEVER creates an " +
                                  "account — and an unparseable one is 400 BAD_PHONE. A CUSTOMER may only " +
                                  "name their own phone (403 NOT_WALLET_OWNER otherwise).")
            String assigneePhone,
            @Schema(example = "IBPC1.q2Vx0bT7kH4mN9pR1sW3yA", nullable = true,
                    description = "The customer presence code, in place of `userId` / `assigneePhone` " +
                                  "(2026-12-09): the QR payload scanned from the customer's InnBucks app, or " +
                                  "the 6 digits they read out. Till staff only (a CUSTOMER is 403 " +
                                  "PRESENCE_CODE_TILL_ONLY). Exactly one of the three must be set. Required for " +
                                  "a till once the cell turns presence on (400 PRESENCE_CODE_REQUIRED).")
            @Size(max = 64) String presenceCode
    ) {
        /**
         * The POS guide v2.6 canonical shape (account by {@code userId} or
         * {@code assigneePhone}, no presence code).
         */
        public RedemptionRequest(UUID merchantId, UUID userId, BigDecimal points, String reason,
                                 String reference, BigDecimal amount, String currency, String assigneePhone) {
            this(merchantId, userId, points, reason, reference, amount, currency, assigneePhone, null);
        }

        /** True when a presence code was sent. */
        public boolean hasPresenceCode() {
            return presenceCode != null && !presenceCode.isBlank();
        }

        /** This request with the customer named by phone and no presence code: what a code resolved to. */
        public RedemptionRequest withResolvedPhone(String phone) {
            return new RedemptionRequest(merchantId, null, points, reason, reference, amount, currency, phone, null);
        }

        /**
         * Back-compat constructor for callers built against the pre-rate,
         * points-only shape. New callers should prefer the full constructor and
         * pass {@code amount} to redeem by currency value.
         */
        public RedemptionRequest(UUID merchantId, UUID userId, BigDecimal points,
                                 String reason, String reference) {
            this(merchantId, userId, points, reason, reference, null, null, null, null);
        }

        /**
         * Back-compat constructor for callers built against the pre-multi-currency
         * shape (no {@code currency}). Omitting it means "the merchant's
         * currency", which is what those callers always meant.
         */
        public RedemptionRequest(UUID merchantId, UUID userId, BigDecimal points,
                                 String reason, String reference, BigDecimal amount) {
            this(merchantId, userId, points, reason, reference, amount, null, null, null);
        }

        /**
         * Back-compat constructor for callers built against the pre-phone
         * canonical shape (account addressed by {@code userId} only, with
         * {@code amount} and {@code currency}). Omitting the phone means "the
         * account is named by id", which is what those callers always meant.
         */
        public RedemptionRequest(UUID merchantId, UUID userId, BigDecimal points,
                                 String reason, String reference, BigDecimal amount, String currency) {
            this(merchantId, userId, points, reason, reference, amount, currency, null, null);
        }
    }

    /** Set a new platform redemption rate (SUPER_ADMIN only). Append-only + effective-dated. */
    public record RedemptionRateRequest(
            @Schema(example = "100.0000", description = "Points required to redeem one unit of currency. " +
                    "100 => 100 points buys $1 of value. Must be greater than zero.")
            @NotNull @Positive BigDecimal pointsPerUnit,
            @Schema(example = "USD", nullable = true, description = "ISO 4217 currency; defaults to USD.")
            String currency,
            @Schema(example = "2026-10-01T00:00:00Z", nullable = true,
                    description = "When the rate takes force (UTC). Omit for immediate; a future instant " +
                                  "schedules the change and the resolver ignores it until then.")
            Instant effectiveFrom,
            @Schema(example = "Launch rate", nullable = true, description = "Why this rate was set — shown in history.")
            @Size(max = 500) String note
    ) {}

    /** A single effective-dated redemption rate row. */
    public record RedemptionRateResponse(
            @Schema(example = "00000000-0000-0000-0000-000000000001") UUID id,
            @Schema(example = "100.0000") BigDecimal pointsPerUnit,
            @Schema(example = "USD") String currency,
            @Schema(example = "2026-10-01T00:00:00Z") Instant effectiveFrom,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Operator who set it; null for the seeded platform default.")
            UUID createdBy,
            @Schema(example = "Launch rate", nullable = true) String note,
            @Schema(example = "2026-09-01T14:30:00Z") Instant createdAt
    ) {
        public static RedemptionRateResponse of(com.innbucks.loyaltyservice.entity.RedemptionRate r) {
            return new RedemptionRateResponse(r.getId(), r.getPointsPerUnit(), r.getCurrency(),
                    r.getEffectiveFrom(), r.getCreatedBy(), r.getNote(), r.getCreatedAt());
        }
    }

    public record ExchangeRateRequest(
            @Schema(example = "ZWG", description = "Quote currency (ISO 4217). Must be in the cell's " +
                    "supported set and must NOT be the base (USD is 1 by definition).")
            @NotBlank String currency,
            @Schema(example = "26.700000", description = "Units of the quote currency per 1 USD. " +
                    "Must be greater than zero. A change beyond the sanity band vs the current rate is " +
                    "refused unless force=true with a note.")
            @NotNull @Positive BigDecimal ratePerUsd,
            @Schema(example = "2026-10-01T00:00:00Z", nullable = true,
                    description = "When the rate takes force (UTC). Omit for immediate; a future instant " +
                                  "schedules the change and the resolver ignores it until then.")
            Instant effectiveFrom,
            @Schema(example = "RBZ interbank 2026-09-02", nullable = true,
                    description = "Why this rate was set — shown in history. REQUIRED when force=true.")
            @Size(max = 500) String note,
            @Schema(example = "false", nullable = true,
                    description = "Set true (with a note) to push a rate through the sanity band deliberately.")
            Boolean force
    ) {}

    /** A single effective-dated FX rate row (USD base). */
    public record ExchangeRateResponse(
            @Schema(example = "7c9e6679-7425-40de-944b-e07fc1f90ae7") UUID id,
            @Schema(example = "3fa85f64-5717-4562-b3fc-2c963f66afa6", nullable = true,
                    description = "Null = a platform row (the inherited \"bank rate\" default); set = " +
                                  "that tenant's own override, which beats the platform rows for that " +
                                  "tenant.")
            UUID tenantId,
            @Schema(example = "ZWG") String currency,
            @Schema(example = "26.700000", nullable = true,
                    description = "Units of the quote currency per 1 USD. Null on a `cleared` row — "
                                  + "a revocation carries no rate.")
            BigDecimal ratePerUsd,
            @Schema(example = "false",
                    description = "True = this row REVOKED its scope's override rather than setting a "
                                  + "rate, so the scope falls back to the platform rate from "
                                  + "`effectiveFrom`. Only ever true on a tenant-scoped row.")
            boolean cleared,
            @Schema(example = "2026-10-01T00:00:00Z") Instant effectiveFrom,
            @Schema(example = "ADMIN", allowableValues = {"ADMIN", "FEED"},
                    description = "ADMIN = operator-entered (e.g. the daily RBZ figure); FEED = the " +
                                  "scheduled public-feed job (later phase).")
            String source,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Operator who set it; null for FEED rows.")
            UUID createdBy,
            @Schema(example = "RBZ interbank 2026-09-02", nullable = true) String note,
            @Schema(example = "2026-09-02T08:30:00Z") Instant createdAt
    ) {
        public static ExchangeRateResponse of(com.innbucks.loyaltyservice.entity.ExchangeRate r) {
            return new ExchangeRateResponse(r.getId(), r.getTenantId(), r.getCurrency(), r.getRatePerUsd(),
                    r.isCleared(),
                    r.getEffectiveFrom(), r.getSource() == null ? null : r.getSource().name(),
                    r.getCreatedBy(), r.getNote(), r.getCreatedAt());
        }
    }

    // merchantId from JWT (SHOP_ADMIN) or request body (MERCHANT_ADMIN); null means tenant-wide template.
    public record IssueVoucherRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Issuing merchant. Required for MERCHANT_ADMIN; ignored when JWT carries merchantId.")
            UUID merchantId,
            @Schema(example = "SINGLE_USE", nullable = true, allowableValues = {"SINGLE_USE"},
                    description = "Defaults to SINGLE_USE, which is now the only issuable type. "
                            + "`MULTI_USE` is RETIRED and refused with `MULTI_USE_RETIRED`: a voucher "
                            + "is worth its face value once in total — it holds that value as a balance "
                            + "that can be spent across several partial redemptions. Issue several "
                            + "vouchers instead.")
            Voucher.VoucherType voucherType,
            @Schema(example = "5.0000",
                    description = "The voucher's money face value — always an AMOUNT in `currency`. " +
                                  "Snapshotted onto the issued voucher and cannot be changed.")
            @NotNull @Positive BigDecimal value,
            @Schema(example = "USD", nullable = true,
                    description = "ISO 4217 currency of the face value. Defaults to the merchant's currency. " +
                                  "Must be on the cell's supported-currency allowlist and (for non-USD) have an " +
                                  "in-force exchange rate, or the issue is refused.")
            String currency,
            @Schema(example = "3", nullable = true,
                    description = "RETIRED — a voucher is spent by its balance (several partial uses until "
                                  + "it reaches zero), not a count of uses. Omit it, or send 1; any other value is "
                                  + "refused with USAGE_LIMIT_CONFLICT.")
            Integer usageLimit,
            @Schema(example = "+263771234567", nullable = true, description = "Recipient phone — used if assignedUserId is null.")
            String assigneePhone,
            @Schema(example = "Alice Moyo", nullable = true,
                    description = "Recipient's name. " + "At most 40 characters, with no link or web address (FC-82): it is printed in a message from InnBucks' own sender. Longer, or with a link, is 400 Validation failed naming the field.")
            @Size(max = 200) String assigneeName,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Loyalty user ID of the recipient. Takes priority over assigneePhone.")
            UUID assignedUserId,
            @Schema(example = "Tawanda Mpofu", nullable = true,
                    description = "Display name of the person the voucher is FROM (V46). Shown to the " +
                                  "recipient (\"Tawanda Mpofu sent you a voucher\") and echoed back on the " +
                                  "voucher. Presentation only — never an identity claim. " + "At most 40 characters, with no link or web address (FC-82): it is printed in a message from InnBucks' own sender. Longer, or with a link, is 400 Validation failed naming the field.")
            @Size(max = 200) String senderName,
            @Schema(example = "+263782608767", nullable = true,
                    description = "Sender's phone (V46) — the number of the person the voucher is FROM, " +
                                  "e.g. the customer standing at the till. Receives a WhatsApp/SMS " +
                                  "confirmation of the voucher, **including the code**. " +
                                  "NO DEFAULT: omit it and the voucher simply has no sender and no " +
                                  "confirmation is sent. It is never filled in from the caller's own " +
                                  "token — the issuing staff member is recorded separately as the issuer.")
            @Size(max = 32) String senderPhone,
            @Schema(example = "NONE", nullable = true, allowableValues = {"NONE"},
                    description = "LEGACY — delivery is always WhatsApp first with an SMS fallback, to the voucher's holder. This value never chose a route: EMAIL/PUSH/POS name channels the service cannot send, and SMS vs WHATSAPP describes a fixed order. OMIT IT and the voucher is delivered normally. The one value that still does something is NONE, which suppresses the send entirely (bulk stock, POS printing) — everything else is accepted and ignored.")
            Voucher.DeliveryChannel deliveryChannel,
            @Schema(example = "WINTER_PROMO_2026", nullable = true, description = "Campaign tag for reporting.")
            String campaignSource
    ) {
        /** Back-compat for callers built against the pre-V46 (no sender) shape. */
        public IssueVoucherRequest(UUID merchantId, Voucher.VoucherType voucherType,
                                   BigDecimal value, String currency, Integer usageLimit,
                                   String assigneePhone, String assigneeName, UUID assignedUserId,
                                   Voucher.DeliveryChannel deliveryChannel, String campaignSource) {
            this(merchantId, voucherType, value, currency, usageLimit,
                    assigneePhone, assigneeName, assignedUserId,
                    null, null, deliveryChannel, campaignSource);
        }
    }

    public record BulkIssueRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Issuing merchant. Required for MERCHANT_ADMIN; ignored when JWT carries merchantId.")
            UUID merchantId,
            @Schema(example = "SINGLE_USE", nullable = true, allowableValues = {"SINGLE_USE"},
                    description = "Applied to every voucher in the batch. Defaults to SINGLE_USE.")
            Voucher.VoucherType voucherType,
            @Schema(example = "5.0000",
                    description = "Per-voucher money face value applied to every voucher in the batch.")
            @NotNull @Positive BigDecimal value,
            @Schema(example = "USD", nullable = true,
                    description = "ISO 4217 currency of the face value. Defaults to the merchant's currency; " +
                                  "allowlist-validated, fail closed.")
            String currency,
            @Schema(example = "3", nullable = true,
                    description = "RETIRED — a voucher is spent by its balance, not a count of uses. "
                            + "Omit it, or send 1.")
            Integer usageLimit,
            @Schema(example = "100", description = "Number of vouchers to generate.")
            @Min(1) int quantity,
            @Schema(example = "WINTER_PROMO_2026", nullable = true)
            String campaign,
            @Schema(example = "NONE", nullable = true, allowableValues = {"NONE"},
                    description = "LEGACY — delivery is always WhatsApp first with an SMS fallback, to the voucher's holder. This value never chose a route: EMAIL/PUSH/POS name channels the service cannot send, and SMS vs WHATSAPP describes a fixed order. OMIT IT and the voucher is delivered normally. The one value that still does something is NONE, which suppresses the send entirely (bulk stock, POS printing) — everything else is accepted and ignored.")
            Voucher.DeliveryChannel deliveryChannel
    ) {}

    /**
     * Create a voucher PURCHASE ORDER (V47) — the same shape as
     * {@link IssueVoucherRequest} plus the payer's phone. Nothing is issued
     * yet: the order must be paid (EcoCash / InnBucks code / card via
     * payment-service, or cash confirmed by staff) and the voucher is minted
     * at confirmation.
     */
    public record PurchaseVoucherRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Issuing merchant. Required for MERCHANT_ADMIN; ignored when JWT carries merchantId.")
            UUID merchantId,
            @Schema(example = "SINGLE_USE", nullable = true, allowableValues = {"SINGLE_USE"})
            Voucher.VoucherType voucherType,
            @Schema(example = "5.0000", description = "The voucher's money face value — also the amount the payer is charged.")
            @NotNull @Positive BigDecimal value,
            @Schema(example = "USD", nullable = true,
                    description = "ISO 4217 currency of the face value AND of the payment. Defaults to the " +
                                  "merchant's currency; allowlist-validated, fail closed. Note the EcoCash rail " +
                                  "only collects USD/ZWG.")
            String currency,
            @Schema(example = "3", nullable = true,
                    description = "RETIRED — a voucher is spent by its balance, not a count of uses. "
                            + "Omit it, or send 1.")
            Integer usageLimit,
            @Schema(example = "+263786546765", nullable = true, description = "Recipient phone — used if assignedUserId is null.")
            String assigneePhone,
            @Schema(example = "Sedrick Nyanyiwa", nullable = true,
                    description = "Recipient's name. " + "At most 40 characters, with no link or web address (FC-82): it is printed in a message from InnBucks' own sender. Longer, or with a link, is 400 Validation failed naming the field.")
            @Size(max = 200) String assigneeName,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Loyalty user ID of the recipient. Takes priority over assigneePhone.")
            UUID assignedUserId,
            @Schema(example = "Tawanda Mpofu", nullable = true,
                    description = "Display name of the person the voucher is FROM (V46). " + "At most 40 characters, with no link or web address (FC-82): it is printed in a message from InnBucks' own sender. Longer, or with a link, is 400 Validation failed naming the field.")
            @Size(max = 200) String senderName,
            @Schema(example = "+263782608767", nullable = true,
                    description = "Sender's phone (V46) — the number of the person the voucher is FROM, " +
                                  "typically the customer paying at the till. Gets the WhatsApp/SMS " +
                                  "confirmation copy once the voucher is issued, and is the first " +
                                  "fallback for `payerPhone`. NO DEFAULT: it is never filled in from the " +
                                  "caller's own token, so an order created without it has no sender and " +
                                  "falls back to `assigneePhone` for the payment prompt.")
            @Size(max = 32) String senderPhone,
            @Schema(example = "+263782608767", nullable = true,
                    description = "The phone the payment instrument targets — the EcoCash PIN prompt goes " +
                                  "HERE. Falls back to `senderPhone`, then `assigneePhone`; refused " +
                                  "(`PAYER_PHONE_REQUIRED`) when all three are absent. On a gift, set " +
                                  "this or `senderPhone` to the BUYER: leaving both blank falls through " +
                                  "to the assignee and prompts the recipient to pay for their own gift.")
            @Size(max = 32) String payerPhone,
            @Schema(example = "NONE", nullable = true, allowableValues = {"NONE"},
                    description = "LEGACY — delivery is always WhatsApp first with an SMS fallback, to the voucher's holder. This value never chose a route: EMAIL/PUSH/POS name channels the service cannot send, and SMS vs WHATSAPP describes a fixed order. OMIT IT and the voucher is delivered normally. The one value that still does something is NONE, which suppresses the send entirely (bulk stock, POS printing) — everything else is accepted and ignored.")
            Voucher.DeliveryChannel deliveryChannel,
            @Schema(example = "WINTER_PROMO_2026", nullable = true)
            String campaignSource
    ) {}

    /**
     * A voucher purchase order's state (V47). {@code voucher} is null until
     * the order is PAID; the console polls this until it appears. An order
     * past its {@code expiresAt} while still unpaid reports EXPIRED (lazy).
     */
    public record VoucherPurchaseOrderResponse(
            @Schema(example = "VCH-4F9A1C22B7D3",
                    description = "The order handle to pass to POST /payments as orderType=LOYALTY_VOUCHER + orderRef.")
            String orderRef,
            @Schema(example = "PENDING_PAYMENT", allowableValues = {"PENDING_PAYMENT", "PAID", "EXPIRED", "CANCELLED"})
            String status,
            BigDecimal amount, String currency,
            @Schema(example = "+263782608767") String payerPhone,
            Instant expiresAt,
            @Schema(example = "GATEWAY", nullable = true, allowableValues = {"GATEWAY", "CASH", "CARD_POS"},
                    description = "GATEWAY = EcoCash / InnBucks / online card via payment-service; CASH = "
                            + "cash confirmed by staff; CARD_POS = a card swiped on the till's own card "
                            + "machine, confirmed by staff (V54).")
            String paidVia,
            Instant paidAt,
            @Schema(nullable = true, description = "The issued voucher — present once status is PAID.")
            VoucherResponse voucher,
            @Schema(example = "2026-09-30T10:12:00Z", nullable = true,
                    description = "While this lies in the future, an EcoCash / InnBucks / card payment started "
                            + "for this order may still be completed by the customer, and "
                            + "confirm-cash is refused (409 ELECTRONIC_PAYMENT_PENDING). Show it as a "
                            + "countdown before offering cash. Null = no electronic payment was started.")
            Instant electronicPaymentUntil,
            @Schema(example = "A1B2C3", nullable = true,
                    description = "The approval code from the card machine slip, present only when "
                            + "paidVia is CARD_POS (V54).")
            String cardApprovalCode
    ) {}

    /**
     * Confirm a card swiped on the till's own card machine (V54). The approval
     * code is validated in the service so every refusal carries its domain code.
     */
    public record ConfirmCardPaymentRequest(
            @Schema(example = "A1B2C3", requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "The approval (authorisation) code printed on the card machine slip: 4 to 12 "
                            + "letters or digits. Required — it is what reconciles the voucher against the "
                            + "bank's card settlement.")
            @Size(max = 32) String approvalCode,
            @Schema(example = "4242", nullable = true,
                    description = "Optional last four digits of the card, for disputes. Never send the full "
                            + "card number.")
            @Size(max = 8) String last4
    ) {}

    /**
     * The one voucher shape, served identically on every surface — staff list,
     * customer wallet AND the unauthenticated {@code /loyalty/public/**} staging
     * endpoints (owner decision, 2026-09-18: no per-audience redaction; the
     * public surface already returns the redeemable code itself, and
     * {@code loyalty.public-test.enabled=false} remains the production control).
     *
     * <p>Three distinct people can appear on one voucher, and the console must
     * not conflate them: the ASSIGNEE (who holds/receives it), the SENDER (who
     * it is a gift from — V46 presentation fact, from the request body, never a
     * JWT), and the ISSUER (the staff member whose JWT performed the API call —
     * audit fact). A cashier keying in a gift between two customers appears
     * only as the issuer.
     */
    public record VoucherResponse(UUID id,
                                  @Schema(example = "4829137605128368", description = "The redeemable code, RAW "
                                          + "and as a STRING — never parse it as a number (16 digits exceed "
                                          + "JavaScript's exact-integer range). Show it to people grouped in "
                                          + "fours: 4829 1376 0512 8368. Legacy vouchers carry a 12-character "
                                          + "uppercase code instead; group those the same way.")
                                  String code,
                                  String status,
                                  // SINGLE_USE or MULTI_USE (V45). Null only on legacy rows the
                                  // migration backfill could not resolve.
                                  String voucherType,
                                  // Where it lives: issuing merchant, outlet (null for
                                  // merchant-level issuance), bulk batch + campaign label
                                  // (both null outside bulk/campaign stock).
                                  UUID merchantId, UUID shopId,
                                  UUID batchId, String campaignSource,
                                  // The holder. Name is what the list row / wallet shows;
                                  // all null on unassigned bulk stock.
                                  UUID assignedUserId,
                                  String assigneePhone, String assigneeName,
                                  // Who the voucher is FROM (V46) — display identity for the wallet
                                  // ("From Tawanda Mpofu"). Both null on bulk stock and pre-V46 rows.
                                  String senderName, String senderPhone,
                                  // Who performed the issuing API call, from their JWT — the shop
                                  // staff member, NOT the sender. All null for pre-migration or
                                  // system-issued rows.
                                  UUID issuerUserId, String issuerPhone, String issuerEmail,
                                  // 1 while the voucher can still be used, 0 once spent. Money
                                  // left is `remainingBalance` (V61) — a partial use leaves this at 1.
                                  int usesRemaining,
                                  // The voucher's money face value, frozen at issuance. Always an
                                  // AMOUNT in `currency` — value types are retired (V45).
                                  BigDecimal value, String currency,
                                  // Multi-currency liability (V38): the USD worth of `value`, frozen
                                  // at the rate in force when the voucher was ISSUED. Null only on
                                  // legacy non-AMOUNT / pre-V38 rows — never zero. Display uses
                                  // `value` + `currency`; this is for liability reporting.
                                  BigDecimal baseValue,
                                  // Lifecycle, all UTC instants. deliveredAt = dispatch to the
                                  // holder's phone was ATTEMPTED (V48 — not a receipt); viewedAt /
                                  // redeemedAt / transferredAt null until that event happens.
                                  Instant issuedAt, Instant deliveredAt, Instant viewedAt,
                                  Instant redeemedAt, Instant transferredAt, Instant expiresAt,
                                  // Single-hop transfer provenance (V34): the assignee the voucher
                                  // moved AWAY from. Null until transferred.
                                  UUID transferredFromUserId, String transferredFromPhone,
                                  // V61: every voucher is a balance voucher. Appended last so the
                                  // positional list above is unchanged.
                                  @Schema(example = "30.0000", nullable = true, description = "What is left to "
                                          + "spend, in `currency`. Equals `value` until the first use; 0 once "
                                          + "fully redeemed (status REDEEMED). Null only on a legacy non-money "
                                          + "voucher, which is spent whole.")
                                  BigDecimal remainingBalance,
                                  // The loyalty program (tenant) the voucher belongs to: the
                                  // X-Tenant-Id a holder sends to redeem or transfer it. Appended
                                  // last, like remainingBalance.
                                  @Schema(example = "0a571c1c-7c75-4000-a000-000000000001",
                                          description = "The loyalty program the voucher belongs to. Send it "
                                                  + "as `X-Tenant-Id` to redeem or transfer this voucher.")
                                  UUID tenantId,
                                  // Where it may be spent (V72). Appended last, like tenantId.
                                  @Schema(example = "BRAND", nullable = true,
                                          description = "MERCHANT — this voucher is spent only at the "
                                                  + "merchant that issued it. BRAND — at every merchant of "
                                                  + "its brand, less that merchant's own exclusions. Frozen "
                                                  + "when the voucher was issued, so it never changes under "
                                                  + "the holder. Show it beside the merchant name: a till "
                                                  + "listing a customer's vouchers cannot otherwise tell "
                                                  + "which of them it may accept.")
                                  String redeemScope,
                                  // FC-79 (owner decision 2026-12-08). Appended last; absent
                                  // from the JSON unless set, so no response gains a key.
                                  @com.fasterxml.jackson.annotation.JsonInclude(
                                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                  @Schema(example = "8368", nullable = true,
                                          description = "Present only on a PARTNER voucher whose code this caller "
                                                  + "may not see (`code` is then null), and only for that "
                                                  + "voucher's own merchant's MERCHANT_ADMIN and SHOP_ADMIN: the "
                                                  + "code's last 4 characters, to tell the customer's vouchers "
                                                  + "apart on a support call. Only SUPER_ADMIN and the holder, on "
                                                  + "their own customer session, see a partner voucher's whole "
                                                  + "code; everyone else gets neither. Absent from every other "
                                                  + "response.")
                                  String codeLast4,
                                  // 2026-12-14. Appended last; absent from the JSON unless set.
                                  @com.fasterxml.jackson.annotation.JsonInclude(
                                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                  @Schema(example = "PARTNER", nullable = true, allowableValues = {"PARTNER"},
                                          description = "PARTNER — this voucher is spent only through the partner "
                                                  + "service it was bought on, never at a till or in this app: "
                                                  + "show it without a redeem button. An in-app redeem of it by "
                                                  + "its holder answers 409 PARTNER_VOUCHER. Set only for the "
                                                  + "callers who see a partner voucher's whole code (its holder on "
                                                  + "their own customer session, and SUPER_ADMIN); absent on every "
                                                  + "other voucher and for every other caller, tills included.")
                                  String redeemableIn) {

        /** The component list before {@code redeemableIn} — kept so callers
         *  built against it compile; an ordinary voucher (null). */
        public VoucherResponse(UUID id, String code, String status, String voucherType,
                               UUID merchantId, UUID shopId, UUID batchId, String campaignSource,
                               UUID assignedUserId, String assigneePhone, String assigneeName,
                               String senderName, String senderPhone,
                               UUID issuerUserId, String issuerPhone, String issuerEmail,
                               int usesRemaining, BigDecimal value, String currency, BigDecimal baseValue,
                               Instant issuedAt, Instant deliveredAt, Instant viewedAt,
                               Instant redeemedAt, Instant transferredAt, Instant expiresAt,
                               UUID transferredFromUserId, String transferredFromPhone,
                               BigDecimal remainingBalance, UUID tenantId, String redeemScope,
                               String codeLast4) {
            this(id, code, status, voucherType, merchantId, shopId, batchId, campaignSource,
                    assignedUserId, assigneePhone, assigneeName, senderName, senderPhone,
                    issuerUserId, issuerPhone, issuerEmail, usesRemaining, value, currency, baseValue,
                    issuedAt, deliveredAt, viewedAt, redeemedAt, transferredAt, expiresAt,
                    transferredFromUserId, transferredFromPhone, remainingBalance, tenantId, redeemScope,
                    codeLast4, null);
        }

        /** The component list before {@code codeLast4} — kept so callers built
         *  against it compile; no last 4 (null). */
        public VoucherResponse(UUID id, String code, String status, String voucherType,
                               UUID merchantId, UUID shopId, UUID batchId, String campaignSource,
                               UUID assignedUserId, String assigneePhone, String assigneeName,
                               String senderName, String senderPhone,
                               UUID issuerUserId, String issuerPhone, String issuerEmail,
                               int usesRemaining, BigDecimal value, String currency, BigDecimal baseValue,
                               Instant issuedAt, Instant deliveredAt, Instant viewedAt,
                               Instant redeemedAt, Instant transferredAt, Instant expiresAt,
                               UUID transferredFromUserId, String transferredFromPhone,
                               BigDecimal remainingBalance, UUID tenantId, String redeemScope) {
            this(id, code, status, voucherType, merchantId, shopId, batchId, campaignSource,
                    assignedUserId, assigneePhone, assigneeName, senderName, senderPhone,
                    issuerUserId, issuerPhone, issuerEmail, usesRemaining, value, currency, baseValue,
                    issuedAt, deliveredAt, viewedAt, redeemedAt, transferredAt, expiresAt,
                    transferredFromUserId, transferredFromPhone, remainingBalance, tenantId, redeemScope,
                    null);
        }

        /** The component list before {@code tenantId} — kept so callers built
         *  against it compile; the tenant reads as unknown (null). */
        public VoucherResponse(UUID id, String code, String status, String voucherType,
                               UUID merchantId, UUID shopId, UUID batchId, String campaignSource,
                               UUID assignedUserId, String assigneePhone, String assigneeName,
                               String senderName, String senderPhone,
                               UUID issuerUserId, String issuerPhone, String issuerEmail,
                               int usesRemaining, BigDecimal value, String currency, BigDecimal baseValue,
                               Instant issuedAt, Instant deliveredAt, Instant viewedAt,
                               Instant redeemedAt, Instant transferredAt, Instant expiresAt,
                               UUID transferredFromUserId, String transferredFromPhone,
                               BigDecimal remainingBalance) {
            this(id, code, status, voucherType, merchantId, shopId, batchId, campaignSource,
                    assignedUserId, assigneePhone, assigneeName, senderName, senderPhone,
                    issuerUserId, issuerPhone, issuerEmail, usesRemaining, value, currency, baseValue,
                    issuedAt, deliveredAt, viewedAt, redeemedAt, transferredAt, expiresAt,
                    transferredFromUserId, transferredFromPhone, remainingBalance, null, null);
        }

        /** The pre-V61 component list (no {@code remainingBalance}) — kept so callers
         *  built against it compile; the balance reads as unknown (null). */
        public VoucherResponse(UUID id, String code, String status, String voucherType,
                               UUID merchantId, UUID shopId, UUID batchId, String campaignSource,
                               UUID assignedUserId, String assigneePhone, String assigneeName,
                               String senderName, String senderPhone,
                               UUID issuerUserId, String issuerPhone, String issuerEmail,
                               int usesRemaining, BigDecimal value, String currency, BigDecimal baseValue,
                               Instant issuedAt, Instant deliveredAt, Instant viewedAt,
                               Instant redeemedAt, Instant transferredAt, Instant expiresAt,
                               UUID transferredFromUserId, String transferredFromPhone) {
            this(id, code, status, voucherType, merchantId, shopId, batchId, campaignSource,
                    assignedUserId, assigneePhone, assigneeName, senderName, senderPhone,
                    issuerUserId, issuerPhone, issuerEmail, usesRemaining, value, currency, baseValue,
                    issuedAt, deliveredAt, viewedAt, redeemedAt, transferredAt, expiresAt,
                    transferredFromUserId, transferredFromPhone, null, null, null);
        }

        /** Copy with the {@code code} nulled out — for views where the caller must
         *  not see the redeemable code (e.g. the sender's view of a transfer they
         *  just made, after the code has been rotated to the recipient). Lives on
         *  the record so the positional component list is spelled in ONE file.
         *  {@code codeLast4} is kept: it is set only where a partner voucher's
         *  code was already withheld (FC-79). */
        public VoucherResponse withoutCode() {
            return withCode(null, codeLast4);
        }

        /** {@link #withoutCode()} with {@code codeLast4} dropped too, for the
         *  till's view (SHOP_USER and POS keys): what a till reads stays exactly
         *  as POS guide v2.4 documents it, and a till cannot take a partner
         *  voucher anyway. */
        public VoucherResponse withoutCodeOrLast4() {
            return withCode(null, null);
        }

        /** The same voucher without {@code codeLast4}: a caller who is not the
         *  partner merchant's own staff gets no part of a withheld code (FC-79). */
        public VoucherResponse withoutLast4() {
            return codeLast4 == null ? this : withCode(code, null);
        }

        private VoucherResponse withCode(String newCode, String newCodeLast4) {
            return new VoucherResponse(id, newCode, status, voucherType,
                    merchantId, shopId, batchId, campaignSource,
                    assignedUserId, assigneePhone, assigneeName,
                    senderName, senderPhone,
                    issuerUserId, issuerPhone, issuerEmail,
                    usesRemaining, value, currency, baseValue,
                    issuedAt, deliveredAt, viewedAt, redeemedAt, transferredAt, expiresAt,
                    transferredFromUserId, transferredFromPhone, remainingBalance, tenantId,
                    redeemScope, newCodeLast4, redeemableIn);
        }
    }

    /**
     * Hand a voucher to another customer. SINGLE HOP — see
     * {@code VoucherService.transfer}: the recipient becomes the new holder and
     * cannot pass it on again.
     *
     * <p>Recipient is either a registered {@code toUserId} or a {@code toPhone}
     * (auto-enrolled PENDING if unknown) — exactly one, same rule as the points
     * {@link TransferRequest}. The sender is not a field: it is the voucher's
     * current assignee, and the caller must be them.
     */
    public record VoucherTransferRequest(
            @Schema(example = "66666666-7777-8888-9999-000000000000", nullable = true,
                    description = "Recipient's loyalty user ID. Mutually exclusive with toPhone.")
            UUID toUserId,
            @Schema(example = "+263771234567", nullable = true,
                    description = "Recipient's phone number: a mobile number of this cell's country "
                                + "(400 RECIPIENT_NOT_LOCAL_MOBILE otherwise, 2026-12-16). If no LoyaltyUser "
                                + "exists, a PENDING one is "
                                + "created — the voucher becomes redeemable once they register.")
            String toPhone,
            @Schema(example = "Passing this on to my sister", nullable = true, maxLength = 200,
                    description = "Optional, at most 200 characters. Accepted for compatibility and NOT "
                            + "stored or sent anywhere: the recipient's message and the voucher do not carry "
                            + "it. Don't promise the sender it reaches anyone.")
            @Size(max = 200) String note
    ) {}

    // merchantId from JWT (SHOP_ADMIN) or request body (MERCHANT_ADMIN); see CallerDetails.resolveMerchantId.
    public record RedeemVoucherRequest(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Merchant performing the redemption. Required for MERCHANT_ADMIN.")
            UUID merchantId,
            @Schema(example = "4829137605128368", maxLength = 64,
                    description = "Voucher redemption code from the customer, as a STRING. New vouchers carry "
                            + "16 digits, never starting with 0 (e.g. 4829137605128368), shown to people "
                            + "grouped in fours (4829 1376 0512 8368); vouchers issued before that change keep "
                            + "their 12-character uppercase code and stay valid, so accept both. Send it as typed "
                            + "— spaces and hyphens are ignored and letters are upper-cased before lookup. Never "
                            + "parse it as a number: 16 digits exceed JavaScript's exact-integer range. Do NOT "
                            + "validate for a `VCH-` prefix, which is the format of a voucher PURCHASE ORDER "
                            + "reference, a different identifier.")
            @NotBlank @Size(max = 64, message = "code must be at most 64 characters") String code,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Optional, and recorded as a CLAIM only. The account whose status is "
                            + "checked (blocked / registration) is resolved from the voucher's own holder, "
                            + "never from this field — sending it cannot relax a refusal and omitting it "
                            + "cannot skip one.")
            UUID userId,
            // The three fields below are written verbatim into fixed-width
            // columns (voucher_redemptions.outlet_code VARCHAR(80),
            // device_fingerprint VARCHAR(128), ip_address VARCHAR(64); the
            // fraud_attempts twins match). Without these bounds an over-long
            // value is caught nowhere until the INSERT, which surfaces as a 500
            // on a redemption that was otherwise perfectly legitimate — and
            // rolls the burn back with it, so the customer is told the server
            // broke rather than that their client sent too much. Keep each
            // @Size in lock-step with its column.
            @Schema(example = "WESTGATE", nullable = true, maxLength = 80,
                    description = "Outlet code within the merchant. At most 80 characters.")
            @Size(max = 80, message = "outletCode must be at most 80 characters")
            String outletCode,
            @Schema(example = "abc123def456", nullable = true, maxLength = 128,
                    description = "Device fingerprint for fraud detection. At most 128 characters.")
            @Size(max = 128, message = "deviceFingerprint must be at most 128 characters")
            String deviceFingerprint,
            @Schema(example = "192.168.1.100", nullable = true, maxLength = 64)
            @Size(max = 64, message = "ipAddress must be at most 64 characters")
            String ipAddress,
            // V61 — every voucher is a balance voucher.
            @Schema(example = "20.00", nullable = true,
                    description = "REQUIRED of a till (a POS key, shop staff or a merchant admin); optional "
                            + "only for a CUSTOMER redeeming their own voucher in the app. How much of the "
                            + "bill to pay with the voucher, in the voucher's currency, at most two decimal "
                            + "places. To spend a voucher in one go, send the bill total: more than the "
                            + "voucher has left is never refused — what is left is applied, and the response "
                            + "says how much (`value`) and that nothing remains. Omitting it used to mean "
                            + "'spend the whole balance', which consumed a USD 50 voucher on a USD 20 sale.")
            @Positive(message = "amount must be greater than zero")
            BigDecimal amount,
            // Bounded by voucher_redemptions.reference VARCHAR(100); keep in lock-step.
            @Schema(example = "TILL3-RCPT-88412", nullable = true, maxLength = 100,
                    description = "REQUIRED of a till (a POS key, shop staff or a merchant admin); optional "
                            + "only for a CUSTOMER redeeming their own voucher in the app. Idempotency key "
                            + "for this use, unique per merchant — e.g. the till's "
                            + "receipt number. Without one every call is a NEW use, so a retry after a "
                            + "timeout spends the voucher twice. "
                            + "A retry with the same reference for the same voucher, from the till "
                            + "that made the use (the same key or login, or another of the same shop), returns the "
                            + "ORIGINAL result with `replayed: true` and spends nothing again, even after the "
                            + "voucher is fully used; the same reference on a different voucher, or on a use a "
                            + "customer or another shop made, is 409 DUPLICATE_REFERENCE. A CUSTOMER's reference "
                            + "is kept as their own (`C:<loyalty account id>:<reference>`), never the merchant's.")
            @Size(max = 100, message = "reference must be at most 100 characters")
            String reference,
            // Checked against the voucher, never stored: the use is recorded in
            // the voucher's own currency, which is the only one it can be in.
            @Schema(example = "USD", nullable = true, pattern = "^[A-Za-z]{3}$",
                    description = "REQUIRED of a till (a POS key, shop staff or a merchant admin); optional "
                            + "only for a CUSTOMER redeeming their own voucher in the app. The currency of "
                            + "the bill, as a 3-letter code (any letter case). "
                            + "When it differs from the voucher's currency the redemption is refused with "
                            + "400 CURRENCY_MISMATCH (`data.currency` is the voucher's) and nothing is spent. "
                            + "It is the ONLY thing that check can compare against: omitted, a ZWG voucher "
                            + "is spent against a USD bill. Not checked on a replayed "
                            + "`reference`: a replay only reports a use that already happened.")
            @Pattern(regexp = "^\\s*$|^\\s*[A-Za-z]{3}\\s*$",
                    message = "must be a 3-letter currency code, e.g. USD")
            String currency
    ) {

        /** The pre-V61 shape: no amount (spend the whole balance), no reference. */
        public RedeemVoucherRequest(UUID merchantId, String code, UUID userId, String outletCode,
                                    String deviceFingerprint, String ipAddress) {
            this(merchantId, code, userId, outletCode, deviceFingerprint, ipAddress, null, null);
        }

        /** The V61 shape, before the bill's currency could be sent: nothing is checked. */
        public RedeemVoucherRequest(UUID merchantId, String code, UUID userId, String outletCode,
                                    String deviceFingerprint, String ipAddress, BigDecimal amount,
                                    String reference) {
            this(merchantId, code, userId, outletCode, deviceFingerprint, ipAddress, amount, reference, null);
        }
    }

    /**
     * One voucher use. {@code value} is the money taken off THIS bill — the
     * requested amount, capped at what the voucher had left; for a voucher spent
     * in one go, its face value, exactly as before (V61). {@code status} is
     * PARTIALLY_USED while {@code remainingBalance} is above zero and REDEEMED
     * when it reaches zero.
     */
    public record RedemptionResponse(UUID redemptionId, UUID voucherId,
                                     @Schema(example = "PARTIALLY_USED",
                                             description = "PARTIALLY_USED while a balance remains, REDEEMED "
                                                     + "once it is spent.")
                                     String status,
                                     @Schema(example = "1", description = "1 while the voucher can still be "
                                             + "used, 0 once it is spent.")
                                     int usesRemaining,
                                     @Schema(example = "20.0000", description = "Money taken off this bill by "
                                             + "this use, in `currency` — the amount asked for, or what was "
                                             + "left when that was less.")
                                     BigDecimal value,
                                     Instant redeemedAt,
                                     @Schema(example = "30.0000", nullable = true, description = "What the "
                                             + "voucher has left after this use. Null only on a legacy non-money "
                                             + "voucher.")
                                     BigDecimal remainingBalance,
                                     @Schema(example = "USD") String currency,
                                     @Schema(example = "TILL3-RCPT-88412", nullable = true) String reference,
                                     @Schema(example = "false", description = "True when this is the stored "
                                             + "result of an earlier call with the same reference — nothing "
                                             + "was spent this time.")
                                     boolean replayed) {

        /** The pre-V61 component list — kept so callers built against it compile. */
        public RedemptionResponse(UUID redemptionId, UUID voucherId, String status,
                                  int usesRemaining, BigDecimal value, Instant redeemedAt) {
            this(redemptionId, voucherId, status, usesRemaining, value, redeemedAt, null, null, null, false);
        }
    }

    public record QrIssueRequest(
            @Schema(example = "MERCHANT", allowableValues = {"MERCHANT", "USER"})
            @NotNull com.innbucks.loyaltyservice.entity.QrToken.SourceType sourceType,
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", description = "ID of the merchant or user generating the QR.")
            @NotNull UUID sourceId,
            @Schema(example = "QR_PAY", allowableValues = {"QR_PAY", "PURCHASE"})
            @NotNull TransactionType transactionType,
            @Schema(example = "50.00", nullable = true, description = "Pre-encoded amount (optional — for fixed-amount QRs).")
            BigDecimal amount,
            @Schema(example = "USD", nullable = true, description = "ISO 4217 currency code; defaults to the cell's configured currency (innbucks.currency) when omitted — never to the merchant's. Must be in the cell's supported-currency allowlist or the issue is refused with UNSUPPORTED_CURRENCY.")
            String currency,
            @Schema(example = "300", nullable = true, description = "Token TTL in seconds. Defaults to the cell's "
                    + "`loyalty.qr.ttl-seconds` (300, 5 minutes). A value under 30 is raised to 30, never refused. "
                    + "Above `loyalty.qr-limits.max-ttl-seconds` (900, 15 minutes) it is lowered to 900, never refused: "
                    + "always for a customer's transfer QR, and for a staff-issued QR only when the host enforces the "
                    + "till limits (watch mode by default, which lowers nothing). Keep it short, since a merchant QR "
                    + "can be scanned until it expires.")
            Integer ttlSeconds
    ) {}

    public record QrPayload(String token, String signature, String tenantId,
                            String sourceType, String sourceId, String transactionType,
                            Instant expiresAt) {}

    public record QrConsumeRequest(
            @Schema(example = "qr_2026_e8f7c4d2a1b3", description = "Token from the scanned QR payload.")
            @NotBlank String token,
            @Schema(example = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2",
                    description = "HMAC-SHA256 signature from the QR payload.")
            @NotBlank String signature,
            @Schema(example = "11111111-2222-3333-4444-555555555555", nullable = true,
                    description = "Optional on a customer session: leave it out and the account is the one on "
                            + "the session's own phone in this QR's loyalty program, created on the first scan "
                            + "if the customer has never used that program (2026-12-14). When sent it must be "
                            + "the caller's own account (403 NOT_WALLET_OWNER otherwise). Required for any "
                            + "other session (400 Validation failed, `data.userId`).")
            UUID userId,
            @Schema(example = "POS-20260504-0042", nullable = true,
                    description = "Your own note for this scan. It is stored as `C:<your loyalty user id>:<value>` "
                            + "(over 61 characters, `C:<id>:#` and its SHA-256), never as the merchant's "
                            + "receipt reference, and a second scan with the same value is 409 DUPLICATE_REFERENCE.")
            String reference
    ) {}

    /**
     * {@code POST /loyalty/qr/status} body. The token rides the BODY, never a
     * URL: it is a consumable credential, and URLs are logged by nginx, the
     * gateway and the browser.
     */
    public record QrStatusRequest(
            @Schema(example = "qr_2026_e8f7c4d2a1b3",
                    description = "The `token` from the QR payload returned by POST /loyalty/qr/issue.")
            @NotBlank @Size(max = 64) String token
    ) {}

    /** Where a QR token is in its life. CONSUMED wins over EXPIRED: a token
     *  scanned in time stays CONSUMED after its TTL passes. */
    public enum QrStatus { PENDING, CONSUMED, EXPIRED }

    public record QrStatusResponse(
            @Schema(example = "CONSUMED", allowableValues = {"PENDING", "CONSUMED", "EXPIRED"},
                    description = "PENDING — not scanned yet and still inside its TTL; CONSUMED — scanned "
                            + "(single-use, so it can never be scanned again); EXPIRED — its TTL passed "
                            + "unscanned. Issue a fresh QR for anything but PENDING.")
            QrStatus status,
            @Schema(example = "2026-05-04T11:05:00Z")
            Instant expiresAt,
            @Schema(example = "2026-05-04T11:02:00Z", nullable = true,
                    description = "When it was scanned. Null unless CONSUMED.")
            Instant consumedAt,
            @Schema(example = "44444444-5555-6666-7777-888888888888", nullable = true,
                    description = "The earn ledger row a MERCHANT QR produced (it carries the issuing "
                            + "till's shopId). Null for a P2P transfer QR, an unscanned QR, and QRs "
                            + "consumed before this was recorded.")
            UUID transactionId,
            @Schema(example = "200.0000", nullable = true,
                    description = "Points the scan credited (the earn's points, or the points a transfer "
                            + "QR moved). Null when not consumed or not recorded — never read it as zero.")
            BigDecimal pointsAwarded
    ) {}

    public record InvoiceResponse(UUID id, String invoiceNumber, UUID merchantId,
                                  LocalDate periodStart, LocalDate periodEnd,
                                  BigDecimal pointsIssued, BigDecimal pointsRedeemed,
                                  long vouchersIssued,
                                  @Schema(description = "Voucher USES billed in the period (V61): a balance "
                                          + "voucher used three times is three; one spent in one go is one.")
                                  long vouchersRedeemed,
                                  BigDecimal totalAmount, String currency, String status,
                                  Instant paidAt) {}

    public record OperatorDashboard(long totalTenants, long activeMerchants,
                                    long transactionsToday, long vouchersIssuedToday,
                                    @Schema(description = "Vouchers FULLY redeemed today (balance reached "
                                            + "zero). A partial use of a balance voucher is not counted here.")
                                    long vouchersRedeemedToday, BigDecimal pointsIssuedToday,
                                    BigDecimal pointsRedeemedToday, long fraudAttempts24h,
                                    long invoicesPending, long invoicesPaid,
                                    long expiringIn7Days, long expiringIn30Days) {}

    public record TenantDashboard(UUID tenantId, long merchants, long activeCampaigns,
                                  long vouchersOutstanding, long vouchersExpired,
                                  BigDecimal totalWalletBalance,
                                  long invoicesPending) {}

    public record MerchantDashboard(UUID merchantId,
                                    @Schema(description = "Successful voucher USES at the merchant today, "
                                            + "partial uses of a balance voucher included.")
                                    long redemptionsToday,
                                    long vouchersIssued,
                                    @Schema(description = "Vouchers FULLY redeemed today (balance reached zero).")
                                    long vouchersRedeemed,
                                    BigDecimal pointsIssued, BigDecimal pointsRedeemed,
                                    long fraudAlerts24h,
                                    LocalDate nextInvoiceDate, BigDecimal estimatedInvoice) {}

    // ── Merchant 360 report (GET /loyalty/reports/merchants/full) ────────────
    // One row per merchant under the tenant, carrying EVERYTHING an operator
    // needs to review the merchant in one screen: identity + configuration,
    // shops, applicable rules, campaigns, lifetime points + voucher activity,
    // full billing picture, and headline stats. Assembled by
    // ReportingService.merchantFullReports; visibility is A01-scoped there.

    /** A loyalty rule as it applies to this merchant. {@code scope} says whether
     *  the row is the merchant's own override or a tenant-wide template. */
    public record RuleLine(
            UUID id,
            @Schema(example = "MERCHANT", allowableValues = {"MERCHANT", "TENANT_GLOBAL"},
                    description = "MERCHANT = rule targets this merchant specifically; TENANT_GLOBAL = tenant-wide template that also applies.")
            String scope,
            @Schema(example = "PURCHASE") String transactionType,
            @Schema(example = "1.000000", description = "Points earned per currency unit.") BigDecimal pointsPerUnit,
            @Schema(example = "1.0000") BigDecimal multiplier,
            @Schema(example = "500.0000", nullable = true) BigDecimal maxPointsPerTxn,
            @Schema(example = "default", nullable = true) String pocket,
            boolean active,
            @Schema(nullable = true) Instant startsAt,
            @Schema(nullable = true) Instant endsAt) {}

    /** A campaign that applies to this merchant (its own, or tenant-wide). */
    public record CampaignLine(
            UUID id,
            @Schema(example = "Double points December") String name,
            @Schema(example = "PURCHASE", nullable = true) String transactionType,
            @Schema(example = "2.0000") BigDecimal multiplier,
            boolean active,
            @Schema(nullable = true) Instant startsAt,
            @Schema(nullable = true) Instant endsAt,
            @Schema(example = "1842", description = "Transactions this campaign has boosted so far.")
            long matchedTransactions) {}

    /** Lifetime points activity at the merchant. */
    public record PointsSummary(
            @Schema(example = "184200.0000", description = "All-time points issued at this merchant.")
            BigDecimal issuedAllTime,
            @Schema(example = "121500.0000") BigDecimal redeemedAllTime,
            @Schema(example = "62700.0000", description = "issuedAllTime − redeemedAllTime: points originated here that are still outstanding.")
            BigDecimal netOutstanding,
            @Schema(example = "5231", description = "All-time POSTED transaction count.") long transactionCount,
            @Schema(description = "POSTED transaction count per type (PURCHASE, REDEMPTION, ...).")
            Map<String, Long> transactionsByType,
            @Schema(nullable = true, description = "When the merchant first transacted; null if never.")
            Instant firstTransactionAt,
            @Schema(nullable = true) Instant lastTransactionAt) {}

    /** Lifetime voucher activity at the merchant. */
    public record VoucherSummary(
            @Schema(example = "412") long total,
            @Schema(description = "Voucher count per status (ISSUED, VIEWED, REDEEMED, PARTIALLY_USED, EXPIRED, REVOKED).")
            Map<String, Long> byStatus,
            @Schema(example = "10300.0000", description = "Summed face value of every voucher ever issued, in USD (the platform base currency). Excludes vouchers with no money face value — PERCENT, FREE_ITEM and COMBO — which are still counted in `byStatus`.")
            BigDecimal valueIssuedAllTime,
            @Schema(example = "7150.0000", description = "Summed value REDEEMED at the merchant, in USD (the "
                    + "platform base currency): every successful voucher use, partial uses of a balance voucher "
                    + "included, each counted at its share of the voucher's issue-time USD value. A voucher "
                    + "spent in full contributes exactly its face value in USD.")
            BigDecimal valueRedeemedAllTime,
            @Schema(example = "38") long issuedLast30Days,
            @Schema(example = "22", description = "Vouchers FULLY redeemed in the last 30 days (balance "
                    + "reached zero). Partial uses are not counted here.")
            long redeemedLast30Days) {}

    /** The merchant's full billing picture. */
    public record InvoiceSummary(
            @Schema(example = "14") long total,
            @Schema(example = "1") long pending,
            @Schema(example = "12") long paid,
            @Schema(example = "1") long overdue,
            @Schema(example = "0") long cancelled,
            @Schema(example = "1260.5000", description = "Sum of every invoice ever raised (all statuses except none — cancelled included in count only).")
            BigDecimal totalBilled,
            @Schema(example = "1100.0000") BigDecimal totalPaid,
            @Schema(example = "160.5000", description = "Sum of PENDING + OVERDUE invoice amounts.")
            BigDecimal outstandingAmount,
            @Schema(example = "2026-08-01", description = "When the next invoice will be generated, per the merchant's billing cycle.")
            LocalDate nextInvoiceDate,
            @Schema(example = "42.1500", description = "Fees accrued so far in the CURRENT (not yet invoiced) billing period, using the merchant's fee model.")
            BigDecimal estimatedCurrentPeriodFees,
            @Schema(description = "Most recent invoices, newest first (capped at 12; full history via /loyalty/invoices/merchant/{id}).")
            List<InvoiceResponse> recentInvoices) {}

    /** Headline operational stats for the merchant. */
    public record MerchantStats(
            @Schema(example = "3") long shopCount,
            @Schema(example = "3") long activeShopCount,
            @Schema(example = "1874", description = "Distinct customers who ever transacted at this merchant.")
            long uniqueCustomers,
            @Schema(example = "0") long fraudAlerts30Days,
            @Schema(example = "1") long activeCampaigns,
            @Schema(example = "5", description = "Live vouchers whose expiry falls within the next 30 days.")
            long vouchersExpiringIn30Days) {}

    /** Everything about one merchant, in one row. */
    public record MerchantFullReport(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789") UUID id,
            @Schema(example = "3fa85f64-5717-4562-b3fc-2c963f66afa6") UUID tenantId,
            @Schema(example = "Innbucks Westgate") String name,
            @Schema(example = "Coffee", nullable = true) String category,
            @Schema(example = "USD") String currency,
            @Schema(example = "MONTHLY") Merchant.BillingCycle billingCycle,
            @Schema(example = "ACTIVE") Merchant.Status status,
            @Schema(example = "7b1e2c4d-9f3a-4e5b-8c6d-0a1b2c3d4e5f", nullable = true,
                    description = "The organization that owns this merchant (ownership anchor). Null on a "
                            + "merchant nobody has been assigned yet.")
            UUID organizationId,
            Instant createdAt,
            @Schema(description = "Fee charged when a voucher is issued.") FeeModel feeIssued,
            @Schema(description = "Fee charged when a voucher is redeemed.") FeeModel feeRedeemed,
            @Schema(description = "Every shop (outlet) under this merchant.") List<ShopResponse> shops,
            @Schema(description = "Rules that apply to this merchant: its own overrides plus tenant-global templates.")
            List<RuleLine> rules,
            @Schema(description = "Campaigns that apply to this merchant (its own plus tenant-wide).")
            List<CampaignLine> campaigns,
            PointsSummary points,
            VoucherSummary vouchers,
            InvoiceSummary invoices,
            MerchantStats stats) {}

    public record UserDashboard(UUID userId, BigDecimal totalPoints,
                                List<WalletResponse> wallets,
                                List<VoucherResponse> activeVouchers,
                                List<TransactionResponse> recentTransactions) {}

    public record MiniAppManifest(UUID id, String slug, String name,
                                  String description, String iconUrl, String entryUrl) {}

    public record FraudAttemptResponse(UUID id, String voucherCode, UUID merchantId,
                                       String reason, String detail,
                                       String deviceFingerprint, Instant createdAt,
                                       // FC-79 (owner decision 2026-12-08): appended last, and
                                       // absent from the JSON unless set.
                                       @com.fasterxml.jackson.annotation.JsonInclude(
                                               com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                       @Schema(example = "8368", nullable = true,
                                               description = "Present only when the row's code is a PARTNER "
                                                       + "voucher's, `voucherCode` is withheld from this "
                                                       + "caller, and the caller is that voucher's own "
                                                       + "merchant's staff: the code's last 4 characters. Only "
                                                       + "SUPER_ADMIN sees a partner voucher's whole code here; "
                                                       + "everyone else gets neither.")
                                       String voucherCodeLast4) {

        /** The component list before {@code voucherCodeLast4}: no last 4. */
        public FraudAttemptResponse(UUID id, String voucherCode, UUID merchantId,
                                    String reason, String detail,
                                    String deviceFingerprint, Instant createdAt) {
            this(id, voucherCode, merchantId, reason, detail, deviceFingerprint, createdAt, null);
        }

        /**
         * The same row with {@code voucherCode} null. Most refusals record the
         * REAL code of a live voucher (wrong merchant, not the assignee, a
         * blocked holder), so a fraud row can carry a spendable credential.
         * {@code voucherCodeLast4} is kept: it is set only where a partner
         * voucher's code was already withheld.
         */
        public FraudAttemptResponse withoutCode() {
            return new FraudAttemptResponse(id, null, merchantId, reason, detail, deviceFingerprint, createdAt,
                    voucherCodeLast4);
        }

        /** The row with {@code voucherCode} replaced by its last 4 (a partner
         *  voucher's code withheld from this caller, FC-79). */
        public FraudAttemptResponse withCodeReplacedBy(String last4) {
            return new FraudAttemptResponse(id, null, merchantId, reason, detail, deviceFingerprint, createdAt,
                    last4);
        }
    }

    /**
     * Period-bounded points totals. Used by the per-merchant / per-user /
     * per-shop point reports. `netPoints = pointsIssued - pointsRedeemed`;
     * computed server-side so the FE doesn't have to and can never disagree.
     */
    public record PointsReport(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true,
                    description = "Subject of the report: merchant / user / shop UUID depending on which endpoint produced it.")
            UUID subjectId,
            @Schema(example = "2026-05-01")
            LocalDate from,
            @Schema(example = "2026-05-31")
            LocalDate to,
            @Schema(example = "152340.0000",
                    description = "Sum of positive `pointsDelta` rows (earn / accrual / adjustment-up).")
            BigDecimal pointsIssued,
            @Schema(example = "47820.0000",
                    description = "Sum of negative `pointsDelta` rows, returned positive (spend / redeem / adjustment-down).")
            BigDecimal pointsRedeemed,
            @Schema(example = "104520.0000",
                    description = "`pointsIssued - pointsRedeemed`. Can be negative.")
            BigDecimal netPoints,
            @Schema(example = "1872", description = "Number of POSTED transactions matching the filter.")
            long transactionCount
    ) {}

    /** One row of the points-by-type report. */
    public record PointsByTypeRow(
            @Schema(example = "PURCHASE", description = "TransactionType.")
            String type,
            @Schema(example = "1842")
            long count,
            @Schema(example = "184200.0000")
            BigDecimal pointsIssued,
            @Schema(example = "0.0000")
            BigDecimal pointsRedeemed
    ) {}

    /** One customer's points at a shop — a row of the per-shop report breakdown. */
    public record PointsByPhoneRow(
            @Schema(example = "+263771234567", description = "Customer phone number the points accrued to. "
                    + "Masked to its last four digits (`****4567`) for a cashier signed in as a person.")
            String phoneNumber,
            @Schema(example = "1200.0000")
            BigDecimal pointsIssued,
            @Schema(example = "300.0000")
            BigDecimal pointsRedeemed,
            @Schema(example = "900.0000", description = "pointsIssued - pointsRedeemed for this customer at this shop.")
            BigDecimal netPoints,
            @Schema(example = "14", description = "Number of POSTED transactions for this customer at the shop.")
            long transactionCount
    ) {}

    /**
     * One transaction line in the detailed per-shop points report — the
     * per-transaction breakdown behind the per-phone rollup. Amounts and points
     * are per transaction; {@code phoneNumber} is resolved from the transaction's
     * {@code userId} via the loyalty user projection.
     */
    public record ShopTransactionDetail(
            @Schema(example = "22222222-3333-4444-5555-666666666666")
            UUID id,
            @Schema(example = "2026-06-14T09:31:00Z", description = "When the transaction posted (UTC).")
            java.time.Instant createdAt,
            @Schema(example = "PURCHASE",
                    description = "TransactionType: PURCHASE, BILL_PAYMENT, QR_PAY, WALLET_TOPUP, "
                            + "POINTS_PURCHASE, PROMO, REFUND, TRANSFER, REDEMPTION, ADJUSTMENT, CARD_PAYMENT. "
                            + "A reversal posts as ADJUSTMENT and flips the original's status to REVERSED.")
            String type,
            @Schema(example = "POSTED", description = "POSTED or REVERSED.")
            String status,
            @Schema(example = "+263771234567", description = "Customer phone the points accrued to (resolved from userId). "
                    + "Masked to its last four digits (`****4567`) for a cashier signed in as a person.")
            String phoneNumber,
            @Schema(example = "33333333-3333-3333-3333-333333333333", description = "LoyaltyUser UUID.")
            UUID userId,
            @Schema(example = "070a95b3-b136-4b62-98a7-e7c3f09f24e2", description = "Shop/outlet the transaction occurred at.")
            UUID shopId,
            @Schema(example = "Steers Westgate", nullable = true, description = "Shop/outlet name.")
            String shopName,
            @Schema(example = "25.0000", description = "Transaction monetary amount (the purchase/spend value).")
            BigDecimal amount,
            @Schema(example = "USD")
            String currency,
            @Schema(example = "125.0000",
                    description = "Points awarded on this transaction — signed pointsDelta (+ earned, - redeemed).")
            BigDecimal pointsAwarded,
            @Schema(example = "EARN", description = "EARN (points > 0), REDEEM (points < 0) or NEUTRAL (0).")
            String direction,
            @Schema(example = "POS-8843", nullable = true, description = "Merchant/POS reference for the transaction.")
            String reference,
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", nullable = true)
            UUID merchantId,
            @Schema(example = "a1a1a1a1-1111-2222-3333-444444444444", nullable = true,
                    description = "Earn/redeem rule applied, if any.")
            UUID ruleId,
            @Schema(example = "9f9f9f9f-0000-1111-2222-333333333333", nullable = true,
                    description = "Campaign attributed, if any.")
            UUID campaignId
    ) {}

    /**
     * Per-shop points report: period totals, a per-customer (phone) breakdown,
     * AND a paginated per-transaction detail. Produced by the per-shop endpoint
     * only; the merchant/user reports keep the flat {@link PointsReport}.
     */
    public record ShopPointsReport(
            @Schema(example = "c7d8e9f0-1234-5678-90ab-cdef12345678", description = "Shop UUID.")
            UUID subjectId,
            @Schema(example = "Steers Westgate", nullable = true, description = "Shop/outlet name for subjectId.")
            String shopName,
            @Schema(example = "2026-05-01")
            LocalDate from,
            @Schema(example = "2026-05-31")
            LocalDate to,
            @Schema(example = "18240.0000")
            BigDecimal pointsIssued,
            @Schema(example = "5320.0000")
            BigDecimal pointsRedeemed,
            @Schema(example = "12920.0000", description = "pointsIssued - pointsRedeemed across the shop.")
            BigDecimal netPoints,
            @Schema(example = "312", description = "Number of POSTED transactions at the shop.")
            long transactionCount,
            @Schema(description = "Per-customer breakdown, ONE PAGE of it (`byPhonePage` / `byPhoneSize`, "
                    + "default the first 100): pointsIssued descending, then phoneNumber ascending. A cashier "
                    + "signed in as a person sees each phone masked to its last four digits (`****4567`).")
            java.util.List<PointsByPhoneRow> byPhone,
            @Schema(example = "312", description = "How many customers the whole per-customer breakdown holds, "
                    + "across every page. More than `byPhone` holds means there are more pages.")
            long byPhoneTotal,
            @Schema(description = "Per-transaction detail (paginated, newest first): phone number, transaction "
                    + "details, amount, and points awarded for every transaction at this shop in the period.")
            PageResponse<ShopTransactionDetail> transactions
    ) {}

    /** One bucket of the daily time-series. */
    public record PointsTimeSeriesPoint(
            @Schema(example = "2026-05-04T00:00:00Z",
                    description = "Bucket start (UTC midnight). Missing days within the range have a row with zeros so the FE can render a contiguous chart.")
            Instant bucket,
            @Schema(example = "5120.0000")
            BigDecimal pointsIssued,
            @Schema(example = "1240.0000")
            BigDecimal pointsRedeemed,
            @Schema(example = "73")
            long transactionCount
    ) {}

    // --- Typed request bodies (OWASP A03: replace untyped Map<String,?> bodies) ---

    /**
     * Manual points adjustment (operator escape hatch). {@code points} may be
     * POSITIVE (credit) or NEGATIVE (debit) — its sign is intentionally NOT
     * constrained. Replaces the former untyped {@code Map<String,Object>} body;
     * the JSON keys (userId, merchantId, points, reason) and accepted value
     * types are unchanged (Jackson binds a JSON number OR a numeric string into
     * {@code points}).
     */
    public record PointsAdjustRequestDTO(
            @Schema(example = "11111111-2222-3333-4444-555555555555", description = "Loyalty user whose balance is adjusted.")
            @NotNull UUID userId,
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", description = "Merchant the adjustment is booked against.")
            @NotNull UUID merchantId,
            @Schema(example = "250.0000", description = "Points delta — positive credits, negative debits.")
            @NotNull BigDecimal points,
            @Schema(example = "Goodwill credit", nullable = true, description = "Free-text audit note.")
            @Size(max = 1000) String reason
    ) {}

    /**
     * Optional body for a transaction reversal. Carries only a free-text
     * {@code reason}; the whole body may be omitted (reason then defaults to
     * null). Replaces the former untyped {@code Map<String,String>} body.
     */
    public record PointsReverseRequestDTO(
            @Schema(example = "Customer refund", nullable = true, description = "Why the transaction is being reversed.")
            // 192, not more: the ledger stores "reverse:" + reason in a 200-character column, and
            // POS guide v2.4 promises 192 (FC-66). A longer reason used to reach the till as a 500.
            @Size(max = 192) String reason
    ) {}

    /**
     * Manual invoice generation for a merchant over a date range. Replaces the
     * former untyped {@code Map<String,String>} body; the JSON keys (merchantId,
     * periodStart, periodEnd) and their ISO-8601 date values are unchanged.
     */
    public record InvoiceGenerateRequestDTO(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789", description = "Merchant to invoice.")
            @NotNull UUID merchantId,
            @Schema(example = "2026-05-01", description = "Billing period start (inclusive, ISO-8601 date).")
            @NotNull LocalDate periodStart,
            @Schema(example = "2026-05-31", description = "Billing period end (inclusive, ISO-8601 date).")
            @NotNull LocalDate periodEnd
    ) {}

    // Internal S2S (X-Internal-Token) shop-checkout body. Untyped-Map replacement;
    // every field is optional because ShopCheckoutService.checkout does the
    // validation and returns the specific error codes, exactly as before.
    public record ShopCheckoutInternalRequestDTO(
            UUID shopId,
            String phoneNumber,
            BigDecimal cashAmount,
            BigDecimal pointsAmount,
            String reference
    ) {}

    // Internal S2S (X-Internal-Token) ticketing earn body. TicketingLoyaltyService.earn
    // validates organizerUuid / phoneNumber / cashAmount and returns typed 4xx errors.
    public record TicketingEarnRequestDTO(
            UUID organizerUuid,
            String phoneNumber,
            BigDecimal cashAmount,
            String reference
    ) {}

    // Internal S2S (X-Internal-Token) ticketing redeem body. TicketingLoyaltyService.redeem
    // validates organizerUuid / phoneNumber / points and returns typed 4xx errors.
    public record TicketingRedeemRequestDTO(
            UUID organizerUuid,
            String phoneNumber,
            BigDecimal points,
            String reference
    ) {}

    // ---------------------------------------------------------------- Super app reads (2026-12-14)

    /** {@code GET /loyalty/users/me/transfer-limits}: the rules {@code POST /loyalty/transfer} enforces. */
    @Schema(description = "The points-transfer rules this cell enforces, and how much of the transfer count the "
            + "caller's wallet has used. Advisory: the transfer itself decides, and its refusal wins.")
    public record TransferLimitsResponse(
            @Schema(example = "1", description = "The smallest transfer, in whole points. Below it a transfer is "
                    + "400 TRANSFER_BELOW_MINIMUM.")
            long minPoints,
            @Schema(example = "true", description = "Always true: a transfer moves whole points only "
                    + "(400 TRANSFER_WHOLE_POINTS_ONLY otherwise).")
            boolean wholePointsOnly,
            @Schema(example = "20", nullable = true, description = "At most this many transfers out of the caller's "
                    + "wallet within `window`, across every program. null = no count on this cell.")
            Integer maxPerWindow,
            @Schema(example = "PT24H", description = "The sliding window the count is taken over, as an ISO-8601 "
                    + "duration (PT24H = the last 24 hours).")
            String window,
            @Schema(example = "3", nullable = true, description = "Transfers the caller's wallet made within the "
                    + "window, counted exactly as the transfer counts them. null when there is no count.")
            Long usedInWindow,
            @Schema(example = "17", nullable = true, description = "maxPerWindow - usedInWindow, never below 0. "
                    + "At 0 the next transfer is 429 TRANSFER_LIMIT_REACHED. null when there is no count.")
            Long remainingInWindow,
            @Schema(example = "LOCAL_MOBILE", allowableValues = {"LOCAL_MOBILE"}, description = "Who a `toPhone` "
                    + "recipient may be. LOCAL_MOBILE: a mobile number of `recipientCountry` "
                    + "(400 RECIPIENT_NOT_LOCAL_MOBILE otherwise).")
            String recipientRule,
            @Schema(example = "ZW", description = "ISO 3166-1 alpha-2 country of this cell.")
            String recipientCountry,
            // The value limits (2026-12-16) are shown only where the cell ENFORCES them.
            // NON_NULL, so in watch or off mode the answer is byte for byte what it was.
            @com.fasterxml.jackson.annotation.JsonInclude(
                    com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(example = "50000", nullable = true, description = "Present only when this cell enforces the "
                    + "transfer value limits: the most one transfer may move, in whole points. Above it a "
                    + "transfer is 400 TRANSFER_ABOVE_MAXIMUM. Absent otherwise.")
            Long maxPointsPerTransfer,
            @com.fasterxml.jackson.annotation.JsonInclude(
                    com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(example = "100000", nullable = true, description = "Present only when this cell enforces the "
                    + "transfer value limits: the most the caller's wallet may send within `window`, across every "
                    + "program. Absent otherwise.")
            Long maxPointsPerWindow,
            @com.fasterxml.jackson.annotation.JsonInclude(
                    com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(example = "2500", nullable = true, description = "Present only when this cell enforces the "
                    + "transfer value limits: the points the caller's wallet sent within the window, summed "
                    + "exactly as the transfer sums them. Absent otherwise.")
            Long pointsTransferredInWindow,
            @com.fasterxml.jackson.annotation.JsonInclude(
                    com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(example = "97500", nullable = true, description = "Present only when this cell enforces the "
                    + "transfer value limits: maxPointsPerWindow - pointsTransferredInWindow, never below 0. A "
                    + "transfer above it is 429 TRANSFER_VALUE_LIMIT_REACHED. Absent otherwise.")
            Long pointsLeftInWindow) {

        /** The answer without the value limits: what a cell that does not enforce them sends. */
        public TransferLimitsResponse(long minPoints, boolean wholePointsOnly, Integer maxPerWindow, String window,
                                      Long usedInWindow, Long remainingInWindow, String recipientRule,
                                      String recipientCountry) {
            this(minPoints, wholePointsOnly, maxPerWindow, window, usedInWindow, remainingInWindow, recipientRule,
                    recipientCountry, null, null, null, null);
        }
    }

    /** {@code GET /loyalty/users/me/vouchers/{voucherId}/where}: where the caller's voucher can be spent. */
    @Schema(description = "Where the caller's voucher can be spent, worked out by the same rule the redeem "
            + "applies. ACTIVE merchants and shops only.")
    public record VoucherPlacesResponse(
            @Schema(example = "5b1f6c2a-9d3e-4f70-8a1b-2c3d4e5f6a7b") UUID voucherId,
            @Schema(example = "BRAND", nullable = true, description = "MERCHANT or BRAND, as on the voucher.")
            String redeemScope,
            @com.fasterxml.jackson.annotation.JsonInclude(
                    com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Schema(example = "PARTNER", nullable = true, allowableValues = {"PARTNER"}, description = "Present "
                    + "only on a partner voucher: it is spent only through the partner service it was bought on, "
                    + "so `merchants` is empty. Absent on every other voucher.")
            String redeemableIn,
            @ArraySchema(schema = @Schema(implementation = VoucherPlaceMerchant.class))
            List<VoucherPlaceMerchant> merchants,
            @Schema(example = "false", description = "True when the list was cut at 200 merchants or 200 shops.")
            boolean truncated) {}

    @Schema(description = "A merchant that accepts the voucher.")
    public record VoucherPlaceMerchant(
            @Schema(example = "b4c0d2e3-2345-6789-abcd-ef0123456789") UUID merchantId,
            @Schema(example = "Chicken Inn") String name,
            @Schema(example = "F&B", nullable = true) String category,
            @ArraySchema(schema = @Schema(implementation = VoucherPlaceShop.class),
                    arraySchema = @Schema(description = "Its ACTIVE shops, by name. May be empty."))
            List<VoucherPlaceShop> shops) {}

    @Schema(description = "One shop of an accepting merchant.")
    public record VoucherPlaceShop(
            @Schema(example = "c7d8e9f0-1234-5678-90ab-cdef12345678") UUID shopId,
            @Schema(example = "Chicken Inn Westgate") String name,
            @Schema(example = "Westgate Shopping Centre, Harare", nullable = true) String address) {}
}

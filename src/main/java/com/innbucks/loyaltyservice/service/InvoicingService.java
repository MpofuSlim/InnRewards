package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.LoyaltyProperties;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Invoice;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.entity.TransactionType;
import com.innbucks.loyaltyservice.integration.InvoiceGeneratedEvent;
import com.innbucks.loyaltyservice.repository.InvoiceRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyRuleRepository;
import com.innbucks.loyaltyservice.repository.LoyaltyTransactionRepository;
import com.innbucks.loyaltyservice.repository.MerchantRepository;
import com.innbucks.loyaltyservice.repository.VoucherRedemptionRepository;
import com.innbucks.loyaltyservice.repository.VoucherRepository;
import com.innbucks.loyaltyservice.entity.LoyaltyRule;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Service
@Transactional
public class InvoicingService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(InvoicingService.class);

    private final InvoiceRepository invoices;
    private final MerchantRepository merchants;
    private final LoyaltyTransactionRepository transactions;
    private final VoucherRepository vouchers;
    private final VoucherRedemptionRepository redemptions;
    private final LoyaltyRuleRepository rules;
    private final LoyaltyProperties props;
    private final ApplicationEventPublisher events;

    /** One merchant's invoice per transaction in the nightly run — see
     *  {@link #runPeriodicForAllMerchants}. */
    private final TransactionTemplate perMerchantTx;
    /** The run's batched pre-load: one read-only transaction, one connection. */
    private final TransactionTemplate preloadTx;

    /** The name of V77's unique index: one invoice per merchant per period. */
    static final String UNIQUE_PERIOD_INDEX = "uq_invoices_merchant_period";

    /** Generating or settling an invoice is InnBucks' (FC-80): the service's own backstop. */
    public static final String PLATFORM_ONLY_CODE = "INVOICE_PLATFORM_ONLY";
    /** {@code POST /generate} for a period that has not ended yet (FC-80). */
    public static final String NOT_ENDED_CODE = "INVOICE_PERIOD_NOT_ENDED";
    /** {@code POST /generate} with {@code periodStart} after {@code periodEnd}. */
    public static final String INVALID_PERIOD_CODE = "INVOICE_PERIOD_INVALID";
    /** {@code POST /generate} for a period another invoice of the merchant partly covers. */
    public static final String OVERLAP_CODE = "INVOICE_PERIOD_OVERLAPS";

    /** Merchants whose invoice the nightly run could not write. Alert on any increase. */
    public static final String RUN_FAILED_METRIC = "loyalty.invoice.run.failed";
    private final Counter runFailures;

    // V67: InnBucks' own fee schedules, which beat the legacy rule and
    // merchant-record fees (EffectiveFees). Setter-injected so the unit tests
    // that build this class by hand need no change: they price with NONE, the
    // legacy resolution they pin. Spring always injects the real source.
    private PlatformFeeBookSource feeBooks = PlatformFeeBookSource.NONE;

    @org.springframework.beans.factory.annotation.Autowired
    public void setFeeBooks(PlatformFeeBookSource feeBooks) {
        this.feeBooks = feeBooks;
    }

    public InvoicingService(InvoiceRepository invoices, MerchantRepository merchants,
                            LoyaltyTransactionRepository transactions,
                            VoucherRepository vouchers,
                            VoucherRedemptionRepository redemptions,
                            LoyaltyRuleRepository rules,
                            LoyaltyProperties props,
                            ApplicationEventPublisher events,
                            PlatformTransactionManager transactionManager,
                            MeterRegistry meters) {
        this.invoices = invoices;
        this.merchants = merchants;
        this.transactions = transactions;
        this.vouchers = vouchers;
        this.redemptions = redemptions;
        this.rules = rules;
        this.props = props;
        this.events = events;
        this.perMerchantTx = new TransactionTemplate(transactionManager);
        this.perMerchantTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.preloadTx = new TransactionTemplate(transactionManager);
        this.preloadTx.setReadOnly(true);
        // Registered at construction so the series exists at 0 before the first
        // failure — increase() cannot see a series' first sample.
        this.runFailures = Counter.builder(RUN_FAILED_METRIC)
                .description("Merchants whose invoice the nightly invoice run failed to write "
                        + "(rolled back alone; the run continued with the other merchants)")
                .register(meters);
    }

    /**
     * {@code POST /loyalty/invoices/generate} (FC-80): an InnBucks operator
     * invoicing one merchant for a period that is OVER.
     *
     * <p>A period still running is refused: an invoice for it would bill only
     * the activity so far, and because the nightly run treats a period that has
     * an invoice as billed, the rest of it would never be billed. A period that
     * shares any day with one of the merchant's invoices is refused too, so no
     * day is billed twice; the exact same period is the 409 it always was.
     *
     * @param today the current UTC date: a period is over once its last day is
     *              before it (billing windows are UTC days).
     */
    public Optional<Invoice> generateClosedPeriod(Merchant m, LocalDate periodStart, LocalDate periodEnd,
                                                  LocalDate today) {
        requireBillingAuthority();
        if (periodStart.isAfter(periodEnd)) {
            throw LoyaltyException.badRequest(INVALID_PERIOD_CODE,
                    "periodStart must be on or before periodEnd.");
        }
        if (!periodEnd.isBefore(today)) {
            throw LoyaltyException.badRequest(NOT_ENDED_CODE,
                    "This billing period ends on " + periodEnd + " and has not ended yet. "
                            + "Invoice it from " + periodEnd.plusDays(1) + ".");
        }
        invoices.findOverlapping(m.getId(), periodStart, periodEnd).ifPresent(existing -> {
            if (existing.getPeriodStart().equals(periodStart) && existing.getPeriodEnd().equals(periodEnd)) {
                throw invoiceExists();
            }
            throw LoyaltyException.conflict(OVERLAP_CODE,
                    "Invoice " + existing.getInvoiceNumber() + " already covers " + existing.getPeriodStart()
                            + " to " + existing.getPeriodEnd() + ". Choose days no invoice covers.");
        });
        return generate(m, periodStart, periodEnd);
    }

    private static LoyaltyException invoiceExists() {
        return LoyaltyException.conflict("INVOICE_EXISTS", "invoice already exists for this merchant + period");
    }

    /**
     * Generating or settling an invoice is InnBucks' (FC-80): SUPER_ADMIN or
     * {@code loyalty-fees:manage}. The endpoints' {@code @PreAuthorize} is the
     * gate; this is the backstop for any other caller of these methods.
     */
    private static void requireBillingAuthority() {
        if (!com.innbucks.loyaltyservice.security.FeesPermissions.callerMaySetFees()) {
            throw LoyaltyException.forbidden(PLATFORM_ONLY_CODE,
                    "Invoices are generated and marked paid by InnBucks.");
        }
    }

    /**
     * Returns the new invoice, or {@link Optional#empty()} when the
     * merchant had no billable activity in the period (totalAmount = 0).
     * Skipping zero-total rows keeps the merchant's billing page clean
     * — a chain that didn't issue or redeem a single voucher all month
     * shouldn't see "INV-202605-0001 — $0.00" stacked alongside its
     * real bills, and ops shouldn't have to mark phantom invoices PAID
     * to dismiss them.
     */
    public Optional<Invoice> generate(Merchant m, LocalDate periodStart, LocalDate periodEnd) {
        invoices.findByMerchantIdAndPeriodStartAndPeriodEnd(m.getId(), periodStart, periodEnd)
                .ifPresent(existing -> {
                    throw invoiceExists();
                });
        Instant from = periodStart.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant to = periodEnd.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);

        // Pull individual vouchers (not just COUNT) so PERCENTAGE / FIXED_PLUS_
        // PERCENTAGE fees can multiply each row's face value by the merchant's
        // configured percentage. For FIXED, this still sums to count*flat —
        // MerchantFeeCalculator.compute returns the same value for every row.
        List<BigDecimal> issuedFaceValues = vouchers.findByMerchantIdAndIssuedAtBetween(m.getId(), from, to)
                .stream().map(Voucher::getValue).toList();
        // The redeem side is billed per USE (V61): every successful redemption
        // in [from, to), each priced on the amount it took off the bill, with a
        // FIXED leg on a voucher's first use only. A part-used voucher is billed
        // for what was used in this period, not when (if ever) it reaches zero.
        List<EffectiveFees.RedemptionUse> redemptionUses = redemptions.usesBetween(m.getId(), from, to)
                .stream().map(r -> EffectiveFees.RedemptionUse.of(r, 0)).toList();

        // V29: fee schedules now also live on loyalty rules (global rule = the
        // tenant standard, merchant rule = override) — EffectiveFees resolves
        // the precedence once per merchant; MerchantFeeCalculator still does
        // the row arithmetic.
        Billing billing = Billing.of(m,
                rules.findApplicable(m.getTenantId(), m.getId(), TransactionType.PURCHASE),
                feeBooks.forTenant(m.getTenantId()), issuedFaceValues, redemptionUses);

        // No money owed -> no invoice.
        if (!billing.billable()) {
            return Optional.empty();
        }
        return Optional.of(persist(m, periodStart, periodEnd, billing));
    }

    /**
     * What one merchant owes for one period: the voucher counts and the fee
     * total, priced per voucher (issue side) and per USE (redeem side, V61)
     * through {@link EffectiveFees}. Both invoice paths build it —
     * {@link #generate} from per-merchant reads, the nightly run from its
     * batched pre-load — so they cannot price differently.
     *
     * <p>{@code vouchersRedeemed} is the number of successful USES in the
     * period. A voucher spent in one go is one use, exactly as before; a
     * balance voucher used three times is three.
     */
    record Billing(long vouchersIssued, long vouchersRedeemed, BigDecimal total) {

        static Billing of(Merchant m, List<LoyaltyRule> applicableRules, PlatformFeeBook feeBook,
                          List<BigDecimal> issuedFaceValues, List<EffectiveFees.RedemptionUse> redemptionUses) {
            EffectiveFees fees = EffectiveFees.resolve(m, applicableRules, feeBook, Instant.now());
            BigDecimal feeVoucherIssued = issuedFaceValues.stream()
                    .map(fees::feeForIssuedFaceValue)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal feeVoucherRedeemed = redemptionUses.stream()
                    .map(fees::feeForRedemptionUse)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return new Billing(issuedFaceValues.size(), redemptionUses.size(),
                    feeVoucherIssued.add(feeVoucherRedeemed));
        }

        /** compareTo-style (signum) rather than equals, so a NUMERIC(19,4) zero
         *  with any scale reads as zero. */
        boolean billable() {
            return total.signum() > 0;
        }
    }

    /**
     * Writes one merchant's invoice for a billable period, inside the caller's
     * transaction: the points figures, the row, the IN-9 stamp and the event.
     *
     * <p>The points sums run HERE, next to the stamp, in the same transaction —
     * not in the nightly run's pre-load. The stamp must cover exactly the rows
     * the sums counted, and a POSTED row can still change status (a reversal)
     * after a pre-load has read it; summing just before stamping keeps that
     * window as narrow as it always was.
     */
    private Invoice persist(Merchant m, LocalDate periodStart, LocalDate periodEnd, Billing billing) {
        Instant from = periodStart.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant to = periodEnd.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);

        BigDecimal pointsIssued = transactions.sumPointsIssued(m.getId(), from, to);
        BigDecimal pointsRedeemed = transactions.sumPointsRedeemed(m.getId(), from, to);

        Invoice inv = new Invoice();
        inv.setTenantId(m.getTenantId());
        inv.setMerchantId(m.getId());
        inv.setPeriodStart(periodStart);
        inv.setPeriodEnd(periodEnd);
        inv.setPointsIssued(pointsIssued);
        inv.setPointsRedeemed(pointsRedeemed);
        inv.setVouchersIssued(billing.vouchersIssued());
        inv.setVouchersRedeemed(billing.vouchersRedeemed());
        inv.setTotalAmount(billing.total());
        inv.setCurrency(m.getCurrency());
        inv.setInvoiceNumber(nextInvoiceNumber());
        Invoice saved;
        try {
            // Flushed here, not at commit, so a second invoice for the same
            // merchant and period (V77's unique index) is caught by name: a
            // generate that lost the race to another writer is a 409, and the
            // nightly run skips the merchant instead of counting a failure.
            saved = invoices.saveAndFlush(inv);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            if (isDuplicatePeriod(e)) {
                throw invoiceExists();
            }
            throw e;
        }

        // IN-9: stamp the rows this invoice just billed, so a points report can
        // name the invoice a transaction was billed on instead of reconstructing
        // it from date ranges. Reuses the SAME from/to bounds the sums above
        // used, so the stamped set is exactly the summed set.
        //
        // Runs only on the non-zero-total path, which is deliberate: a period
        // with no billable voucher activity produces no invoice at all, so its
        // transactions keep invoice_id = NULL and the report correctly says
        // "not invoiced" rather than pointing at someone else's bill.
        int stamped = transactions.stampInvoice(saved.getId(), m.getId(), from, to);
        log.debug("Invoice {} stamped {} transaction(s) for merchant {} over [{}, {})",
                saved.getInvoiceNumber(), stamped, m.getId(), periodStart, periodEnd);

        // Email the merchant its invoice AFTER the tx commits (best-effort, async
        // — see InvoiceEmailNotifier). A value snapshot rides the event so the
        // post-commit listener needs no entity reload. In the nightly run each
        // merchant's transaction commits on its own, so each fires its own event.
        events.publishEvent(new InvoiceGeneratedEvent(
                m.getId(), m.getName(), m.getOrganizationId(), saved.getInvoiceNumber(),
                saved.getPeriodStart(), saved.getPeriodEnd(),
                saved.getVouchersIssued(), saved.getVouchersRedeemed(),
                saved.getTotalAmount(), saved.getCurrency()));
        return saved;
    }

    private String nextInvoiceNumber() {
        return props.invoice().prefix() + "-"
                + Instant.now().toEpochMilli() + "-"
                + ThreadLocalRandom.current().nextInt(1000, 9999);
    }

    /**
     * Records that InnBucks was paid. InnBucks only (FC-80): it used to admit the
     * merchant's own admins, so a merchant could mark its own fee invoice PAID
     * without paying it.
     */
    public Invoice markPaid(UUID tenantId, UUID invoiceId) {
        requireBillingAuthority();
        Invoice inv = invoices.findById(invoiceId)
                .orElseThrow(() -> LoyaltyException.notFound("invoice"));
        if (!inv.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "wrong tenant");
        }
        if (inv.getStatus() == Invoice.Status.PAID) {
            return inv;
        }
        inv.setStatus(Invoice.Status.PAID);
        inv.setPaidAt(Instant.now());
        return inv;
    }

    @Transactional(readOnly = true)
    public List<Dtos.InvoiceResponse> listForMerchant(UUID tenantId, UUID merchantId) {
        Merchant m = merchants.findById(merchantId)
                .orElseThrow(() -> LoyaltyException.notFound("merchant"));
        if (!m.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "wrong tenant");
        }
        return invoices.findByMerchantIdOrderByPeriodEndDesc(merchantId).stream()
                .map(InvoicingService::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public Page<Dtos.InvoiceResponse> listForMerchant(UUID tenantId, UUID merchantId, Pageable pageable) {
        Merchant m = merchants.findById(merchantId)
                .orElseThrow(() -> LoyaltyException.notFound("merchant"));
        if (!m.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "wrong tenant");
        }
        return invoices.findByMerchantIdOrderByPeriodEndDesc(merchantId, pageable)
                .map(InvoicingService::toResponse);
    }

    /** The first day of the period of {@code cycle} that ends on {@code end}. */
    static LocalDate periodStartFor(LocalDate end, Merchant.BillingCycle cycle) {
        return switch (cycle) {
            case DAILY -> end;
            case WEEKLY -> end.minusDays(6);
            case MONTHLY -> end.withDayOfMonth(1);
        };
    }

    public LocalDate previousPeriodStart(LocalDate today, Merchant.BillingCycle cycle) {
        return periodStartFor(previousPeriodEnd(today, cycle), cycle);
    }

    /**
     * The last day of the most recently CLOSED period: yesterday (DAILY), the
     * Sunday ending the last full Monday-to-Sunday week (WEEKLY), the last day of
     * last month (MONTHLY).
     *
     * <p>WEEKLY used to be {@code today.minusWeeks(1)} adjusted to Monday and to
     * Sunday separately, which on six days of seven gave an end BEFORE the start
     * (an empty window), so a weekly merchant was billed only by the Sunday run,
     * for the week that had ended seven days earlier. On a Sunday this gives the
     * same week it always did, so no week already billed is billed again.
     */
    public LocalDate previousPeriodEnd(LocalDate today, Merchant.BillingCycle cycle) {
        return switch (cycle) {
            case DAILY -> today.minusDays(1);
            case WEEKLY -> today.minusDays(1).with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.SUNDAY));
            case MONTHLY -> today.withDayOfMonth(1).minusDays(1);
        };
    }

    /** One billing window, both days inclusive. */
    record Period(LocalDate start, LocalDate end) {
        boolean overlaps(LocalDate otherStart, LocalDate otherEnd) {
            return !start.isAfter(otherEnd) && !end.isBefore(otherStart);
        }
    }

    /**
     * The closed periods of the merchant's cycle the run looks at, most recent
     * first (FC-80). The most recently closed period always, exactly as the run
     * has always billed it; then, walking back, every earlier period whose last
     * day is on or after the walk-back floor ({@link #walkBackFloor}).
     *
     * <p>Before this a DAILY or WEEKLY period whose night failed (the run threw,
     * or the pod was down at 01:30) was never billed: the next run only ever
     * looked at the period that had just closed. MONTHLY was retried all month
     * only because "last month" stays the same for a month.
     */
    List<Period> periodsToConsider(LocalDate today, Merchant m) {
        Merchant.BillingCycle cycle = m.getBillingCycle();
        LocalDate floor = walkBackFloor(today, m);
        List<Period> out = new ArrayList<>();
        LocalDate end = previousPeriodEnd(today, cycle);
        while (true) {
            LocalDate start = periodStartFor(end, cycle);
            out.add(new Period(start, end));
            end = start.minusDays(1);
            if (end.isBefore(floor)) {
                return out;
            }
        }
    }

    /**
     * The earliest last day an earlier period may have to be walked back to:
     * the latest of {@code today - catch-up-days} (the look-back), the
     * configured {@code catch-up-from} (no history the old run had already
     * decided: the default is the day this shipped) and the day the merchant was
     * created (nothing to bill before it existed).
     */
    LocalDate walkBackFloor(LocalDate today, Merchant m) {
        LoyaltyProperties.Invoice cfg = props.invoice();
        LocalDate floor = today.minusDays(cfg.catchUpDays());
        LocalDate configured = cfg.catchUpFloor();
        if (configured != null && configured.isAfter(floor)) {
            floor = configured;
        }
        if (m.getCreatedAt() != null) {
            LocalDate created = m.getCreatedAt().atZone(ZoneOffset.UTC).toLocalDate();
            if (created.isAfter(floor)) {
                floor = created;
            }
        }
        return floor;
    }

    /**
     * What of {@code period} is still unbilled, given the merchant's invoices:
     * the whole period when none overlaps it; nothing when one reaches its last
     * day; otherwise the days after the latest invoice that overlaps it.
     *
     * <p>Overlap, not the exact period, so no day is billed twice: a merchant
     * switched from DAILY to MONTHLY has its days already billed, and the month
     * is billed from the day after the last of them. Before FC-80 the whole month
     * was billed again on top. Days before an overlapping invoice that no
     * invoice covers stay unbilled (an operator can generate them).
     */
    static Period unbilledPart(Period period, List<Period> invoiced) {
        LocalDate coveredTo = null;
        for (Period inv : invoiced) {
            if (period.overlaps(inv.start(), inv.end())
                    && (coveredTo == null || inv.end().isAfter(coveredTo))) {
                coveredTo = inv.end();
            }
        }
        if (coveredTo == null) {
            return period;
        }
        if (!coveredTo.isBefore(period.end())) {
            return null;
        }
        return new Period(coveredTo.plusDays(1), period.end());
    }

    /**
     * Run the periodic job: generate one PENDING invoice per active merchant for
     * each closed period it has not been billed for (FC-80: the period that
     * closed most recently and, walking back, earlier ones the run missed; see
     * {@link #periodsToConsider}).
     *
     * <p><b>Each merchant's invoice is its own transaction.</b> The run used to be
     * ONE transaction for every merchant, so a single merchant whose invoice
     * could not be written rolled back every invoice of the night, and the next
     * night's run started over from nothing. Now a merchant that fails is rolled
     * back alone, logged, and counted on {@value #RUN_FAILED_METRIC}; the others
     * commit, each firing its own {@code InvoiceGeneratedEvent} on its own
     * commit. A failed merchant is retried by the next run: nothing was
     * written for it, and its period is still within the walk-back.
     *
     * <p><b>The reads are batched, not per merchant.</b> Every invoice of the
     * run's merchants that could overlap a period it looks at is read in one
     * query; then, once per distinct billing window, every voucher issued and
     * every voucher USE in it (two queries), plus the merchants and the rules. A
     * merchant with nothing to bill costs no query at all; one that is billed
     * costs its own short write transaction (a re-check that no invoice covers
     * the window, the two points sums, the insert, the stamp).
     *
     * <p>Runs with NO surrounding transaction ({@code NOT_SUPPORTED}): the
     * per-merchant transactions must be top-level so each commits by itself.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public int runPeriodicForAllMerchants(LocalDate today) {
        RunPlan plan = preloadTx.execute(status -> planRun(today));
        int created = 0;
        int failed = 0;
        for (PlannedInvoice p : plan == null ? List.<PlannedInvoice>of() : plan.billable()) {
            try {
                Invoice saved = perMerchantTx.execute(status -> writePlanned(p));
                if (saved != null) {
                    created++;
                }
            } catch (LoyaltyException e) {
                if ("INVOICE_EXISTS".equals(e.getCode())) {
                    // Another writer (a manual generate) invoiced this exact
                    // period between the re-check and the insert, and V77's
                    // unique index refused the second row: billed, not a failure.
                    log.info("Invoice run: merchant {} was invoiced for [{}, {}] by another writer meanwhile",
                            p.merchant().getId(), p.periodStart(), p.periodEnd());
                } else {
                    failed += failOne(p, e);
                }
            } catch (RuntimeException e) {
                failed += failOne(p, e);
            }
        }
        if (failed > 0) {
            log.warn("Invoice run finished with {} invoice(s) created and {} merchant(s) failed",
                    created, failed);
        }
        return created;
    }

    private int failOne(PlannedInvoice p, RuntimeException e) {
        // Rolled back alone (the template rolls back on a runtime exception
        // before rethrowing it); the rest of the run goes on.
        runFailures.increment();
        log.error("Invoice run: could not invoice merchant {} for [{}, {}] — rolled back, "
                        + "will be retried by the next run",
                p.merchant().getId(), p.periodStart(), p.periodEnd(), e);
        return 1;
    }

    /** One merchant's billable window, priced from the pre-load. */
    private record PlannedInvoice(Merchant merchant, LocalDate periodStart, LocalDate periodEnd,
                                  Billing billing) {}

    private record RunPlan(List<PlannedInvoice> billable) {}

    /**
     * The batched pre-load: every active merchant and the closed periods it is
     * looked at for; one query for the invoices that could cover them; then,
     * per distinct unbilled window, the face values of every voucher issued in
     * it and every voucher use (amount + first-use flag) redeemed in it; and
     * every rule of the merchants' tenants. Then prices each merchant's window in
     * memory through the same {@link Billing#of} as {@link #generate}, keeping
     * only the windows that owe something.
     */
    private RunPlan planRun(LocalDate today) {
        Map<UUID, Merchant> active = new LinkedHashMap<>();
        Map<UUID, List<Period>> candidates = new HashMap<>();
        Set<UUID> tenantIds = new HashSet<>();
        LocalDate earliest = null;
        for (Merchant m : merchants.findAll()) {
            if (m.getStatus() != Merchant.Status.ACTIVE) continue;
            List<Period> periods = periodsToConsider(today, m);
            active.put(m.getId(), m);
            candidates.put(m.getId(), periods);
            tenantIds.add(m.getTenantId());
            LocalDate oldest = periods.get(periods.size() - 1).start();
            if (earliest == null || oldest.isBefore(earliest)) {
                earliest = oldest;
            }
        }
        if (active.isEmpty()) {
            return new RunPlan(List.of());
        }

        Map<UUID, List<Period>> invoiced = new HashMap<>();
        for (Object[] r : invoices.findPeriodsEndingOnOrAfter(active.keySet(), earliest)) {
            invoiced.computeIfAbsent((UUID) r[0], k -> new ArrayList<>())
                    .add(new Period((LocalDate) r[1], (LocalDate) r[2]));
        }

        // The unbilled windows, grouped so each distinct window is read once.
        Map<Period, List<Merchant>> windows = new LinkedHashMap<>();
        for (Merchant m : active.values()) {
            List<Period> theirs = invoiced.getOrDefault(m.getId(), List.of());
            for (Period candidate : candidates.get(m.getId())) {
                Period unbilled = unbilledPart(candidate, theirs);
                if (unbilled != null) {
                    windows.computeIfAbsent(unbilled, k -> new ArrayList<>()).add(m);
                }
            }
        }
        if (windows.isEmpty()) {
            return new RunPlan(List.of());
        }

        Map<UUID, List<LoyaltyRule>> rulesByTenant = new HashMap<>();
        for (LoyaltyRule r : rules.findByTenantIdIn(tenantIds)) {
            rulesByTenant.computeIfAbsent(r.getTenantId(), k -> new ArrayList<>()).add(r);
        }
        // InnBucks' fee schedules for every tenant in the run: one query.
        PlatformFeeBook feeBook = feeBooks.forTenants(tenantIds);

        List<PlannedInvoice> billable = new ArrayList<>();
        for (Map.Entry<Period, List<Merchant>> w : windows.entrySet()) {
            Period window = w.getKey();
            List<UUID> ids = w.getValue().stream().map(Merchant::getId).toList();
            // Same bounds generate() uses: [start 00:00Z, end+1 00:00Z], BETWEEN.
            Instant from = window.start().atStartOfDay().toInstant(ZoneOffset.UTC);
            Instant to = window.end().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);

            Map<UUID, List<BigDecimal>> issued = faceValuesByMerchant(vouchers.issuedFaceValuesBetween(ids, from, to));
            // Uses in the same [from, to) generate() bills them over.
            Map<UUID, List<EffectiveFees.RedemptionUse>> redeemed =
                    usesByMerchant(redemptions.usesBetweenForMerchants(ids, from, to));

            for (Merchant m : w.getValue()) {
                try {
                    Billing billing = Billing.of(m,
                            EffectiveFees.applicable(rulesByTenant.get(m.getTenantId()), m.getId(),
                                    TransactionType.PURCHASE),
                            feeBook,
                            issued.getOrDefault(m.getId(), List.of()),
                            redeemed.getOrDefault(m.getId(), List.of()));
                    if (billing.billable()) {
                        billable.add(new PlannedInvoice(m, window.start(), window.end(), billing));
                    }
                } catch (RuntimeException e) {
                    // A merchant whose fees cannot be priced fails alone, like a
                    // merchant whose invoice cannot be written.
                    runFailures.increment();
                    log.error("Invoice run: could not price merchant {} for [{}, {}] — skipped, "
                            + "will be retried by the next run", m.getId(), window.start(), window.end(), e);
                }
            }
        }
        return new RunPlan(billable);
    }

    private static Map<UUID, List<EffectiveFees.RedemptionUse>> usesByMerchant(List<Object[]> rows) {
        Map<UUID, List<EffectiveFees.RedemptionUse>> out = new HashMap<>();
        for (Object[] r : rows) {
            out.computeIfAbsent((UUID) r[0], k -> new ArrayList<>()).add(EffectiveFees.RedemptionUse.of(r, 1));
        }
        return out;
    }

    private static Map<UUID, List<BigDecimal>> faceValuesByMerchant(List<Object[]> rows) {
        Map<UUID, List<BigDecimal>> out = new HashMap<>();
        for (Object[] r : rows) {
            out.computeIfAbsent((UUID) r[0], k -> new ArrayList<>()).add((BigDecimal) r[2]);
        }
        return out;
    }

    /**
     * One merchant's write, inside its own transaction. Re-checks that no
     * invoice covers any day of the window — a manual
     * {@code POST /loyalty/invoices/generate} may have landed after the
     * pre-load — and returns {@code null} (nothing written) if one does. V77's
     * unique index backs the exact-period case against a write in between.
     */
    private Invoice writePlanned(PlannedInvoice p) {
        Merchant m = p.merchant();
        if (invoices.findOverlapping(m.getId(), p.periodStart(), p.periodEnd()).isPresent()) {
            return null;
        }
        return persist(m, p.periodStart(), p.periodEnd(), p.billing());
    }

    /** True when {@code e} is V77's unique index refusing a second invoice for one period. */
    static boolean isDuplicatePeriod(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException cve
                    && UNIQUE_PERIOD_INDEX.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
            String msg = t.getMessage();
            if (msg != null && msg.contains(UNIQUE_PERIOD_INDEX)) {
                return true;
            }
        }
        return false;
    }

    public static Dtos.InvoiceResponse toResponse(Invoice inv) {
        return new Dtos.InvoiceResponse(inv.getId(), inv.getInvoiceNumber(), inv.getMerchantId(),
                inv.getPeriodStart(), inv.getPeriodEnd(), inv.getPointsIssued(),
                inv.getPointsRedeemed(), inv.getVouchersIssued(), inv.getVouchersRedeemed(),
                inv.getTotalAmount(), inv.getCurrency(), inv.getStatus().name(), inv.getPaidAt());
    }
}

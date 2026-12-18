package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.VoucherListDtos;
import com.innbucks.loyaltyservice.entity.LoyaltyUser;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Voucher;
import com.innbucks.loyaltyservice.entity.VoucherList;
import com.innbucks.loyaltyservice.entity.VoucherListRow;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.VoucherListRepository;
import com.innbucks.loyaltyservice.repository.VoucherListRowRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.util.PersonNames;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Issues vouchers to a list of named people (V73, FC-64, owner's go
 * 2026-12-08): one voucher per CSV line, assigned to that line's phone and
 * name, each message queued for {@code VoucherListDeliveryJob}.
 *
 * <p>The order of {@link #create} is part of the contract:
 * <ol>
 *   <li>the caller must administer the merchant (as /issue), and an escrow
 *       merchant is refused (as /issue);</li>
 *   <li>the reference is required, then the (tenant, merchant, reference) lock
 *       is taken and a list already uploaded under it is RETURNED, so a retry
 *       issues nothing whatever file it carries;</li>
 *   <li>the sender name and phone are checked, then the money terms are
 *       resolved once (currency, the rate in force, expiry and scope from
 *       rules), refusing what /issue refuses;</li>
 *   <li>only now is the file read ({@link Upload}); every line is validated,
 *       and any bad line refuses the whole list;</li>
 *   <li>only then are holders found or created, vouchers issued and the lines
 *       queued, all in this one transaction: nothing is issued unless all of
 *       it is.</li>
 * </ol>
 * No remote call runs here, and no message is sent here: the queue sends them,
 * after this transaction has committed, because it only ever sees committed
 * lines.
 */
@Service
@Transactional
@Slf4j
public class VoucherListService {

    /** The most lines a list may ever have, whatever the configuration says. */
    public static final int HARD_MAX_ROWS = 1000;
    /** Lines a list may have when nothing is configured (until the WhatsApp gateway confirms our daily limit). */
    public static final int DEFAULT_MAX_ROWS = 200;
    public static final int MAX_REFERENCE = 100;
    public static final int MAX_SENDER_NAME = PersonNames.MAX_LENGTH;
    /** The voucher's {@code sender_phone} column. */
    public static final int MAX_SENDER_PHONE = 32;

    /**
     * The uploaded file, read only when {@link #create} needs it: after the
     * caller's authority, the reference replay and the money terms. A
     * functional interface so the controller can hand over the multipart part
     * unread.
     */
    @FunctionalInterface
    public interface Upload {
        /** The file's bytes, or null when no file was sent. */
        byte[] read() throws java.io.IOException;
    }

    private final VoucherListRepository lists;
    private final VoucherListRowRepository rows;
    private final VoucherService voucherService;
    private final UserService userService;
    private final MerchantAuthz merchantAuthz;
    private final int maxRows;

    // The kill switches (2026-12-18). Setter-injected: a VoucherListService built by hand in a
    // unit test checks nothing, exactly as before.
    private KillSwitches killSwitches = KillSwitches.allOpen();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setKillSwitches(KillSwitches killSwitches) {
        this.killSwitches = killSwitches == null ? KillSwitches.allOpen() : killSwitches;
    }

    public VoucherListService(VoucherListRepository lists,
                              VoucherListRowRepository rows,
                              VoucherService voucherService,
                              UserService userService,
                              MerchantAuthz merchantAuthz,
                              @Value("${loyalty.voucher.list-max-rows:" + DEFAULT_MAX_ROWS + "}") int maxRows) {
        this.lists = lists;
        this.rows = rows;
        this.voucherService = voucherService;
        this.userService = userService;
        this.merchantAuthz = merchantAuthz;
        this.maxRows = effectiveMaxRows(maxRows);
        if (maxRows > HARD_MAX_ROWS) {
            log.warn("loyalty.voucher.list-max-rows={} is above the hard maximum; lists are capped at {}",
                    maxRows, HARD_MAX_ROWS);
        }
    }

    /** The configured cap, kept between 1 and {@link #HARD_MAX_ROWS}; non-positive means the default. */
    static int effectiveMaxRows(int configured) {
        if (configured <= 0) {
            return DEFAULT_MAX_ROWS;
        }
        return Math.min(configured, HARD_MAX_ROWS);
    }

    public int maxRows() {
        return maxRows;
    }

    /** What {@link #create} answers: the list, and whether it was an earlier upload's. */
    public record Created(VoucherListDtos.VoucherListResponse list, boolean replayed) {
    }

    public Created create(UUID tenantId, VoucherListDtos.ListTermsRequest req, Upload file) {
        Merchant merchant = merchantAuthz.requireCallerAdministersMerchant(
                tenantId, CallerDetails.resolveMerchantId(req.merchantId()));
        VoucherService.requireNotEscrow(merchant);
        String reference = requireReference(req.reference());

        lists.lockReference(tenantId.toString(), merchant.getId().toString(), reference);
        Optional<VoucherList> existing =
                lists.findByTenantIdAndMerchantIdAndReference(tenantId, merchant.getId(), reference);
        if (existing.isPresent()) {
            return new Created(view(existing.get(), true), true);
        }
        // The runtime off-switch and the tenant suspension (2026-12-18, "Kill
        // switches that act"): after the replay, so a retried upload still gets
        // its list back, and before a line is read or a voucher issued.
        killSwitches.require(KillSwitches.Feature.VOUCHER_ISSUE);
        killSwitches.requireTenantOpen(tenantId);

        String senderName = cleanSenderName(req.senderName());
        String senderPhone = cleanSenderPhone(req.senderPhone());
        VoucherService.ListTerms terms = voucherService.prepareListTerms(tenantId, merchant, req.currency());
        List<VoucherListCsv.Line> lines = VoucherListCsv.parse(readFile(file), maxRows, this::canonicalPhone,
                userService::isLocalMobile);

        Map<String, LoyaltyUser> holders = userService.findOrCreatePendingAll(
                tenantId, lines.stream().map(VoucherListCsv.Line::phone).toList(), merchant.getId());
        List<VoucherService.ListRecipient> recipients = new ArrayList<>(lines.size());
        BigDecimal total = BigDecimal.ZERO;
        for (VoucherListCsv.Line line : lines) {
            recipients.add(new VoucherService.ListRecipient(holders.get(line.phone()).getId(),
                    line.phone(), line.name(), line.amount()));
            total = total.add(line.amount());
        }
        List<Voucher> issued = voucherService.issueForList(tenantId, merchant, terms,
                senderName, senderPhone, recipients);

        Instant now = Instant.now();
        VoucherList list = new VoucherList();
        list.setTenantId(tenantId);
        list.setMerchantId(merchant.getId());
        list.setReference(reference);
        list.setCurrency(terms.currency());
        list.setSenderName(issued.get(0).getSenderName());
        list.setSenderPhone(issued.get(0).getSenderPhone());
        list.setRowCount(lines.size());
        list.setTotalValue(total);
        list.setCreatedByUserId(CallerDetails.currentUserId());
        list.setCreatedByPhone(CallerDetails.currentUnprovenPhoneClaim());
        list.setCreatedByEmail(CallerDetails.currentEmail());
        list.setCreatedAt(now);
        lists.save(list);

        List<VoucherListRow> saved = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            VoucherListCsv.Line line = lines.get(i);
            Voucher v = issued.get(i);
            VoucherListRow row = new VoucherListRow();
            row.setListId(list.getId());
            row.setLineNumber(line.lineNumber());
            row.setPhone(line.phone());
            row.setName(v.getAssigneeName());
            row.setAmount(line.amount());
            row.setVoucherId(v.getId());
            row.setStatus(VoucherListRow.Status.QUEUED);
            row.setNextAttemptAt(now);
            row.setUpdatedAt(now);
            rows.save(row);
            saved.add(row);
        }
        log.info("Voucher list id={} issued {} vouchers for merchant={} (queued for delivery)",
                list.getId(), lines.size(), merchant.getId());
        return new Created(toResponse(list, saved, false), false);
    }

    @Transactional(readOnly = true)
    public VoucherListDtos.VoucherListResponse get(UUID tenantId, UUID listId) {
        return view(requireReadable(tenantId, listId), false);
    }

    /**
     * Queues again every line whose MESSAGE failed ({@code DELIVERY_FAILED}),
     * with a fresh set of attempts. Lines whose voucher was revoked, used up or
     * transferred stay FAILED: see {@code requeueFailedDeliveries}.
     */
    public VoucherListDtos.ResendResponse resend(UUID tenantId, UUID listId) {
        VoucherList list = requireReadable(tenantId, listId);
        int requeued = rows.requeueFailedDeliveries(list.getId(), Instant.now());
        if (requeued > 0) {
            log.info("Voucher list id={} resend queued {} lines again", list.getId(), requeued);
        }
        return new VoucherListDtos.ResendResponse(requeued, view(list, false));
    }

    private VoucherList requireReadable(UUID tenantId, UUID listId) {
        VoucherList list = lists.findById(listId)
                .filter(l -> l.getTenantId().equals(tenantId))
                .orElseThrow(() -> LoyaltyException.notFound("voucher list"));
        merchantAuthz.requireCallerAdministersMerchant(tenantId, list.getMerchantId());
        return list;
    }

    private VoucherListDtos.VoucherListResponse view(VoucherList list, boolean replayed) {
        return toResponse(list, rows.findByListIdOrderByLineNumberAsc(list.getId()), replayed);
    }

    static VoucherListDtos.VoucherListResponse toResponse(VoucherList list, List<VoucherListRow> lineRows,
                                                         boolean replayed) {
        int queued = 0;
        int sent = 0;
        int failed = 0;
        List<VoucherListDtos.Row> out = new ArrayList<>(lineRows.size());
        for (VoucherListRow r : lineRows) {
            switch (r.getStatus()) {
                case QUEUED -> queued++;
                case SENT -> sent++;
                case FAILED -> failed++;
            }
            out.add(new VoucherListDtos.Row(r.getLineNumber(), r.getPhone(), r.getName(), money(r.getAmount()),
                    r.getVoucherId(), r.getStatus().name(),
                    r.getChannel() == null ? null : r.getChannel().name(),
                    r.getAttempts(), r.getNextAttemptAt(), r.getSentAt(), r.getFailureCode(),
                    r.getFailureReason(),
                    r.getStatus() == VoucherListRow.Status.FAILED
                            && VoucherListRow.DELIVERY_FAILED.equals(r.getFailureCode())));
        }
        return new VoucherListDtos.VoucherListResponse(list.getId(), list.getReference(), list.getMerchantId(),
                list.getCurrency(), list.getSenderName(), list.getSenderPhone(), list.getRowCount(),
                money(list.getTotalValue()), list.getCreatedAt(), replayed,
                new VoucherListDtos.Counts(queued, sent, failed), out);
    }

    private static BigDecimal money(BigDecimal amount) {
        return amount == null ? null : amount.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    static String requireReference(String raw) {
        String reference = raw == null ? "" : raw.strip();
        if (reference.isEmpty()) {
            throw LoyaltyException.badRequest("LIST_REFERENCE_REQUIRED",
                    "Give the list a reference. Uploading again with the same reference returns this list "
                            + "instead of issuing it twice.");
        }
        if (reference.length() > MAX_REFERENCE
                || reference.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                        || Character.getType(cp) == Character.FORMAT)) {
            throw LoyaltyException.badRequest("LIST_REFERENCE_INVALID",
                    "The reference must be at most " + MAX_REFERENCE + " characters, on one line.");
        }
        return reference;
    }

    private static String cleanSenderName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        // FC-82: the rule every name in a customer message follows (PersonNames).
        // A link is the standard "Validation failed" on senderName; the length
        // keeps the code this endpoint already answered with.
        String name = PersonNames.normalize(raw);
        if (name != null && name.length() > MAX_SENDER_NAME && !PersonNames.containsLink(name)) {
            throw LoyaltyException.badRequest("LIST_SENDER_NAME_TOO_LONG",
                    "The sender name can be at most " + MAX_SENDER_NAME + " characters.");
        }
        PersonNames.Check names = PersonNames.check();
        names.clean("senderName", raw);
        names.throwIfInvalid();
        return name;
    }

    /**
     * The sender phone, checked BEFORE anything is read or written: it is stored
     * on every voucher ({@code sender_phone VARCHAR(32)}), canonical when it
     * parses and as typed when it does not (as /issue), so a longer value would
     * only fail at the flush, as a 409 that reads like "already done" for a list
     * that issued nothing.
     */
    static String cleanSenderPhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String phone = raw.strip();
        if (phone.length() > MAX_SENDER_PHONE
                || phone.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                        || Character.getType(cp) == Character.FORMAT)) {
            throw LoyaltyException.badRequest("LIST_SENDER_PHONE_INVALID",
                    "The sender phone must be at most " + MAX_SENDER_PHONE + " characters, on one line.");
        }
        return phone;
    }

    private static byte[] readFile(Upload file) {
        if (file == null) {
            return null;
        }
        try {
            return file.read();
        } catch (java.io.IOException e) {
            throw LoyaltyException.badRequest("LIST_FILE_UNREADABLE",
                    "The uploaded file could not be read. Upload it again.");
        }
    }

    private Optional<String> canonicalPhone(String raw) {
        try {
            return Optional.ofNullable(userService.normalizePhone(raw));
        } catch (LoyaltyException notAPhone) {
            return Optional.empty();
        }
    }
}

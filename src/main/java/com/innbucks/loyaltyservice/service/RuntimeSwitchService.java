package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.RuntimeSwitchDtos;
import com.innbucks.loyaltyservice.entity.RuntimeSwitchChange;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.RuntimeSwitchChangeRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.util.AfterCommit;
import com.innbucks.loyaltyservice.util.HtmlSanitizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SUPER_ADMIN's runtime off-switches (V86): read them, change one with a reason,
 * read the record. The gate itself is {@link KillSwitches}. Every change is one
 * append-only row (who, when, why) and a WARN line; nothing is ever rewritten.
 */
@Slf4j
@Service
public class RuntimeSwitchService {

    /** The most history rows one read returns. */
    static final int MAX_HISTORY = 200;

    private static final Map<KillSwitches.Feature, String> PAUSES = Map.of(
            KillSwitches.Feature.TRANSFERS,
            "Points transfers: POST /loyalty/transfer, transfer QR issue and consume, the public test send.",
            KillSwitches.Feature.ADJUSTMENTS,
            "Points adjustments: POST /loyalty/transactions/adjust and the support portal's adjustment.",
            KillSwitches.Feature.EXPORTS,
            "CSV exports: /loyalty/reports/transactions/export, /reports/vouchers/export and /export/operator.",
            KillSwitches.Feature.VOUCHER_ISSUE,
            "New vouchers: issue, bulk issue, voucher lists, voucher purchase orders and the partner API's "
                    + "generate. Paid orders still get their voucher.",
            KillSwitches.Feature.CUSTOMER_MESSAGES,
            "Every SMS / WhatsApp to a customer is skipped (counted), and the support portal's send and "
                    + "voucher resend are refused. Nothing else is refused.");

    private final RuntimeSwitchChangeRepository changes;
    private final KillSwitches killSwitches;

    public RuntimeSwitchService(RuntimeSwitchChangeRepository changes, KillSwitches killSwitches) {
        this.changes = changes;
        this.killSwitches = killSwitches;
    }

    @Transactional(readOnly = true)
    public List<RuntimeSwitchDtos.SwitchView> list() {
        Map<KillSwitches.Feature, RuntimeSwitchChange> latest = new HashMap<>();
        for (RuntimeSwitchChange c : changes.findLatestPerSwitch()) {
            KillSwitches.Feature.byKey(c.getSwitchName()).ifPresent(f -> latest.put(f, c));
        }
        List<RuntimeSwitchDtos.SwitchView> out = new ArrayList<>();
        for (KillSwitches.Feature f : KillSwitches.Feature.values()) {
            out.add(view(f, latest.get(f)));
        }
        return out;
    }

    @Transactional
    public RuntimeSwitchDtos.SwitchView set(String name, boolean enabled, String rawReason) {
        KillSwitches.Feature feature = feature(name);
        String reason = rawReason == null ? "" : HtmlSanitizer.stripAll(rawReason).strip();
        if (reason.length() < 3) {
            throw LoyaltyException.badRequest("REASON_REQUIRED", "Say why the switch is changed.");
        }
        if (reason.length() > 500) {
            reason = reason.substring(0, 500);
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String who = auth == null || auth.getName() == null ? "unknown" : auth.getName();
        if (who.length() > 200) {
            who = who.substring(0, 200);
        }
        RuntimeSwitchChange c = new RuntimeSwitchChange();
        c.setSwitchName(feature.key());
        c.setEnabled(enabled);
        c.setReason(reason);
        c.setChangedBy(who);
        c.setChangedById(CallerDetails.currentUserId());
        c.setChangedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        changes.save(c);
        // WARN, never INFO: a pulled switch is an incident somebody will look for.
        log.warn("RUNTIME SWITCH {} turned {} by {}: {}", feature.key(), enabled ? "ON" : "OFF", who, reason);
        // This replica sees it at once; the others within loyalty.kill-switches.switch-ttl.
        AfterCommit.run(killSwitches::reload);
        return view(feature, c);
    }

    @Transactional(readOnly = true)
    public List<RuntimeSwitchDtos.SwitchChangeView> history(String name, int limit) {
        int size = Math.max(1, Math.min(limit, MAX_HISTORY));
        List<RuntimeSwitchChange> rows = name == null || name.isBlank()
                ? changes.findAllByOrderByIdDesc(PageRequest.of(0, size))
                : changes.findBySwitchNameOrderByIdDesc(feature(name).key(), PageRequest.of(0, size));
        return rows.stream()
                .map(c -> new RuntimeSwitchDtos.SwitchChangeView(c.getId(), c.getSwitchName(), c.isEnabled(),
                        c.getReason(), c.getChangedBy(), c.getChangedAt()))
                .toList();
    }

    static KillSwitches.Feature feature(String name) {
        return KillSwitches.Feature.byKey(name == null ? "" : name.strip())
                .orElseThrow(() -> LoyaltyException.badRequest("UNKNOWN_SWITCH",
                        "No such switch. Use one of: transfers, adjustments, exports, voucherIssue, "
                                + "customerMessages."));
    }

    private static RuntimeSwitchDtos.SwitchView view(KillSwitches.Feature f, RuntimeSwitchChange c) {
        return new RuntimeSwitchDtos.SwitchView(f.key(), c == null || c.isEnabled(), PAUSES.get(f),
                c == null ? null : c.getReason(), c == null ? null : c.getChangedBy(),
                c == null ? null : c.getChangedAt());
    }
}

package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.config.DataExposureMetrics;
import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.dto.PageResponse;
import com.innbucks.loyaltyservice.security.AccessPolicy;
import com.innbucks.loyaltyservice.security.CallerDetails;
import com.innbucks.loyaltyservice.util.MsisdnMasking;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;

/**
 * What the per-shop points report ({@code GET /loyalty/reports/points/shop/{shopId}})
 * shows of its customers' phone numbers (2026-12-17, bot-abuse batch 5). Every
 * phone in it, {@code byPhone} and each transaction's, used to be whole for
 * every reader, a cashier and a till's POS key included: the shop's whole
 * customer list for anyone at a till.
 *
 * <ul>
 *   <li><b>Staff</b> (SHOP_ADMIN, MERCHANT_ADMIN, SUPER_ADMIN,
 *       {@code loyalty-reports:read}): whole phones, as before.</li>
 *   <li><b>A cashier signed in as a person</b> (SHOP_USER, not a POS key):
 *       every phone masked to its last four digits ({@link MsisdnMasking}, the
 *       till balance lookup's {@code phoneMasked}). Always.</li>
 *   <li><b>A POS key</b> (a till's API-key token; a partner till integration
 *       such as GAAP's may call this, and nothing may change for partners):
 *       whole phones unless the host sets
 *       {@code loyalty.pos.shop-report-mask-for-pos-keys}
 *       ({@code LOYALTY_SHOP_REPORT_MASK_FOR_POS_KEYS}, default false). Every
 *       call is counted, and a WARN names the key at most once an hour, so we
 *       learn whether any till uses the report before masking it.</li>
 * </ul>
 *
 * <p>Applied to the answer after it is built: the queries, the totals and the
 * order are the same for every reader. Masking two phones with the same last
 * four digits gives two rows that read alike; that is what masking means.
 */
@Component
public class ShopReportPhones {

    private static final Logger log = LoggerFactory.getLogger(ShopReportPhones.class);

    private final DataExposureMetrics metrics;
    private final boolean maskForPosKeys;
    private final LimitBreaches warnings;

    @Autowired
    public ShopReportPhones(DataExposureMetrics metrics,
                            @Value("${loyalty.pos.shop-report-mask-for-pos-keys:false}") boolean maskForPosKeys) {
        this(metrics, maskForPosKeys, Clock.systemUTC());
    }

    ShopReportPhones(DataExposureMetrics metrics, boolean maskForPosKeys, Clock clock) {
        this.metrics = metrics;
        this.maskForPosKeys = maskForPosKeys;
        // Only its once-an-hour-per-subject warning is used; it counts nothing.
        this.warnings = new LimitBreaches(log, "Shop points report", null, clock);
    }

    /** The report as this caller may see it. Never throws for a null report. */
    public Dtos.ShopPointsReport forCaller(Dtos.ShopPointsReport report) {
        AccessPolicy.ShopReportReader reader = AccessPolicy.shopReportReader();
        boolean mask = switch (reader) {
            case STAFF -> false;
            case CASHIER -> true;
            case POS_KEY -> maskForPosKeys;
        };
        metrics.incShopReportPhones(switch (reader) {
            case STAFF -> DataExposureMetrics.CALLER_STAFF;
            case CASHIER -> DataExposureMetrics.CALLER_CASHIER;
            case POS_KEY -> DataExposureMetrics.CALLER_POS_KEY;
        }, mask);
        if (reader == AccessPolicy.ShopReportReader.POS_KEY) {
            String key = String.valueOf(CallerDetails.currentUserId());
            if (warnings.firstWarningThisHour("pos-key " + key)) {
                log.warn("Shop points report read by POS key {} for shop {}: customer phones {} "
                                + "(every call is counted on loyalty.report.shop_points.phones)",
                        key, report == null ? null : report.subjectId(),
                        mask ? "masked" : "returned WHOLE (LOYALTY_SHOP_REPORT_MASK_FOR_POS_KEYS=false)");
            }
        }
        return mask ? masked(report) : report;
    }

    /** Every phone in the report masked; nothing else changed. */
    static Dtos.ShopPointsReport masked(Dtos.ShopPointsReport r) {
        if (r == null) {
            return null;
        }
        List<Dtos.PointsByPhoneRow> byPhone = r.byPhone() == null ? null : r.byPhone().stream()
                .map(p -> new Dtos.PointsByPhoneRow(mask(p.phoneNumber()), p.pointsIssued(), p.pointsRedeemed(),
                        p.netPoints(), p.transactionCount()))
                .toList();
        PageResponse<Dtos.ShopTransactionDetail> txns = r.transactions();
        if (txns != null && txns.getContent() != null) {
            List<Dtos.ShopTransactionDetail> rows = txns.getContent().stream()
                    .map(t -> new Dtos.ShopTransactionDetail(t.id(), t.createdAt(), t.type(), t.status(),
                            mask(t.phoneNumber()), t.userId(), t.shopId(), t.shopName(), t.amount(), t.currency(),
                            t.pointsAwarded(), t.direction(), t.reference(), t.merchantId(), t.ruleId(),
                            t.campaignId()))
                    .toList();
            txns = PageResponse.<Dtos.ShopTransactionDetail>builder()
                    .content(rows)
                    .page(txns.getPage())
                    .size(txns.getSize())
                    .totalElements(txns.getTotalElements())
                    .totalPages(txns.getTotalPages())
                    .first(txns.isFirst())
                    .last(txns.isLast())
                    .build();
        }
        return new Dtos.ShopPointsReport(r.subjectId(), r.shopName(), r.from(), r.to(), r.pointsIssued(),
                r.pointsRedeemed(), r.netPoints(), r.transactionCount(), byPhone, r.byPhoneTotal(), txns);
    }

    /** A null phone stays null (a transaction whose account is gone). */
    private static String mask(String phone) {
        return phone == null ? null : MsisdnMasking.mask(phone);
    }
}

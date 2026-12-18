package com.innbucks.loyaltyservice.config;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Refuses to boot on an adjustment ceiling of 0, a negative one, or a blank one
 * (2026-12-18, "Kill switches that act" in CLAUDE.md).
 *
 * <p>{@code loyalty.adjustment.max-per-adjustment} ({@code LOYALTY_MAX_PER_ADJUSTMENT},
 * default 5000) and {@code max-daily-per-operator}
 * ({@code LOYALTY_MAX_DAILY_ADJUSTMENT_PER_OPERATOR}, default 20000) used to read
 * 0 (or blank, or negative) as "no ceiling". That is an inversion an operator
 * reaches for exactly when they want the opposite: setting it to 0 in an abuse
 * wave to stop adjustments would have REMOVED the only bound on points minted
 * from nothing. So the value must be a positive number: to lift a ceiling, set a
 * large one, on purpose; to stop adjustments, pull the {@code adjustments}
 * runtime switch ({@code PUT /loyalty/admin/switches/adjustments}).
 *
 * <p>Why refuse the boot rather than make 0 mean "no adjustments": a host that set
 * 0 meant "unlimited", and silently turning that into "nobody below SUPER_ADMIN
 * may adjust" would break its staff with no signal. Refusing the boot is loud and
 * safe: on a rolling update the new pod never becomes ready and the old one keeps
 * serving, and the ERROR names the key. A host that never set either key boots
 * exactly as before (the defaults are positive). The count caps keep their
 * documented {@code 0 = off}: they bound how MANY, not how much.
 */
@Component
public class AdjustmentCeilingCheck {

    private final LoyaltyProperties props;

    public AdjustmentCeilingCheck(LoyaltyProperties props) {
        this.props = props;
    }

    @PostConstruct
    void refuseNonPositiveCeilings() {
        List<String> problems = problems(props.adjustment());
        if (!problems.isEmpty()) {
            throw new IllegalStateException(String.join(" ", problems));
        }
    }

    static List<String> problems(LoyaltyProperties.Adjustment adjustment) {
        List<String> out = new ArrayList<>(2);
        BigDecimal perAdjustment = adjustment == null ? null : adjustment.maxPerAdjustment();
        BigDecimal daily = adjustment == null ? null : adjustment.maxDailyPerOperator();
        if (perAdjustment == null || perAdjustment.signum() <= 0) {
            out.add(message("loyalty.adjustment.max-per-adjustment (LOYALTY_MAX_PER_ADJUSTMENT)", perAdjustment));
        }
        if (daily == null || daily.signum() <= 0) {
            out.add(message("loyalty.adjustment.max-daily-per-operator (LOYALTY_MAX_DAILY_ADJUSTMENT_PER_OPERATOR)",
                    daily));
        }
        return out;
    }

    private static String message(String key, BigDecimal value) {
        return key + " is " + (value == null ? "blank" : value.toPlainString())
                + ": it must be a positive number of points. 0 and blank used to mean NO ceiling; they are "
                + "refused now. To lift the ceiling set a large value on purpose; to stop adjustments pull the "
                + "'adjustments' runtime switch (PUT /loyalty/admin/switches/adjustments).";
    }
}

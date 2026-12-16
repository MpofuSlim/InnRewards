package com.innbucks.loyaltyservice.config;

/**
 * How a watch-mode-first limit runs (issuance and transfer value limits,
 * 2026-12-16). Bound from {@code off | watch | enforce} in any letter case.
 *
 * <p>Every limit that a partner could meet ships in {@link #WATCH} (owner
 * decision, 2026-12-16): it is counted and logged, and refuses nothing, so a
 * till or a partner integrating against a cell sees no change. A host moves a
 * limit to {@link #ENFORCE} only with a guide update.
 */
public enum LimitMode {

    /** Not checked at all: no query, no metric, no log line. */
    OFF,

    /**
     * Checked. A request that crosses the limit is counted
     * ({@code outcome=would_refuse}), warned about at most once an hour per
     * check and subject, and then goes on exactly as it would without the limit.
     */
    WATCH,

    /**
     * Checked. A request that crosses the limit is counted
     * ({@code outcome=refused}), warned about like WATCH, and refused before
     * anything is written.
     */
    ENFORCE;

    /** True unless {@link #OFF}: the limit is evaluated. */
    public boolean checks() {
        return this != OFF;
    }
}

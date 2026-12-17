package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.testsupport.SpendGateCallGraph;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every read that looks a customer up by phone spends the caller's lookup
 * budget (2026-12-17), read from the bytecode call graph: removing the call
 * from a handler fails this test. A new by-phone lookup belongs here, and in
 * {@link LookupBudget.Lookup}.
 */
class LookupBudgetWiringTest {

    private static final String OWNER = "com/innbucks/loyaltyservice/service/LookupBudget";
    private static final String CONTROLLERS = "com/innbucks/loyaltyservice/controller/";

    private static SpendGateCallGraph graph(String gate) throws IOException {
        return SpendGateCallGraph.ofMainClasses(OWNER, gate,
                SpendGateCallGraph.DEFERRAL_OWNER, SpendGateCallGraph.DEFERRAL_RUN);
    }

    @Test
    void everyPhoneLookup_spendsTheCallersBudget() throws IOException {
        SpendGateCallGraph spend = graph("spend");
        assertThat(spend.reachesGate(CONTROLLERS + "ShopController", "balanceLookup")).isTrue();
        assertThat(spend.reachesGate(CONTROLLERS + "VoucherController", "activeForPhone")).isTrue();
        assertThat(spend.reachesGate(CONTROLLERS + "ReportingController", "userByPhone")).isTrue();
        assertThat(spend.reachesGate(CONTROLLERS + "ReportingController", "pointsForUserByPhone")).isTrue();
        assertThat(graph("spendSupport").reachesGate(CONTROLLERS + "SupportCustomerController", "lookup"))
                .isTrue();
    }

    @Test
    void theTillsOtherCalls_spendNothing() throws IOException {
        // The guest checkout and the redeem act on a customer the till serves;
        // they are bounded by their own rules, not this budget.
        SpendGateCallGraph spend = graph("spend");
        assertThat(spend.reachesGate(CONTROLLERS + "ShopController", "guestCheckout")).isFalse();
        assertThat(spend.reachesGate(CONTROLLERS + "VoucherController", "redeem")).isFalse();
    }
}

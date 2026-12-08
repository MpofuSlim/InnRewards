package com.innbucks.loyaltyservice;

import com.innbucks.loyaltyservice.testsupport.SpendGateCallGraph;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-96: every production entry point whose call can write fraud evidence
 * ({@code FraudEvidence.record}) runs it inside {@code FraudEvidence.run}, so
 * the evidence is written after the refused work's transaction has ended and
 * never takes a second pooled connection while the first is held.
 *
 * <p>Read from the bytecode, like {@code EligibilityDeferralWiringTest}: a new
 * controller method, or a new caller of a service that refuses with evidence,
 * is found by the call graph itself. The scope may be opened in the controller
 * or in a service method that no transaction surrounds
 * ({@code VoucherService.redeemIdempotent}).
 */
class FraudEvidenceWiringTest {

    private static final String SVC = "com/innbucks/loyaltyservice/service/";

    private static SpendGateCallGraph graph() throws Exception {
        return SpendGateCallGraph.ofMainClasses(SVC + "FraudEvidence", "record", SVC + "FraudEvidence", "run");
    }

    @Test
    void everyEntryPointThatCanWriteFraudEvidence_runsInsideTheScope() throws Exception {
        assertThat(graph().entriesReachingGateOutsideTheScope())
                .as("entry points that reach FraudEvidence.record outside FraudEvidence.run — wrap the call: "
                        + "FraudEvidence.run(() -> service.call(...))")
                .isEmpty();
    }

    @Test
    void theGraphSeesTheEvidencePaths_soAnEmptyResultAboveIsNotVacuous() throws Exception {
        SpendGateCallGraph g = graph();
        assertThat(g.reachesGate(SVC + "VoucherService", "redeem")).isTrue();
        assertThat(g.reachesGate(SVC + "VoucherService", "redeemForPartner")).isTrue();
        assertThat(g.reachesGate(SVC + "TransactionService", "post")).isTrue();
        assertThat(g.reachesGate(SVC + "TransactionService", "adjust")).isTrue();
        assertThat(g.reachesGate(SVC + "TransactionService", "adjustAs")).isTrue();
        assertThat(g.reachesGate(SVC + "ShopCheckoutService", "checkout")).isTrue();
        // ...and the scope really cuts it: the idempotent redeem opens its own.
        assertThat(g.entriesReachingGateOutsideTheScope())
                .noneMatch(s -> s.startsWith("VoucherController."));
    }
}

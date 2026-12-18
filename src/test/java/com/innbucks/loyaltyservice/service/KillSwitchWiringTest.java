package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.testsupport.SpendGateCallGraph;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every door the kill switches must close reaches them, read from the bytecode
 * call graph (2026-12-18, "Kill switches that act"): removing a call fails this
 * test. A new value-moving door goes here too.
 */
class KillSwitchWiringTest {

    private static final String OWNER = "com/innbucks/loyaltyservice/service/KillSwitches";
    private static final String C = "com/innbucks/loyaltyservice/controller/";
    private static final String S = "com/innbucks/loyaltyservice/service/";

    private static SpendGateCallGraph graph(String gate) throws IOException {
        return SpendGateCallGraph.ofMainClasses(OWNER, gate,
                SpendGateCallGraph.DEFERRAL_OWNER, SpendGateCallGraph.DEFERRAL_RUN);
    }

    @Test
    void everyValueMovingDoor_asksWhetherTheTenantIsOpen() throws IOException {
        SpendGateCallGraph g = graph("requireTenantOpen");
        // Earn, burn, transfers, adjustments.
        assertThat(g.reachesGate(C + "TransactionController", "post")).isTrue();
        assertThat(g.reachesGate(C + "TransactionController", "redeem")).isTrue();
        assertThat(g.reachesGate(C + "TransactionController", "transfer")).isTrue();
        assertThat(g.reachesGate(C + "TransactionController", "adjust")).isTrue();
        assertThat(g.reachesGate(C + "SupportActionController", "adjust")).isTrue();
        assertThat(g.reachesGate(C + "ShopController", "guestCheckout")).isTrue();
        assertThat(g.reachesGate(C + "InternalMerchantLookupController", "shopCheckout")).isTrue();
        assertThat(g.reachesGate(C + "InternalMerchantLookupController", "ticketingEarn")).isTrue();
        assertThat(g.reachesGate(C + "InternalMerchantLookupController", "ticketingRedeem")).isTrue();
        // QR.
        assertThat(g.reachesGate(C + "QrController", "issue")).isTrue();
        assertThat(g.reachesGate(C + "QrController", "consume")).isTrue();
        // Vouchers: issue, redeem, transfer, lists, orders, the partner API.
        assertThat(g.reachesGate(C + "VoucherController", "issue")).isTrue();
        assertThat(g.reachesGate(C + "VoucherController", "issueBulk")).isTrue();
        assertThat(g.reachesGate(C + "VoucherController", "redeem")).isTrue();
        assertThat(g.reachesGate(C + "VoucherController", "transfer")).isTrue();
        assertThat(g.reachesGate(C + "VoucherListController", "create")).isTrue();
        assertThat(g.reachesGate(C + "VoucherPurchaseController", "create")).isTrue();
        assertThat(g.reachesGate(C + "PartnerVoucherController", "generate")).isTrue();
        assertThat(g.reachesGate(C + "PartnerVoucherController", "redeem")).isTrue();
        // The service entry points themselves, so a new door through them is covered.
        assertThat(g.reachesGate(S + "TransactionService", "post")).isTrue();
        assertThat(g.reachesGate(S + "RedemptionService", "redeemPoints")).isTrue();
        assertThat(g.reachesGate(S + "TransferService", "transfer")).isTrue();
    }

    @Test
    void theRuntimeSwitches_guardTheirFeatures() throws IOException {
        SpendGateCallGraph g = graph("require");
        assertThat(g.reachesGate(S + "TransferService", "transfer")).isTrue();
        assertThat(g.reachesGate(S + "QrService", "issue")).isTrue();
        assertThat(g.reachesGate(S + "TransactionService", "adjust")).isTrue();
        assertThat(g.reachesGate(C + "ReportingController", "exportCsv")).isTrue();
        assertThat(g.reachesGate(C + "ReportingController", "vouchersExport")).isTrue();
        assertThat(g.reachesGate(C + "ReportingController", "vouchersExportOperator")).isTrue();
        assertThat(g.reachesGate(S + "VoucherService", "issue")).isTrue();
        assertThat(g.reachesGate(S + "VoucherService", "issueBulk")).isTrue();
        assertThat(g.reachesGate(S + "VoucherListService", "create")).isTrue();
        assertThat(g.reachesGate(S + "VoucherPurchaseService", "create")).isTrue();
        assertThat(g.reachesGate("com/innbucks/loyaltyservice/service/partner/PartnerVoucherService", "generate"))
                .isTrue();
        SpendGateCallGraph support = graph("requireForSupport");
        assertThat(support.reachesGate(S + "SupportActionService", "adjust")).isTrue();
        assertThat(support.reachesGate(S + "SupportMessageService", "send")).isTrue();
        assertThat(support.reachesGate(S + "SupportMessageService", "resendVoucher")).isTrue();
        assertThat(graph("isOn").reachesGate("com/innbucks/loyaltyservice/integration/CustomerMessageGuard", "check"))
                .isTrue();
    }

    @Test
    void theBurnAndTheEarn_askWhetherThePlaceIsOpen() throws IOException {
        assertThat(graph("requireOpenForBurn").reachesGate(S + "RedemptionService", "redeemPoints")).isTrue();
        assertThat(graph("requireShopOpenForEarn").reachesGate(S + "TransactionService", "post")).isTrue();
    }

    @Test
    void readsAndCorrections_areNeverRefused() throws IOException {
        SpendGateCallGraph tenant = graph("requireTenantOpen");
        // A reversal and a revoke only take value back; reads keep working.
        assertThat(tenant.reachesGate(C + "TransactionController", "reverse")).isFalse();
        assertThat(tenant.reachesGate(C + "VoucherController", "revoke")).isFalse();
        assertThat(tenant.reachesGate(C + "ShopController", "balanceLookup")).isFalse();
        assertThat(tenant.reachesGate(C + "QrController", "status")).isFalse();
        // A paid order still gets its voucher.
        assertThat(graph("require").reachesGate(S + "VoucherPurchaseService", "internalConfirmPayment")).isFalse();
    }
}

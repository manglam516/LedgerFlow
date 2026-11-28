package com.ledgerflow.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "ledgerflow.reconciliation", name = "enabled", havingValue = "true")
class ReconciliationSchedule {
    private static final Logger log = LoggerFactory.getLogger(ReconciliationSchedule.class);
    private static final int MAX_REPORTED_DETAILS = 100;

    private final LedgerReconciliationService reconciliation;

    ReconciliationSchedule(LedgerReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelayString = "${ledgerflow.reconciliation.fixed-delay}",
            initialDelayString = "${ledgerflow.reconciliation.initial-delay}")
    void checkWallets() {
        ReconciliationReport report = reconciliation.reconcileAll(0, MAX_REPORTED_DETAILS);
        var summary = report.discrepancyCount() == 0 ? log.atInfo() : log.atWarn();
        summary.addKeyValue("event", "ledger_reconciliation")
                .addKeyValue("checked_at", report.checkedAt())
                .addKeyValue("wallets_checked", report.walletsChecked())
                .addKeyValue("discrepancy_count", report.discrepancyCount())
                .addKeyValue("details_truncated", report.hasNext())
                .log("Scheduled wallet reconciliation finished");
        for (WalletReconciliation discrepancy : report.discrepancies()) {
            log.atWarn().addKeyValue("event", "ledger_reconciliation_discrepancy")
                    .addKeyValue("checked_at", report.checkedAt())
                    .addKeyValue("wallet_id", discrepancy.walletId())
                    .addKeyValue("stored_paise", discrepancy.storedPaise())
                    .addKeyValue("ledger_paise", discrepancy.ledgerPaise())
                    .addKeyValue("account_present", discrepancy.accountPresent())
                    .log("Wallet balance discrepancy");
        }
    }
}

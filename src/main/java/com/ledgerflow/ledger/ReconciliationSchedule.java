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

    private final LedgerReconciliationService reconciliation;

    ReconciliationSchedule(LedgerReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelayString = "${ledgerflow.reconciliation.fixed-delay}",
            initialDelayString = "${ledgerflow.reconciliation.initial-delay}")
    void checkWallets() {
        ReconciliationReport report = reconciliation.reconcileAll(0, 1);
        var summary = report.discrepancyCount() == 0 ? log.atInfo() : log.atWarn();
        summary.addKeyValue("event", "ledger_reconciliation")
                .addKeyValue("checked_at", report.checkedAt())
                .addKeyValue("wallets_checked", report.walletsChecked())
                .addKeyValue("discrepancy_count", report.discrepancyCount())
                .log("Scheduled wallet reconciliation finished");
    }
}

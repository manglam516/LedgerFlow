package com.ledgerflow.ledger;

import java.time.Instant;
import java.util.List;

public record ReconciliationReport(Instant checkedAt, long walletsChecked, long discrepancyCount,
                                   int page, int size, boolean hasNext, List<WalletReconciliation> discrepancies) {
}

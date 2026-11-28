package com.ledgerflow.ledger;

import java.math.BigDecimal;
import java.util.UUID;

public record WalletReconciliation(UUID walletId, long storedPaise, BigDecimal ledgerPaise,
                                   boolean accountPresent) {
    public boolean matches() {
        return accountPresent && ledgerPaise.compareTo(BigDecimal.valueOf(storedPaise)) == 0;
    }
}

package com.ledgerflow.ledger;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

@Service
public class LedgerReconciliationService {
    private final JdbcClient jdbc;

    LedgerReconciliationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<WalletReconciliation> reconcileWallet(UUID walletId) {
        return jdbc.sql("""
                SELECT w.id, w.balance_paise, a.id IS NOT NULL AS account_present,
                       COALESCE(SUM(CASE e.direction
                           WHEN 'CREDIT' THEN e.amount_paise
                           WHEN 'DEBIT' THEN -e.amount_paise
                       END), 0) AS ledger_paise
                FROM public.wallets w
                LEFT JOIN public.accounts a ON a.wallet_id = w.id
                LEFT JOIN public.ledger_entries e ON e.account_id = a.id
                WHERE w.id = :walletId
                GROUP BY w.id, a.id
                """)
                .param("walletId", walletId)
                .query((row, index) -> new WalletReconciliation(row.getObject("id", UUID.class),
                        row.getLong("balance_paise"), row.getBigDecimal("ledger_paise"),
                        row.getBoolean("account_present")))
                .optional();
    }
}

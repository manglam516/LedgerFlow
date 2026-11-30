package com.ledgerflow.ledger;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Service
public class LedgerReconciliationService {
    private static final String WALLET_TOTALS = """
            SELECT w.id, w.balance_paise AS stored_paise, a.id IS NOT NULL AS account_present,
                   COALESCE(SUM(CASE e.direction
                       WHEN 'CREDIT' THEN e.amount_paise
                       WHEN 'DEBIT' THEN -e.amount_paise
                   END), 0) AS ledger_paise
            FROM public.wallets w
            LEFT JOIN public.accounts a ON a.wallet_id = w.id
            LEFT JOIN public.ledger_entries e ON e.account_id = a.id
            """;
    private static final String GROUP_WALLET = " GROUP BY w.id, a.id";
    private static final String MISMATCH = "(NOT account_present OR stored_paise <> ledger_paise)";

    private final JdbcClient jdbc;

    private final MeterRegistry meters;

    LedgerReconciliationService(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.meters = meters;
    }

    public Optional<WalletReconciliation> reconcileWallet(UUID walletId) {
        return jdbc.sql(WALLET_TOTALS + " WHERE w.id = :walletId" + GROUP_WALLET)
                .param("walletId", walletId)
                .query((row, index) -> new WalletReconciliation(row.getObject("id", UUID.class),
                        row.getLong("stored_paise"), row.getBigDecimal("ledger_paise"),
                        row.getBoolean("account_present")))
                .optional();
    }

    @Transactional(readOnly = true)
    public ReconciliationReport reconcileAll(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Reconciliation page or size is out of range");
        }
        // One statement gives the summary and page the same PostgreSQL MVCC snapshot.
        String sql = """
                WITH balances AS MATERIALIZED (%s),
                totals AS (
                    SELECT COUNT(*) AS wallets_checked,
                           COUNT(*) FILTER (WHERE %s) AS discrepancy_count
                    FROM balances
                )
                SELECT statement_timestamp() AS checked_at, totals.*, mismatch.*
                FROM totals
                LEFT JOIN LATERAL (
                    SELECT id, stored_paise, ledger_paise, account_present
                    FROM balances WHERE %s
                    ORDER BY id LIMIT :size OFFSET :offset
                ) mismatch ON TRUE
                ORDER BY mismatch.id
                """.formatted(WALLET_TOTALS + GROUP_WALLET, MISMATCH, MISMATCH);
        long offset = (long) page * size;
        var rows = jdbc.sql(sql).param("size", size).param("offset", offset)
                .query((row, index) -> {
                    UUID id = row.getObject("id", UUID.class);
                    var discrepancy = id == null ? null : new WalletReconciliation(id, row.getLong("stored_paise"),
                            row.getBigDecimal("ledger_paise"), row.getBoolean("account_present"));
                    return new ReportRow(row.getObject("checked_at", OffsetDateTime.class).toInstant(),
                            row.getLong("wallets_checked"), row.getLong("discrepancy_count"), discrepancy);
                }).list();
        ReportRow totals = rows.getFirst();
        var discrepancies = rows.stream().map(ReportRow::discrepancy)
                .filter(java.util.Objects::nonNull).toList();
        meters.summary("ledgerflow.reconciliation.discrepancies").record(totals.discrepancyCount());
        return new ReconciliationReport(totals.checkedAt(), totals.walletsChecked(), totals.discrepancyCount(),
                page, size, offset + size < totals.discrepancyCount(), discrepancies);
    }

    private record ReportRow(Instant checkedAt, long walletsChecked, long discrepancyCount,
                             WalletReconciliation discrepancy) {
    }
}

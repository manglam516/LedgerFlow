package com.ledgerflow.admin;

import com.ledgerflow.ledger.LedgerReconciliationService;
import com.ledgerflow.ledger.ReconciliationReport;
import com.ledgerflow.user.Role;
import com.ledgerflow.user.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.UUID;

@Service
class AdminService {
    private final JdbcClient jdbc;
    private final UserRepository users;
    private final LedgerReconciliationService reconciliation;

    AdminService(JdbcClient jdbc, UserRepository users, LedgerReconciliationService reconciliation) {
        this.jdbc = jdbc;
        this.users = users;
        this.reconciliation = reconciliation;
    }

    void requireAdmin(UUID userId) {
        if (!users.existsByIdAndRole(userId, Role.ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Administrator role is required");
        }
    }

    AdminPage<AdminUserResponse> users(Role role, String email, int page, int size) {
        validatePage(page, size);
        var sql = new StringBuilder("SELECT id, name, email, role, created_at FROM public.users WHERE TRUE");
        var parameters = new LinkedHashMap<String, Object>();
        if (role != null) {
            sql.append(" AND role = :role");
            parameters.put("role", role.name());
        }
        if (email != null) {
            sql.append(" AND email = :email");
            parameters.put("email", email.strip().toLowerCase(Locale.ROOT));
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset");
        var rows = jdbc.sql(sql.toString()).params(parameters).param("limit", size + 1).param("offset", (long) page * size)
                .query((row, index) -> new AdminUserResponse(row.getObject("id", UUID.class), row.getString("name"),
                        row.getString("email"), Role.valueOf(row.getString("role")),
                        row.getObject("created_at", OffsetDateTime.class).toInstant())).list();
        return AdminPage.of(rows, page, size);
    }

    AdminPage<AdminWalletResponse> wallets(UUID userId, Long minBalancePaise, int page, int size) {
        validatePage(page, size);
        if (minBalancePaise != null && minBalancePaise < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Minimum balance must be nonnegative");
        }
        var sql = new StringBuilder("""
                SELECT id, user_id, balance_paise, currency, created_at, updated_at
                FROM public.wallets WHERE TRUE
                """);
        var parameters = new LinkedHashMap<String, Object>();
        if (userId != null) {
            sql.append(" AND user_id = :userId");
            parameters.put("userId", userId);
        }
        if (minBalancePaise != null) {
            sql.append(" AND balance_paise >= :min");
            parameters.put("min", minBalancePaise);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset");
        var rows = jdbc.sql(sql.toString()).params(parameters).param("limit", size + 1).param("offset", (long) page * size)
                .query((row, index) -> new AdminWalletResponse(row.getObject("id", UUID.class),
                        row.getObject("user_id", UUID.class), row.getLong("balance_paise"), row.getString("currency"),
                        row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        row.getObject("updated_at", OffsetDateTime.class).toInstant())).list();
        return AdminPage.of(rows, page, size);
    }

    AdminAnalyticsResponse analytics() {
        return jdbc.sql("""
                WITH wallet_totals AS (
                    SELECT COUNT(*) AS wallet_count, COALESCE(SUM(balance_paise), 0) AS wallet_balance
                    FROM public.wallets
                ), transaction_totals AS (
                    SELECT COUNT(*) AS transaction_count,
                          COUNT(*) FILTER (WHERE transaction_type = 'TOP_UP') AS top_up_count,
                          COALESCE(SUM(amount_paise) FILTER (WHERE transaction_type = 'TOP_UP'), 0) AS top_up_volume,
                          COUNT(*) FILTER (WHERE transaction_type = 'TRANSFER') AS transfer_count,
                          COALESCE(SUM(amount_paise) FILTER (WHERE transaction_type = 'TRANSFER'), 0) AS transfer_volume,
                          COUNT(*) FILTER (WHERE transaction_type = 'REVERSAL') AS reversal_count,
                          COALESCE(SUM(amount_paise) FILTER (WHERE transaction_type = 'REVERSAL'), 0) AS reversal_volume
                    FROM public.transactions
                )
                SELECT (SELECT COUNT(*) FROM public.users) AS user_count, wallet_totals.*, transaction_totals.*,
                      top_up_volume + transfer_volume AS gross_volume,
                      top_up_volume + transfer_volume - reversal_volume AS net_volume
                FROM wallet_totals CROSS JOIN transaction_totals
                """).query((row, index) -> new AdminAnalyticsResponse("INR", row.getLong("user_count"),
                        row.getLong("wallet_count"), row.getBigDecimal("wallet_balance"),
                        row.getLong("transaction_count"),
                        new AdminAnalyticsResponse.TransactionTotals(row.getLong("top_up_count"),
                                row.getBigDecimal("top_up_volume")),
                        new AdminAnalyticsResponse.TransactionTotals(row.getLong("transfer_count"),
                                row.getBigDecimal("transfer_volume")),
                        new AdminAnalyticsResponse.TransactionTotals(row.getLong("reversal_count"),
                                row.getBigDecimal("reversal_volume")),
                        row.getBigDecimal("gross_volume"), row.getBigDecimal("net_volume"))).single();
    }

    ReconciliationReport reconcile(int page, int size) {
        validatePage(page, size);
        return reconciliation.reconcileAll(page, size);
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Page must be nonnegative and size must be 1–100");
        }
    }
}

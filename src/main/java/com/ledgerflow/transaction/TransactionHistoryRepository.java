package com.ledgerflow.transaction;

import com.ledgerflow.ledger.TransactionType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class TransactionHistoryRepository {
    private static final String POSTING_DETAILS = """
            SELECT t.id, t.transaction_type, t.amount_paise, t.currency, t.created_at,
                   t.original_transaction_id, reversal.id AS reversal_id,
                   debit_account.wallet_id AS debit_wallet_id, credit_account.wallet_id AS credit_wallet_id,
                   sender.name AS sender_name, recipient.name AS recipient_name
            FROM public.transactions t
            JOIN public.ledger_entries debit ON debit.transaction_id = t.id AND debit.direction = 'DEBIT'
            JOIN public.accounts debit_account ON debit_account.id = debit.account_id
            JOIN public.ledger_entries credit ON credit.transaction_id = t.id AND credit.direction = 'CREDIT'
            JOIN public.accounts credit_account ON credit_account.id = credit.account_id
            LEFT JOIN public.wallets sender_wallet ON sender_wallet.id = debit_account.wallet_id
            LEFT JOIN public.users sender ON sender.id = sender_wallet.user_id
            LEFT JOIN public.wallets recipient_wallet ON recipient_wallet.id = credit_account.wallet_id
            LEFT JOIN public.users recipient ON recipient.id = recipient_wallet.user_id
            LEFT JOIN public.transactions reversal ON reversal.original_transaction_id = t.id
            WHERE TRUE
            """;
    private static final String WALLET_SCOPE = """
             AND EXISTS (
                SELECT 1 FROM public.accounts owner
                JOIN public.ledger_entries involvement ON involvement.account_id = owner.id
                WHERE owner.wallet_id = :walletId AND involvement.transaction_id = t.id
             )
            """;
    private static final RowMapper<TransactionResponse> RESPONSE = (row, index) -> {
        UUID reversalId = row.getObject("reversal_id", UUID.class);
        var status = reversalId == null ? TransactionResponse.Status.COMPLETED : TransactionResponse.Status.REVERSED;
        return new TransactionResponse(row.getObject("id", UUID.class),
                TransactionType.valueOf(row.getString("transaction_type")), status,
                row.getLong("amount_paise"), row.getString("currency"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getObject("debit_wallet_id", UUID.class), row.getObject("credit_wallet_id", UUID.class),
                row.getString("sender_name"), row.getString("recipient_name"),
                row.getObject("original_transaction_id", UUID.class), reversalId);
    };

    private final JdbcClient jdbc;

    TransactionHistoryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<TransactionResponse> find(UUID walletId, UUID transactionId) {
        return jdbc.sql(POSTING_DETAILS + WALLET_SCOPE + " AND t.id = :transactionId")
                .param("walletId", walletId).param("transactionId", transactionId).query(RESPONSE).optional();
    }

    List<TransactionResponse> list(UUID walletId, TransactionType type, TransactionResponse.Status status,
                                   Instant from, Instant to, long offset, int limit) {
        var sql = new StringBuilder(POSTING_DETAILS);
        Map<String, Object> params = new LinkedHashMap<>();
        if (walletId != null) {
            sql.append(WALLET_SCOPE);
            params.put("walletId", walletId);
        }
        if (type != null) {
            sql.append(" AND t.transaction_type = :type");
            params.put("type", type.name());
        }
        if (status != null) {
            sql.append(status == TransactionResponse.Status.REVERSED
                    ? " AND reversal.id IS NOT NULL" : " AND reversal.id IS NULL");
        }
        if (from != null) {
            sql.append(" AND t.created_at >= :from");
            params.put("from", from.atOffset(ZoneOffset.UTC));
        }
        if (to != null) {
            sql.append(" AND t.created_at < :to");
            params.put("to", to.atOffset(ZoneOffset.UTC));
        }
        sql.append(" ORDER BY t.created_at DESC, t.id DESC LIMIT :limit OFFSET :offset");
        params.put("limit", limit);
        params.put("offset", offset);
        return jdbc.sql(sql.toString()).params(params).query(RESPONSE).list();
    }
}

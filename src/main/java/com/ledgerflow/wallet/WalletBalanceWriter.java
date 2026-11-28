package com.ledgerflow.wallet;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

@Service
public class WalletBalanceWriter {
    private final JdbcClient jdbc;

    WalletBalanceWriter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void applyPosting(UUID debitWalletId, UUID creditWalletId, long amountPaise) {
        if (amountPaise <= 0) {
            throw new IllegalArgumentException("Posting amount must be positive");
        }
        List<UUID> walletIds = debitWalletId == null ? List.of(creditWalletId)
                : creditWalletId == null ? List.of(debitWalletId) : List.of(debitWalletId, creditWalletId);
        List<UUID> locked = jdbc.sql("""
                SELECT id FROM public.wallets
                WHERE id IN (:walletIds)
                ORDER BY id
                FOR NO KEY UPDATE
                """)
                .param("walletIds", walletIds)
                .query(UUID.class)
                .list();
        if (locked.size() != walletIds.size()) {
            throw new IllegalStateException("A posting wallet is unavailable");
        }

        // Validate the debit against the locked balance using the existing guarded update.
        if (debitWalletId != null) {
            applyDelta(debitWalletId, -amountPaise);
        }
        if (creditWalletId != null) {
            applyDelta(creditWalletId, amountPaise);
        }
    }

    private void applyDelta(UUID walletId, long deltaPaise) {
        int updated;
        try {
            updated = jdbc.sql("""
                    UPDATE public.wallets
                    SET balance_paise = balance_paise + :delta, updated_at = clock_timestamp()
                    WHERE id = :id AND balance_paise + :delta >= 0
                    """)
                    .param("id", walletId)
                    .param("delta", deltaPaise)
                    .update();
        } catch (DataAccessException error) {
            if (error.getMostSpecificCause() instanceof SQLException sql && "22003".equals(sql.getSQLState())) {
                throw new WalletBalanceException(WalletBalanceException.Reason.BALANCE_LIMIT,
                        "Wallet balance exceeds BIGINT range", error);
            }
            throw error;
        }
        if (updated == 0 && deltaPaise < 0) {
            throw new WalletBalanceException(WalletBalanceException.Reason.INSUFFICIENT_FUNDS,
                    "Wallet has insufficient funds", null);
        }
        if (updated != 1) {
            throw new IllegalStateException("Wallet is unavailable");
        }
    }
}

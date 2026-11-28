package com.ledgerflow.wallet;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.UUID;

@Service
public class WalletBalanceWriter {
    private final JdbcClient jdbc;

    WalletBalanceWriter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void applyDelta(UUID walletId, long deltaPaise) {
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

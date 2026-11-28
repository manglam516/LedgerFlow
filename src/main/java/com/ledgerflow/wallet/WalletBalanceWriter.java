package com.ledgerflow.wallet;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class WalletBalanceWriter {
    private final JdbcClient jdbc;

    WalletBalanceWriter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void applyDelta(UUID walletId, long deltaPaise) {
        int updated = jdbc.sql("""
                UPDATE public.wallets
                SET balance_paise = balance_paise + :delta, updated_at = clock_timestamp()
                WHERE id = :id AND balance_paise + :delta >= 0
                """)
                .param("id", walletId)
                .param("delta", deltaPaise)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Wallet is unavailable or has insufficient funds");
        }
    }
}

package com.ledgerflow.ledger;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class LedgerAccountService {
    private final AccountRepository accounts;

    LedgerAccountService(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void provisionWalletAccount(UUID walletId) {
        accounts.saveAndFlush(new Account(walletId));
    }

    public UUID walletAccountId(UUID walletId) {
        return accounts.findByWalletId(walletId)
                .orElseThrow(() -> new IllegalArgumentException("Wallet has no ledger account"))
                .id();
    }

    public UUID clearingAccountId() {
        return accounts.findByType(AccountType.CLEARING)
                .orElseThrow(() -> new IllegalStateException("Funding account is unavailable"))
                .id();
    }
}

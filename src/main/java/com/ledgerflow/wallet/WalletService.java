package com.ledgerflow.wallet;

import com.ledgerflow.ledger.LedgerAccountService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Service
public class WalletService {
    private final WalletRepository wallets;
    private final LedgerAccountService ledgerAccounts;

    WalletService(WalletRepository wallets, LedgerAccountService ledgerAccounts) {
        this.wallets = wallets;
        this.ledgerAccounts = ledgerAccounts;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void provision(UUID userId) {
        Wallet wallet = wallets.saveAndFlush(new Wallet(userId));
        ledgerAccounts.provisionWalletAccount(wallet.getId());
    }

    public UUID walletIdForUser(UUID userId) {
        return findWallet(userId).getId();
    }

    public boolean exists(UUID walletId) {
        return wallets.existsById(walletId);
    }

    WalletResponse getWallet(UUID userId) {
        Wallet wallet = findWallet(userId);
        return new WalletResponse(wallet.getId(), wallet.getBalancePaise(), wallet.getCurrency(),
                wallet.getCreatedAt(), wallet.getUpdatedAt());
    }

    WalletBalanceResponse getBalance(UUID userId) {
        Wallet wallet = findWallet(userId);
        return new WalletBalanceResponse(wallet.getBalancePaise(), wallet.getCurrency());
    }

    private Wallet findWallet(UUID userId) {
        return wallets.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Wallet is unavailable"));
    }
}

package com.ledgerflow.payment;

import com.ledgerflow.ledger.LedgerAccountService;
import com.ledgerflow.ledger.LedgerService;
import com.ledgerflow.ledger.TransactionType;
import com.ledgerflow.wallet.WalletService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Service
class PaymentService {
    private final WalletService wallets;
    private final LedgerAccountService accounts;
    private final LedgerService ledger;

    PaymentService(WalletService wallets, LedgerAccountService accounts, LedgerService ledger) {
        this.wallets = wallets;
        this.accounts = accounts;
        this.ledger = ledger;
    }

    @Transactional
    public PaymentResponse topUp(UUID userId, long amountPaise) {
        UUID walletId = wallets.walletIdForUser(userId);
        return post(TransactionType.TOP_UP, accounts.clearingAccountId(),
                accounts.walletAccountId(walletId), amountPaise);
    }

    @Transactional
    public PaymentResponse transfer(UUID userId, UUID receiverWalletId, long amountPaise) {
        UUID senderWalletId = wallets.walletIdForUser(userId);
        if (senderWalletId.equals(receiverWalletId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot transfer to your own wallet");
        }
        if (!wallets.exists(receiverWalletId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipient wallet is unavailable");
        }

        return post(TransactionType.TRANSFER, accounts.walletAccountId(senderWalletId),
                accounts.walletAccountId(receiverWalletId), amountPaise);
    }

    private PaymentResponse post(TransactionType type, UUID debitAccount, UUID creditAccount, long amountPaise) {
        UUID reference = ledger.post(type, debitAccount, creditAccount, amountPaise);
        return PaymentResponse.completed(reference, type, amountPaise);
    }
}

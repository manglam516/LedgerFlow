package com.ledgerflow.transaction;

import com.ledgerflow.ledger.TransactionType;
import com.ledgerflow.wallet.WalletService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class TransactionHistoryService {
    private final TransactionHistoryRepository transactions;
    private final WalletService wallets;

    TransactionHistoryService(TransactionHistoryRepository transactions, WalletService wallets) {
        this.transactions = transactions;
        this.wallets = wallets;
    }

    TransactionResponse find(UUID userId, UUID transactionId) {
        return transactions.find(wallets.walletIdForUser(userId), transactionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction is unavailable"));
    }

    TransactionPage list(UUID userId, TransactionType type, TransactionResponse.Status status,
                         Instant from, Instant to, int page, int size) {
        return listByWallet(wallets.walletIdForUser(userId), type, status, from, to, page, size);
    }

    public TransactionPage listByWallet(UUID walletId, TransactionType type, TransactionResponse.Status status,
                                        Instant from, Instant to, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Page must be nonnegative and size must be 1–100");
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'from' must be before 'to'");
        }

        List<TransactionResponse> items = transactions.list(walletId, type, status,
                from, to, (long) page * size, size + 1);
        boolean hasNext = items.size() > size;
        return new TransactionPage(hasNext ? items.subList(0, size) : items, page, size, hasNext);
    }
}

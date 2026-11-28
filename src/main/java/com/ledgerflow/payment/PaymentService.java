package com.ledgerflow.payment;

import com.ledgerflow.idempotency.IdempotencyService;
import com.ledgerflow.idempotency.IdempotentResponse;
import com.ledgerflow.ledger.LedgerAccountService;
import com.ledgerflow.ledger.LedgerService;
import com.ledgerflow.ledger.TransactionType;
import com.ledgerflow.wallet.WalletService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Service
class PaymentService {
    private final WalletService wallets;
    private final LedgerAccountService accounts;
    private final LedgerService ledger;
    private final IdempotencyService idempotency;
    private final ObjectMapper json;
    private final PaymentRetry retry;

    PaymentService(WalletService wallets, LedgerAccountService accounts, LedgerService ledger,
                   IdempotencyService idempotency, ObjectMapper json, PaymentRetry retry) {
        this.wallets = wallets;
        this.accounts = accounts;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.json = json;
        this.retry = retry;
    }

    IdempotentResponse topUp(UUID userId, String key, TopUpRequest request) {
        long amountPaise = request.amountPaise();
        String hash = PaymentFingerprint.of(TransactionType.TOP_UP, amountPaise, request.currency(), null);
        return retry.execute(() -> idempotency.execute(userId, key, hash, () -> {
            UUID walletId = wallets.walletIdForUser(userId);
            return post(TransactionType.TOP_UP, accounts.clearingAccountId(),
                    accounts.walletAccountId(walletId), amountPaise);
        }));
    }

    IdempotentResponse transfer(UUID userId, String key, TransferRequest request) {
        long amountPaise = request.amountPaise();
        UUID receiverWalletId = request.receiverWalletId();
        String hash = PaymentFingerprint.of(TransactionType.TRANSFER, amountPaise, request.currency(), receiverWalletId);
        return retry.execute(() -> idempotency.execute(userId, key, hash,
                () -> transfer(userId, receiverWalletId, amountPaise)));
    }

    private IdempotentResponse transfer(UUID userId, UUID receiverWalletId, long amountPaise) {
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

    private IdempotentResponse post(TransactionType type, UUID debitAccount, UUID creditAccount, long amountPaise) {
        UUID reference = ledger.post(type, debitAccount, creditAccount, amountPaise);
        String body = json.writeValueAsString(PaymentResponse.completed(reference, type, amountPaise));
        return new IdempotentResponse(reference, HttpStatus.CREATED.value(), body);
    }
}

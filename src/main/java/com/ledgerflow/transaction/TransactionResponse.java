package com.ledgerflow.transaction;

import com.ledgerflow.ledger.TransactionType;

import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(UUID id, TransactionType type, Status status, long amountPaise, String currency,
                           Instant createdAt, UUID debitWalletId, UUID creditWalletId,
                           String senderName, String recipientName,
                           UUID originalTransactionId, UUID reversalTransactionId) {
    public enum Status {
        COMPLETED,
        REVERSED
    }
}

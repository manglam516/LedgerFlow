package com.ledgerflow.payment;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ledgerflow.ledger.TransactionType;

import java.util.UUID;

record PaymentResponse(UUID transactionReference, TransactionType type, Status status, long amountPaise,
                       String currency,
                       @JsonInclude(JsonInclude.Include.NON_NULL) UUID originalTransactionReference) {
    enum Status {
        COMPLETED
    }

    static PaymentResponse completed(UUID reference, TransactionType type, long amountPaise) {
        return new PaymentResponse(reference, type, Status.COMPLETED, amountPaise, "INR", null);
    }

    static PaymentResponse reversed(UUID reference, UUID original, long amountPaise) {
        return new PaymentResponse(reference, TransactionType.REVERSAL, Status.COMPLETED, amountPaise, "INR", original);
    }
}

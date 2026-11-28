package com.ledgerflow.payment;

import com.ledgerflow.ledger.TransactionType;

import java.util.UUID;

record PaymentResponse(UUID transactionReference, TransactionType type, Status status, long amountPaise,
                       String currency) {
    enum Status {
        COMPLETED
    }

    static PaymentResponse completed(UUID reference, TransactionType type, long amountPaise) {
        return new PaymentResponse(reference, type, Status.COMPLETED, amountPaise, "INR");
    }
}

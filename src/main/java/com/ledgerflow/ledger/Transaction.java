package com.ledgerflow.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transactions", schema = "public")
class Transaction {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false, name = "transaction_type", nullable = false, columnDefinition = "text")
    private TransactionType type;

    @Column(updatable = false, name = "amount_paise", nullable = false)
    private long amountPaise;

    @Generated
    @Column(updatable = false, nullable = false, columnDefinition = "text")
    private String currency;

    @Generated
    @Column(updatable = false, name = "created_at", nullable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    @Column(updatable = false, name = "original_transaction_id")
    private UUID originalTransactionId;

    protected Transaction() {
    }

    Transaction(TransactionType type, long amountPaise) {
        this.type = type;
        this.amountPaise = amountPaise;
    }

    static Transaction reversalOf(Transaction original) {
        var reversal = new Transaction(TransactionType.REVERSAL, original.amountPaise);
        reversal.originalTransactionId = original.id;
        return reversal;
    }

    TransactionType type() {
        return type;
    }

    long amountPaise() {
        return amountPaise;
    }

    UUID id() {
        return id;
    }
}

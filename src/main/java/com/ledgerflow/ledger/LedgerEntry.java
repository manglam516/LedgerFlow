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
@Table(name = "ledger_entries", schema = "public")
class LedgerEntry {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(updatable = false, name = "transaction_id", nullable = false)
    private UUID transactionId;

    @Column(updatable = false, name = "account_id", nullable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false, nullable = false, columnDefinition = "text")
    private EntryDirection direction;

    @Column(updatable = false, name = "amount_paise", nullable = false)
    private long amountPaise;

    @Generated
    @Column(updatable = false, nullable = false, columnDefinition = "text")
    private String currency;

    @Generated
    @Column(updatable = false, name = "created_at", nullable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    protected LedgerEntry() {
    }

    LedgerEntry(UUID transactionId, UUID accountId, EntryDirection direction, long amountPaise) {
        this.transactionId = transactionId;
        this.accountId = accountId;
        this.direction = direction;
        this.amountPaise = amountPaise;
    }

    UUID accountId() {
        return accountId;
    }
}

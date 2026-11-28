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
@Table(name = "accounts", schema = "public")
class Account {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(updatable = false, name = "wallet_id")
    private UUID walletId;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false, name = "account_type", nullable = false, columnDefinition = "text")
    private AccountType type;

    @Generated
    @Column(updatable = false, nullable = false, columnDefinition = "text")
    private String currency;

    @Generated
    @Column(updatable = false, name = "created_at", nullable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    protected Account() {
    }

    Account(UUID walletId) {
        this.walletId = walletId;
        this.type = AccountType.WALLET;
    }

    UUID id() {
        return id;
    }

    UUID walletId() {
        return walletId;
    }

    AccountType type() {
        return type;
    }
}

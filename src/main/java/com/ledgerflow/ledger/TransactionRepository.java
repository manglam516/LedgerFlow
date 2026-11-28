package com.ledgerflow.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface TransactionRepository extends JpaRepository<Transaction, UUID> {
    boolean existsByOriginalTransactionId(UUID originalTransactionId);
}

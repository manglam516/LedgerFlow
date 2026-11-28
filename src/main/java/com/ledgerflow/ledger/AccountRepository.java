package com.ledgerflow.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

interface AccountRepository extends JpaRepository<Account, UUID> {
    Optional<Account> findByWalletId(UUID walletId);

    Optional<Account> findByType(AccountType type);
}

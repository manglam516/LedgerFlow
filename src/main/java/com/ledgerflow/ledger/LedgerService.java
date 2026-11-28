package com.ledgerflow.ledger;

import com.ledgerflow.wallet.WalletBalanceWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class LedgerService {
    private final AccountRepository accounts;
    private final TransactionRepository transactions;
    private final LedgerEntryRepository entries;
    private final WalletBalanceWriter walletBalances;

    LedgerService(AccountRepository accounts, TransactionRepository transactions,
                  LedgerEntryRepository entries, WalletBalanceWriter walletBalances) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.entries = entries;
        this.walletBalances = walletBalances;
    }

    @Transactional
    public UUID post(TransactionType type, UUID debitAccountId, UUID creditAccountId, long amountPaise) {
        Objects.requireNonNull(type, "Transaction type is required");
        if (amountPaise <= 0 || Objects.equals(debitAccountId, creditAccountId)) {
            throw new IllegalArgumentException("Posting requires a positive amount and two distinct accounts");
        }

        Account debit = findAccount(debitAccountId);
        Account credit = findAccount(creditAccountId);
        AccountType expectedDebit = switch (type) {
            case TOP_UP -> AccountType.CLEARING;
            case TRANSFER -> AccountType.WALLET;
        };
        if (debit.type() != expectedDebit || credit.type() != AccountType.WALLET) {
            throw new IllegalArgumentException("Invalid debit and credit accounts for " + type);
        }

        // Wallet accounts are platform liabilities, so debits decrease the wallet balance.
        if (debit.type() == AccountType.WALLET) {
            walletBalances.applyDelta(debit.walletId(), -amountPaise);
        }
        walletBalances.applyDelta(credit.walletId(), amountPaise);

        UUID transactionId = transactions.save(new Transaction(type, amountPaise)).id();
        entries.saveAll(List.of(
                new LedgerEntry(transactionId, debit.id(), EntryDirection.DEBIT, amountPaise),
                new LedgerEntry(transactionId, credit.id(), EntryDirection.CREDIT, amountPaise)));
        return transactionId;
    }

    private Account findAccount(UUID accountId) {
        return accounts.findById(accountId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown ledger account"));
    }
}

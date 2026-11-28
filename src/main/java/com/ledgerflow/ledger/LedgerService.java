package com.ledgerflow.ledger;

import com.ledgerflow.wallet.WalletBalanceWriter;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class LedgerService {
    private final AccountRepository accounts;
    private final TransactionRepository transactions;
    private final LedgerEntryRepository entries;
    private final WalletBalanceWriter walletBalances;
    private final JdbcClient jdbc;

    LedgerService(AccountRepository accounts, TransactionRepository transactions,
                  LedgerEntryRepository entries, WalletBalanceWriter walletBalances, JdbcClient jdbc) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.entries = entries;
        this.walletBalances = walletBalances;
        this.jdbc = jdbc;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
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
            case REVERSAL -> throw new IllegalArgumentException("Reversals must link an original transaction");
        };
        if (debit.type() != expectedDebit || credit.type() != AccountType.WALLET) {
            throw new IllegalArgumentException("Invalid debit and credit accounts for " + type);
        }

        boundLockWait();
        // Wallet accounts are platform liabilities, so wallet debits decrease balances.
        walletBalances.applyPosting(debit.walletId(), credit.walletId(), amountPaise);
        UUID transactionId = transactions.save(new Transaction(type, amountPaise)).id();
        recordEntries(transactionId, debit, credit, amountPaise);
        return transactionId;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reversal reverse(UUID originalId) {
        Transaction original = transactions.findById(originalId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction is unavailable"));
        if (original.type() == TransactionType.REVERSAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A reversal cannot be reversed");
        }
        if (transactions.existsByOriginalTransactionId(originalId)) {
            throw alreadyReversed();
        }

        Account debit = postingAccount(originalId, EntryDirection.CREDIT);
        Account credit = postingAccount(originalId, EntryDirection.DEBIT);
        long amount = original.amountPaise();

        boundLockWait();
        UUID reversalId;
        try {
            // Reserve the one reversal before touching wallet balances.
            reversalId = transactions.saveAndFlush(Transaction.reversalOf(original)).id();
        } catch (DataIntegrityViolationException error) {
            if (error.getCause() instanceof ConstraintViolationException violation
                    && "transactions_one_reversal".equals(violation.getConstraintName())) {
                throw alreadyReversed();
            }
            throw error;
        }

        walletBalances.applyPosting(debit.walletId(), credit.walletId(), amount);
        recordEntries(reversalId, debit, credit, amount);
        return new Reversal(reversalId, amount);
    }

    private void recordEntries(UUID transactionId, Account debit, Account credit, long amountPaise) {
        entries.saveAll(List.of(
                new LedgerEntry(transactionId, debit.id(), EntryDirection.DEBIT, amountPaise),
                new LedgerEntry(transactionId, credit.id(), EntryDirection.CREDIT, amountPaise)));
    }

    private void boundLockWait() {
        jdbc.sql("SELECT set_config('lock_timeout', '2s', true)").query(String.class).single();
    }

    private Account postingAccount(UUID transactionId, EntryDirection direction) {
        return entries.findByTransactionIdAndDirection(transactionId, direction)
                .map(entry -> findAccount(entry.accountId()))
                .orElseThrow(() -> new IllegalStateException("Original ledger posting is incomplete"));
    }

    private static ResponseStatusException alreadyReversed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Transaction has already been reversed");
    }

    public record Reversal(UUID id, long amountPaise) {
    }

    private Account findAccount(UUID accountId) {
        return accounts.findById(accountId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown ledger account"));
    }
}

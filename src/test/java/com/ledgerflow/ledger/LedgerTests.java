package com.ledgerflow.ledger;

import com.ledgerflow.PostgresIntegrationTest;
import com.ledgerflow.user.User;
import com.ledgerflow.user.UserRepository;
import com.ledgerflow.wallet.WalletService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class LedgerTests extends PostgresIntegrationTest {
    @Autowired
    private UserRepository users;
    @Autowired
    private WalletService wallets;
    @Autowired
    private LedgerAccountService accounts;
    @Autowired
    private LedgerService ledger;
    @Autowired
    private LedgerReconciliationService reconciliation;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void creditsTopUpAndMovesPaiseFromDebitedWalletToCreditedWallet() {
        UUID sender = provisionWallet();
        UUID receiver = provisionWallet();
        UUID senderAccount = accounts.walletAccountId(sender);
        UUID receiverAccount = accounts.walletAccountId(receiver);
        UUID clearing = accounts.clearingAccountId();

        UUID topUp = ledger.post(TransactionType.TOP_UP, clearing, senderAccount, 1_500);
        UUID transfer = ledger.post(TransactionType.TRANSFER, senderAccount, receiverAccount, 400);
        entityManager.flush();
        jdbc.execute("SET CONSTRAINTS transactions_balanced_postings IMMEDIATE");

        assertPosting(topUp, clearing, senderAccount, 1_500);
        assertPosting(transfer, senderAccount, receiverAccount, 400);
        assertBalance(sender, 1_100);
        assertBalance(receiver, 400);
    }

    @Test
    void rejectsInvalidAndOverdrawnPostingsWithoutRecordingEntries() {
        UUID sender = provisionWallet();
        UUID receiver = provisionWallet();
        UUID senderAccount = accounts.walletAccountId(sender);
        UUID receiverAccount = accounts.walletAccountId(receiver);
        UUID clearing = accounts.clearingAccountId();

        assertThatThrownBy(() -> ledger.post(TransactionType.TOP_UP, clearing, senderAccount, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.post(TransactionType.TOP_UP, clearing, senderAccount, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.post(TransactionType.TOP_UP, clearing, UUID.randomUUID(), 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Unknown ledger account");
        assertThatThrownBy(() -> ledger.post(TransactionType.TRANSFER, senderAccount, senderAccount, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.post(TransactionType.TOP_UP, senderAccount, receiverAccount, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.post(TransactionType.TRANSFER, senderAccount, receiverAccount, 1))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("insufficient funds");

        entityManager.flush();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.ledger_entries WHERE account_id IN (?, ?)
                """, Integer.class, senderAccount, receiverAccount)).isZero();
        assertBalance(sender, 0);
        assertBalance(receiver, 0);
    }

    @Test
    void rejectsASecondSystemClearingAccount() {
        assertThat(accounts.clearingAccountId()).isNotNull();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.accounts
                WHERE account_type = 'CLEARING' AND wallet_id IS NULL AND currency = 'INR'
                """, Integer.class)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.accounts (id, account_type) VALUES (?, 'CLEARING')
                """, UUID.randomUUID())).rootCause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23505");
                    assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo("accounts_single_clearing");
                });
    }

    @ParameterizedTest
    @CsvSource({
            "0, INR, transactions_amount_positive",
            "-1, INR, transactions_amount_positive",
            "50, USD, transactions_currency_inr"
    })
    void rejectsInvalidTransactionHeader(long amount, String currency, String constraint) {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.transactions (id, transaction_type, amount_paise, currency)
                VALUES (?, 'TOP_UP', ?, ?)
                """, UUID.randomUUID(), amount, currency))
                .rootCause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23514");
                    assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(constraint);
                });
    }

    @ParameterizedTest
    @CsvSource({
            "0, INR, true, 23514, ledger_entries_amount_positive",
            "-1, INR, true, 23514, ledger_entries_amount_positive",
            "50, USD, true, 23514, ledger_entries_currency_inr",
            "50, INR, false, 23503, ledger_entries_account_id_fkey"
    })
    void rejectsInvalidLedgerEntry(long amount, String currency, boolean validAccount,
                                   String sqlState, String constraint) {
        UUID tx = UUID.randomUUID();
        jdbc.update("INSERT INTO public.transactions (id, transaction_type, amount_paise) VALUES (?, 'TOP_UP', 50)",
                tx);
        UUID accountId = validAccount ? accounts.clearingAccountId() : UUID.randomUUID();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.ledger_entries (id, transaction_id, account_id, direction, amount_paise, currency)
                VALUES (?, ?, ?, 'DEBIT', ?, ?)
                """, UUID.randomUUID(), tx, accountId, amount, currency))
                .rootCause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo(sqlState);
                    assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(constraint);
                });
    }

    @Test
    void rollsBackSenderDebitWhenReceiverCreditOverflows() {
        UUID sender = provisionWallet();
        UUID receiver = provisionWallet();
        UUID senderAccount = accounts.walletAccountId(sender);
        UUID receiverAccount = accounts.walletAccountId(receiver);
        jdbc.update("UPDATE public.wallets SET balance_paise = 10 WHERE id = ?", sender);
        jdbc.update("UPDATE public.wallets SET balance_paise = ? WHERE id = ?", Long.MAX_VALUE, receiver);
        // Commit the fixtures so post() owns the transaction under test.
        TestTransaction.flagForCommit();
        TestTransaction.end();

        try {
            assertThatThrownBy(() -> ledger.post(TransactionType.TRANSFER, senderAccount, receiverAccount, 1))
                    .rootCause().isInstanceOfSatisfying(PSQLException.class,
                            error -> assertThat(error.getSQLState()).isEqualTo("22003"));
            assertThat(jdbc.queryForObject("SELECT balance_paise FROM public.wallets WHERE id = ?",
                    Long.class, sender)).isEqualTo(10);
            assertThat(jdbc.queryForObject("SELECT balance_paise FROM public.wallets WHERE id = ?",
                    Long.class, receiver)).isEqualTo(Long.MAX_VALUE);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM public.ledger_entries WHERE account_id IN (?, ?)
                    """, Integer.class, senderAccount, receiverAccount)).isZero();
        } finally {
            for (UUID wallet : new UUID[] {sender, receiver}) {
                UUID user = jdbc.queryForObject("SELECT user_id FROM public.wallets WHERE id = ?", UUID.class, wallet);
                jdbc.update("DELETE FROM public.accounts WHERE wallet_id = ?", wallet);
                jdbc.update("DELETE FROM public.wallets WHERE id = ?", wallet);
                jdbc.update("DELETE FROM public.users WHERE id = ?", user);
            }
        }
    }

    @Test
    void rejectsUnbalancedSqlPostingAtCommit() {
        UUID wallet = provisionWallet();
        UUID tx = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.transactions (id, transaction_type, amount_paise) VALUES (?, 'TOP_UP', 50)
                """, tx);
        jdbc.update("""
                INSERT INTO public.ledger_entries (id, transaction_id, account_id, direction, amount_paise)
                VALUES (?, ?, ?, 'DEBIT', 50), (?, ?, ?, 'CREDIT', 49)
                """, UUID.randomUUID(), tx, accounts.clearingAccountId(),
                UUID.randomUUID(), tx, accounts.walletAccountId(wallet));

        TestTransaction.flagForCommit();
        assertThatThrownBy(TestTransaction::end)
                .rootCause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23514");
                    assertThat(error.getServerErrorMessage().getConstraint())
                            .isEqualTo("transactions_balanced_postings");
                });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.transactions WHERE id = ?",
                Integer.class, tx)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE public.ledger_entries SET amount_paise = 99 WHERE transaction_id = ?",
            "DELETE FROM public.ledger_entries WHERE transaction_id = ?",
            "UPDATE public.transactions SET amount_paise = 99 WHERE id = ?",
            "DELETE FROM public.transactions WHERE id = ?"
    })
    void rejectsChangesToAnExistingPosting(String statement) {
        UUID wallet = provisionWallet();
        UUID tx = ledger.post(TransactionType.TOP_UP, accounts.clearingAccountId(), accounts.walletAccountId(wallet), 50);
        entityManager.flush();
        jdbc.execute("SET CONSTRAINTS transactions_balanced_postings IMMEDIATE");

        assertThatThrownBy(() -> jdbc.update(statement, tx))
                .rootCause().isInstanceOfSatisfying(PSQLException.class,
                        error -> assertThat(error.getSQLState()).isEqualTo("55000"));
    }

    @Test
    void reportsProjectionDrift() {
        UUID wallet = provisionWallet();
        jdbc.update("UPDATE public.wallets SET balance_paise = 10 WHERE id = ?", wallet);

        WalletReconciliation result = reconciliation.reconcileWallet(wallet).orElseThrow();
        assertThat(result.accountPresent()).isTrue();
        assertThat(result.storedPaise()).isEqualTo(10);
        assertThat(result.ledgerPaise()).isEqualByComparingTo("0");
        assertThat(result.matches()).isFalse();
    }

    private UUID provisionWallet() {
        User user = users.saveAndFlush(new User("Ledger fixture", UUID.randomUUID() + "@example.test", "test-only-hash"));
        wallets.provision(user.getId());
        return jdbc.queryForObject("SELECT id FROM public.wallets WHERE user_id = ?", UUID.class, user.getId());
    }

    private void assertPosting(UUID tx, UUID debit, UUID credit, long amount) {
        assertThat(jdbc.queryForList("""
                SELECT account_id FROM public.ledger_entries
                WHERE transaction_id = ? AND amount_paise = ? AND currency = 'INR'
                ORDER BY CASE direction WHEN 'DEBIT' THEN 0 ELSE 1 END
                """, UUID.class, tx, amount)).containsExactly(debit, credit);
    }

    private void assertBalance(UUID wallet, long expectedPaise) {
        WalletReconciliation result = reconciliation.reconcileWallet(wallet).orElseThrow();
        assertThat(result.storedPaise()).isEqualTo(expectedPaise);
        assertThat(result.ledgerPaise()).isEqualByComparingTo(Long.toString(expectedPaise));
        assertThat(result.matches()).isTrue();
    }
}

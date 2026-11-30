package com.ledgerflow.wallet;

import com.ledgerflow.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class WalletDatabaseTests extends PostgresIntegrationTest {
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void rejectsASecondWalletForTheSameUser() {
        UUID userId = insertUser("public.users");
        jdbc.update("INSERT INTO public.wallets (id, user_id) VALUES (?, ?)", UUID.randomUUID(), userId);

        assertThatThrownBy(() ->
                jdbc.update("INSERT INTO public.wallets (id, user_id) VALUES (?, ?)", UUID.randomUUID(), userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .cause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23505");
                    assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo("wallets_user_unique");
                });
    }

    @Test
    void rejectsUpdatingABalanceBelowZero() {
        UUID userId = insertUser("public.users");
        jdbc.update("INSERT INTO public.wallets (id, user_id) VALUES (?, ?)", UUID.randomUUID(), userId);

        assertThatThrownBy(() ->
                jdbc.update("UPDATE public.wallets SET balance_paise = -1 WHERE user_id = ?", userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .cause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23514");
                    assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo("wallets_balance_nonnegative");
                });
    }

    @Test
    void backfillsAZeroInrWalletForEachExistingUser() {
        String schema = "wallet_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE SCHEMA " + schema);
        jdbc.execute("SET LOCAL search_path TO " + schema);
        executeMigration("V1__create_users_table.sql");
        UUID first = insertUser("users");
        UUID second = insertUser("users");

        executeMigration("V2__create_wallets_table.sql");

        assertThat(jdbc.queryForList("""
                SELECT user_id FROM wallets
                WHERE balance_paise = 0 AND currency = 'INR' AND created_at = updated_at
                """, UUID.class)).containsExactlyInAnyOrder(first, second);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM wallets", Integer.class)).isEqualTo(2);
    }

    @Test
    void backfillsWalletAccountsAndSeedsOneClearingAccount() {
        String schema = "accounts_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE SCHEMA " + schema);
        jdbc.execute("SET LOCAL search_path TO " + schema);
        executeMigration("V1__create_users_table.sql");
        insertUser("users");
        insertUser("users");
        executeMigration("V2__create_wallets_table.sql");

        executeMigration("V3__create_accounts_table.sql");

        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM wallets w JOIN accounts a ON a.wallet_id = w.id
                WHERE a.account_type = 'WALLET' AND a.currency = 'INR'
                """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM accounts WHERE account_type = 'CLEARING' AND wallet_id IS NULL
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts", Integer.class)).isEqualTo(3);
    }

    private UUID insertUser(String table) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + table + " (id, name, email, password_hash) VALUES (?, ?, ?, ?)",
                id, "Wallet test user", id + "@example.test", "test-only-hash");
        return id;
    }

    private void executeMigration(String filename) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/" + filename));
            return null;
        });
    }
}

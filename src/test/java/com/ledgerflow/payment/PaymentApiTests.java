package com.ledgerflow.payment;

import com.ledgerflow.PostgresIntegrationTest;
import com.ledgerflow.ledger.LedgerReconciliationService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Transactional
class PaymentApiTests extends PostgresIntegrationTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private LedgerReconciliationService reconciliation;

    @Test
    void postsTopUpAndTransferWithReferencesAndAuthenticatedOwnership() throws Exception {
        Client sender = register();
        Client recipient = register();

        UUID topUp = assertCompleted(request("/api/v1/top-ups", sender,
                Map.of("amountPaise", 1_500, "currency", "INR", "walletId", recipient.walletId())),
                "TOP_UP", 1_500);
        assertThat(balance(sender)).isEqualTo(1_500);
        assertThat(balance(recipient)).isZero();

        UUID transfer = assertCompleted(request("/api/v1/transfers", sender,
                Map.of("amountPaise", 400, "currency", "INR", "receiverWalletId", recipient.walletId(),
                        "senderWalletId", recipient.walletId())), "TRANSFER", 400);
        entityManager.flush();
        jdbc.execute("SET CONSTRAINTS transactions_balanced_postings IMMEDIATE");

        assertThat(balance(sender)).isEqualTo(1_100);
        assertThat(balance(recipient)).isEqualTo(400);
        assertThat(transfer).isNotEqualTo(topUp);
        assertJournal(topUp, "TOP_UP", 1_500);
        assertJournal(transfer, "TRANSFER", 400);
        assertReconciliation(sender, 1_100);
        assertReconciliation(recipient, 400);
    }

    @Test
    void listsOnlyWalletHistoryWithStablePagesAndFilters() throws Exception {
        Client owner = register();
        Client other = register();
        Client admin = registerAdmin();
        UUID topUp = assertCompleted(request("/api/v1/top-ups", owner,
                Map.of("amountPaise", 100, "currency", "INR")), "TOP_UP", 100);
        UUID transfer = assertCompleted(request("/api/v1/transfers", owner,
                Map.of("amountPaise", 30, "currency", "INR", "receiverWalletId", other.walletId())), "TRANSFER", 30);
        UUID incoming = assertCompleted(request("/api/v1/transfers", other,
                Map.of("amountPaise", 10, "currency", "INR", "receiverWalletId", owner.walletId())), "TRANSFER", 10);
        entityManager.flush();
        jdbc.update("UPDATE public.users SET name = 'Owner' WHERE id = (SELECT user_id FROM public.wallets WHERE id = ?)", owner.walletId());
        jdbc.update("UPDATE public.users SET name = 'Counterparty' WHERE id = (SELECT user_id FROM public.wallets WHERE id = ?)", other.walletId());

        var ordered = Stream.of(topUp, transfer, incoming).map(UUID::toString)
                .sorted(Comparator.reverseOrder()).toList();
        history(owner, "/api/v1/transactions?size=2")
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.items[0].id").value(ordered.get(0)))
                .andExpect(jsonPath("$.items[1].id").value(ordered.get(1)));
        history(owner, "/api/v1/transactions?size=2&page=1")
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items[0].id").value(ordered.get(2)));
        history(owner, "/api/v1/transactions?type=TRANSFER&status=COMPLETED")
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2));
        history(owner, "/api/v1/transactions/" + incoming).andExpect(status().isOk())
                .andExpect(jsonPath("$.debitWalletId").value(other.walletId().toString()))
                .andExpect(jsonPath("$.creditWalletId").value(owner.walletId().toString()))
                .andExpect(jsonPath("$.senderName").value("Counterparty"))
                .andExpect(jsonPath("$.recipientName").value("Owner"))
                .andExpect(jsonPath("$.senderEmail").doesNotExist());
        history(owner, "/api/v1/transactions/" + topUp).andExpect(status().isOk())
                .andExpect(jsonPath("$.senderName").doesNotExist())
                .andExpect(jsonPath("$.recipientName").value("Owner"));
        mvc.perform(get("/api/v1/transactions").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.token())
                        .param("from", Instant.now().minusSeconds(3_600).toString())
                        .param("to", Instant.now().plusSeconds(3_600).toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(3));
        mvc.perform(get("/api/v1/transactions").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.token())
                        .param("from", Instant.now().plusSeconds(3_600).toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        history(owner, "/api/v1/transactions?size=101").andExpect(status().isBadRequest());
        history(owner, "/api/v1/transactions?from=2027-01-01T00:00:00Z&to=2026-01-01T00:00:00Z")
                .andExpect(status().isBadRequest());

        history(other, "/api/v1/transactions/" + transfer).andExpect(status().isOk())
                .andExpect(jsonPath("$.creditWalletId").value(other.walletId().toString()));
        history(other, "/api/v1/transactions/" + topUp).andExpect(status().isNotFound());
        history(admin, "/api/v1/transactions/" + transfer).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/transactions")).andExpect(status().isUnauthorized());
    }

    @Test
    void reversesTransferAndTopUpWithCompensatingEntriesAndReplay() throws Exception {
        Client owner = register();
        Client other = register();
        Client admin = registerAdmin();
        UUID topUp = assertCompleted(request("/api/v1/top-ups", owner,
                Map.of("amountPaise", 100, "currency", "INR")), "TOP_UP", 100);
        UUID transfer = assertCompleted(request("/api/v1/transfers", owner,
                Map.of("amountPaise", 30, "currency", "INR", "receiverWalletId", other.walletId())), "TRANSFER", 30);

        entityManager.flush();
        var originalTransferEntries = journalRows(transfer);
        var originalTopUpEntries = journalRows(topUp);

        String key = UUID.randomUUID().toString();
        String original = reverse(admin, transfer, key).andExpect(status().isCreated())
                .andExpect(jsonPath("$.originalTransactionReference").value(transfer.toString()))
                .andReturn().getResponse().getContentAsString();
        UUID reversal = UUID.fromString(json.readTree(original).get("transactionReference").asText());
        reverse(admin, transfer, key).andExpect(status().isCreated()).andExpect(content().string(original));
        UUID topUpReversal = assertCompleted(reverse(admin, topUp, UUID.randomUUID().toString()),
                "REVERSAL", 100);
        entityManager.flush();
        jdbc.execute("SET CONSTRAINTS transactions_balanced_postings, transactions_reversal_postings IMMEDIATE");

        assertReconciliation(owner, 0);
        assertReconciliation(other, 0);
        assertThat(journalRows(transfer)).isEqualTo(originalTransferEntries);
        assertThat(journalRows(topUp)).isEqualTo(originalTopUpEntries);
        assertJournal(topUp, "TOP_UP", 100);
        assertJournal(transfer, "TRANSFER", 30);
        assertJournal(reversal, "REVERSAL", 30);
        assertJournal(topUpReversal, "REVERSAL", 100);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.ledger_entries original JOIN public.ledger_entries compensation
                ON original.account_id = compensation.account_id AND original.direction <> compensation.direction
                AND original.amount_paise = compensation.amount_paise
                WHERE original.transaction_id = ? AND compensation.transaction_id = ?
                """, Integer.class, transfer, reversal)).isEqualTo(2);
        jdbc.update("""
                UPDATE public.users SET name = 'Original sender'
                WHERE id = (SELECT user_id FROM public.wallets WHERE id = ?)
                """, owner.walletId());
        jdbc.update("""
                UPDATE public.users SET name = 'Original recipient'
                WHERE id = (SELECT user_id FROM public.wallets WHERE id = ?)
                """, other.walletId());
        history(owner, "/api/v1/transactions").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(4));
        history(owner, "/api/v1/transactions?status=REVERSED").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));
        history(owner, "/api/v1/transactions?type=REVERSAL&status=COMPLETED").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));
        history(other, "/api/v1/transactions/" + reversal).andExpect(status().isOk())
                .andExpect(jsonPath("$.debitWalletId").value(other.walletId().toString()))
                .andExpect(jsonPath("$.creditWalletId").value(owner.walletId().toString()))
                .andExpect(jsonPath("$.senderName").value("Original recipient"))
                .andExpect(jsonPath("$.recipientName").value("Original sender"))
                .andExpect(jsonPath("$.originalTransactionId").value(transfer.toString()));
        history(owner, "/api/v1/transactions/" + topUpReversal).andExpect(status().isOk())
                .andExpect(jsonPath("$.senderName").value("Original sender"))
                .andExpect(jsonPath("$.creditWalletId").doesNotExist())
                .andExpect(jsonPath("$.recipientName").doesNotExist());
        history(admin, "/api/v1/admin/transactions?type=REVERSAL&walletId=" + other.walletId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].senderName").value("Original recipient"))
                .andExpect(jsonPath("$.items[0].recipientName").value("Original sender"))
                .andExpect(jsonPath("$.items[0].senderEmail").doesNotExist())
                .andExpect(jsonPath("$.items[0].recipientEmail").doesNotExist())
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist());
        reverse(admin, transfer, UUID.randomUUID().toString()).andExpect(status().isConflict());
        reverse(admin, reversal, UUID.randomUUID().toString()).andExpect(status().isConflict());
    }

    @Test
    void rejectsReversalsWithoutCurrentAdminAuthority() throws Exception {
        Client owner = register();
        Client admin = registerAdmin();
        UUID topUp = assertCompleted(request("/api/v1/top-ups", owner,
                Map.of("amountPaise", 100, "currency", "INR")), "TOP_UP", 100);
        reverse(owner, topUp, UUID.randomUUID().toString()).andExpect(status().isForbidden());
        reverse(admin, UUID.randomUUID(), UUID.randomUUID().toString()).andExpect(status().isNotFound());
        jdbc.update("""
                UPDATE public.users SET role = 'USER'
                WHERE id = (SELECT user_id FROM public.wallets WHERE id = ?)
                """, admin.walletId());
        reverse(admin, topUp, UUID.randomUUID().toString()).andExpect(status().isForbidden());
        assertThat(balance(owner)).isEqualTo(100);
    }

    @Test
    void rejectsReversalWhenCreditedWalletAlreadySpentTheFunds() throws Exception {
        Client owner = register();
        Client other = register();
        Client admin = registerAdmin();
        UUID topUp = assertCompleted(request("/api/v1/top-ups", owner,
                Map.of("amountPaise", 100, "currency", "INR")), "TOP_UP", 100);
        request("/api/v1/transfers", owner,
                Map.of("amountPaise", 70, "currency", "INR", "receiverWalletId", other.walletId()))
                .andExpect(status().isCreated());

        reverse(admin, topUp, UUID.randomUUID().toString()).andExpect(status().is(422));
        assertThat(balance(owner)).isEqualTo(30);
        assertThat(balance(other)).isEqualTo(70);
    }

    @Test
    void databaseRejectsBalancedEntriesThatDoNotInvertTheOriginal() throws Exception {
        Client owner = register();
        UUID topUp = assertCompleted(request("/api/v1/top-ups", owner,
                Map.of("amountPaise", 100, "currency", "INR")), "TOP_UP", 100);
        entityManager.flush();

        UUID reversal = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.transactions (id, transaction_type, amount_paise, original_transaction_id)
                VALUES (?, 'REVERSAL', 100, ?)
                """, reversal, topUp);
        jdbc.update("""
                INSERT INTO public.ledger_entries (id, transaction_id, account_id, direction, amount_paise)
                SELECT gen_random_uuid(), ?, account_id, direction, amount_paise
                FROM public.ledger_entries WHERE transaction_id = ?
                """, reversal, topUp);
        assertThatThrownBy(() -> jdbc.execute("SET CONSTRAINTS transactions_reversal_postings IMMEDIATE"))
                .rootCause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23514");
                    assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo("transactions_reversal_postings");
                });
    }

    @Test
    void adminListsAndAggregatesWithoutExposingCredentials() throws Exception {
        Client admin = registerAdmin();
        var before = json.readTree(history(admin, "/api/v1/admin/analytics").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        Client owner = register();
        Client receiver = register();
        UUID topUp = assertCompleted(request("/api/v1/top-ups", owner,
                Map.of("amountPaise", 100, "currency", "INR")), "TOP_UP", 100);
        UUID transfer = assertCompleted(request("/api/v1/transfers", owner,
                Map.of("amountPaise", 20, "currency", "INR", "receiverWalletId", receiver.walletId())), "TRANSFER", 20);
        UUID reversal = assertCompleted(reverse(admin, transfer, UUID.randomUUID().toString()), "REVERSAL", 20);
        entityManager.flush();

        history(admin, "/api/v1/admin/users?role=ADMIN&size=1").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].role").value("ADMIN"))
                .andExpect(jsonPath("$.items[0].password").doesNotExist())
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist())
                .andExpect(jsonPath("$.items[0].accessToken").doesNotExist());
        String ownerEmail = jdbc.queryForObject("""
                SELECT u.email FROM public.users u JOIN public.wallets w ON w.user_id = u.id WHERE w.id = ?
                """, String.class, owner.walletId());
        mvc.perform(get("/api/v1/admin/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token())
                        .param("email", ownerEmail.toUpperCase(Locale.ROOT)).param("role", "USER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].email").value(ownerEmail));
        List<UUID> orderedUsers = jdbc.queryForList("""
                SELECT id FROM public.users WHERE role = 'USER' ORDER BY created_at DESC, id DESC LIMIT 2
                """, UUID.class);
        List<UUID> orderedWallets = jdbc.queryForList("""
                SELECT id FROM public.wallets ORDER BY created_at DESC, id DESC LIMIT 2
                """, UUID.class);
        for (int page = 0; page < 2; page++) {
            history(admin, "/api/v1/admin/users?role=USER&size=1&page=" + page).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(orderedUsers.get(page).toString()));
            history(admin, "/api/v1/admin/wallets?size=1&page=" + page).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(orderedWallets.get(page).toString()));
        }
        var orderedTransactions = Stream.of(topUp, transfer, reversal).map(UUID::toString)
                .sorted(Comparator.reverseOrder()).toList();
        for (int page = 0; page < orderedTransactions.size(); page++) {
            history(admin, "/api/v1/admin/transactions?size=1&walletId=" + owner.walletId() + "&page=" + page)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(orderedTransactions.get(page)));
        }
        history(admin, "/api/v1/admin/wallets?size=1").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(true));
        history(admin, "/api/v1/admin/wallets?minBalancePaise=100").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '%s')].balancePaise".formatted(owner.walletId())).value(100));
        history(admin, "/api/v1/admin/transactions?type=TRANSFER&status=REVERSED&walletId=" + owner.walletId())
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(transfer.toString()));
        history(admin, "/api/v1/admin/transactions?type=TOP_UP&walletId=" + owner.walletId())
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(topUp.toString()));
        history(admin, "/api/v1/admin/transactions?type=REVERSAL&status=COMPLETED")
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].type").value("REVERSAL"));
        history(admin, "/api/v1/admin/wallets?minBalancePaise=-1").andExpect(status().isBadRequest());

        var after = json.readTree(history(admin, "/api/v1/admin/analytics").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        Map<String, Integer> expectedIncreases = Map.of(
                "/totalUsers", 2, "/totalWallets", 2, "/totalWalletBalancePaise", 100, "/totalTransactions", 3,
                "/topUps/volumePaise", 100, "/transfers/volumePaise", 20, "/reversals/volumePaise", 20,
                "/grossPaymentVolumePaise", 120, "/netPaymentVolumePaise", 100);
        for (String type : List.of("topUps", "transfers", "reversals")) {
            assertThat(after.at("/" + type + "/count").longValue() - before.at("/" + type + "/count").longValue())
                    .isEqualTo(1);
        }
        for (var entry : expectedIncreases.entrySet()) {
            assertThat(after.at(entry.getKey()).decimalValue().subtract(before.at(entry.getKey()).decimalValue()))
                    .as(entry.getKey()).isEqualByComparingTo(BigDecimal.valueOf(entry.getValue()));
        }
    }

    @Test
    void adminAnalyticsPreservesExactTotalsAboveBigint() throws Exception {
        Client admin = registerAdmin();
        var before = json.readTree(history(admin, "/api/v1/admin/analytics").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        for (Client owner : List.of(register(), register())) {
            assertCompleted(request("/api/v1/top-ups", owner,
                    Map.of("amountPaise", Long.MAX_VALUE, "currency", "INR")), "TOP_UP", Long.MAX_VALUE);
        }
        entityManager.flush();
        var after = json.readTree(history(admin, "/api/v1/admin/analytics").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        BigDecimal expected = BigDecimal.valueOf(Long.MAX_VALUE).multiply(BigDecimal.TWO);
        for (String field : List.of("/totalWalletBalancePaise", "/grossPaymentVolumePaise", "/netPaymentVolumePaise")) {
            assertThat(after.at(field).decimalValue().subtract(before.at(field).decimalValue()))
                    .as(field).isEqualByComparingTo(expected);
        }
    }

    @Test
    void adminReconciliationReportsDriftAndMissingAccountsWithoutRepair() throws Exception {
        Client admin = registerAdmin();
        Client drift = register();
        Client missing = register();
        jdbc.update("UPDATE public.wallets SET balance_paise = 13 WHERE id = ?", drift.walletId());
        jdbc.update("DELETE FROM public.accounts WHERE wallet_id = ?", missing.walletId());

        history(admin, "/api/v1/admin/reconciliation?size=1").andExpect(status().isOk())
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.discrepancies.length()").value(1));
        history(admin, "/api/v1/admin/reconciliation?size=100").andExpect(status().isOk())
                .andExpect(jsonPath("$.checkedAt").isString())
                .andExpect(jsonPath("$.discrepancies[?(@.walletId == '%s')].storedPaise".formatted(drift.walletId()))
                        .value(13))
                .andExpect(jsonPath("$.discrepancies[?(@.walletId == '%s')].ledgerPaise".formatted(drift.walletId()))
                        .value(0))
                .andExpect(jsonPath("$.discrepancies[?(@.walletId == '%s')].accountPresent".formatted(missing.walletId()))
                        .value(false));
        history(admin, "/api/v1/admin/reconciliation?page=2147483647&size=100").andExpect(status().isOk())
                .andExpect(jsonPath("$.discrepancies.length()").value(0))
                .andExpect(jsonPath("$.hasNext").value(false));
        assertThat(balance(drift)).isEqualTo(13);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.accounts WHERE wallet_id = ?",
                Integer.class, missing.walletId())).isZero();
    }

    @Test
    void adminEndpointsRequireTokenAndCurrentAdminRole() throws Exception {
        Client admin = registerAdmin();
        Client user = register();
        jdbc.update("""
                UPDATE public.users SET role = 'USER'
                WHERE id = (SELECT user_id FROM public.wallets WHERE id = ?)
                """, admin.walletId());
        for (String endpoint : List.of("users", "wallets", "transactions", "analytics", "reconciliation")) {
            String url = "/api/v1/admin/" + endpoint;
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
            history(user, url).andExpect(status().isForbidden());
            history(admin, url).andExpect(status().isForbidden());
        }
    }

    @Test
    void replaysOriginalResponseAndScopesTheKeyToAuthenticatedUser() throws Exception {
        Client owner = register();
        Client other = register();
        String key = UUID.randomUUID().toString();
        var payload = Map.of("amountPaise", 250, "currency", "INR");
        String original = request("/api/v1/top-ups", owner, payload, key)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        request("/api/v1/top-ups", owner, payload, key)
                .andExpect(status().isCreated()).andExpect(content().string(original));
        assertThat(balance(owner)).isEqualTo(250);

        UUID reference = UUID.fromString(json.readTree(original).get("transactionReference").asText());
        entityManager.flush();
        assertJournal(reference, "TOP_UP", 250);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.idempotency_records
                WHERE idempotency_key = ? AND transaction_id = ? AND response_status = 201 AND response_body = ?
                """, Integer.class, key, reference, original)).isEqualTo(1);
        UUID otherReference = assertCompleted(request("/api/v1/top-ups", other, payload, key), "TOP_UP", 250);
        assertThat(otherReference).isNotEqualTo(reference);
        assertThat(balance(other)).isEqualTo(250);
    }

    @Test
    void identicalPayloadsWithDifferentKeysPostSeparately() throws Exception {
        Client owner = register();
        String firstKey = UUID.randomUUID().toString();
        String secondKey = UUID.randomUUID().toString();
        var payload = Map.of("amountPaise", 125, "currency", "INR");

        UUID first = assertCompleted(request("/api/v1/top-ups", owner, payload, firstKey), "TOP_UP", 125);
        UUID second = assertCompleted(request("/api/v1/top-ups", owner, payload, secondKey), "TOP_UP", 125);
        entityManager.flush();
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");

        assertThat(first).isNotEqualTo(second);
        assertJournal(first, "TOP_UP", 125);
        assertJournal(second, "TOP_UP", 125);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.idempotency_records WHERE transaction_id IN (?, ?)
                """, Integer.class, first, second)).isEqualTo(2);
        assertReconciliation(owner, 250);
    }

    @Test
    void rejectsKeyReuseWithDifferentAmountOrOperation() throws Exception {
        Client owner = register();
        Client receiver = register();
        String key = UUID.randomUUID().toString();
        assertCompleted(request("/api/v1/top-ups", owner, Map.of("amountPaise", 250, "currency", "INR"), key),
                "TOP_UP", 250);
        request("/api/v1/top-ups", owner, Map.of("amountPaise", 251, "currency", "INR"), key)
                .andExpect(status().isConflict());
        request("/api/v1/transfers", owner,
                Map.of("amountPaise", 250, "currency", "INR", "receiverWalletId", receiver.walletId()), key)
                .andExpect(status().isConflict());
        assertThat(balance(owner)).isEqualTo(250);
        assertThat(balance(receiver)).isZero();
    }

    @Test
    void fingerprintsTheNormalizedTransferPayload() throws Exception {
        Client sender = register();
        Client receiver = register();
        Client other = register();
        request("/api/v1/top-ups", sender, Map.of("amountPaise", 1000, "currency", "INR"))
                .andExpect(status().isCreated());

        String key = UUID.randomUUID().toString();
        String original = request("/api/v1/transfers", sender,
                Map.of("amountPaise", 75, "currency", "INR", "receiverWalletId", receiver.walletId()), key)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String reordered = """
                {"receiverWalletId":"%s","currency":"INR","amountPaise":75}
                """.formatted(receiver.walletId().toString().toUpperCase(Locale.ROOT));
        mvc.perform(post("/api/v1/transfers").header(HttpHeaders.AUTHORIZATION, "Bearer " + sender.token())
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(reordered))
                .andExpect(status().isCreated()).andExpect(content().string(original));
        request("/api/v1/transfers", sender,
                Map.of("amountPaise", 75, "currency", "INR", "receiverWalletId", other.walletId()), key)
                .andExpect(status().isConflict());
        assertThat(balance(sender)).isEqualTo(925);
        assertThat(balance(receiver)).isEqualTo(75);
        assertThat(balance(other)).isZero();
    }

    @Test
    void rejectsMissingOrInvalidIdempotencyKeys() throws Exception {
        Client owner = register();
        var payload = Map.of("amountPaise", 100, "currency", "INR");
        mvc.perform(post("/api/v1/top-ups").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.token())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
        for (String key : new String[] {"", "bad key", "x".repeat(129)}) {
            request("/api/v1/top-ups", owner, payload, key).andExpect(status().isBadRequest());
        }
        assertThat(balance(owner)).isZero();
    }

    @Test
    void cannotCommitAnIncompleteIdempotencyClaim() throws Exception {
        Client owner = register();
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO public.idempotency_records (id, user_id, idempotency_key, request_hash)
                SELECT ?, user_id, ?, ? FROM public.wallets WHERE id = ?
                """, UUID.randomUUID(), key, "0".repeat(64), owner.walletId());

        TestTransaction.flagForCommit();
        assertThatThrownBy(TestTransaction::end)
                .rootCause().isInstanceOfSatisfying(PSQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23514");
                    assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo("idempotency_claim_completed");
                });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.idempotency_records WHERE idempotency_key = ?",
                Integer.class, key)).isZero();
    }

    @Test
    void rejectsUnauthenticatedPayments() throws Exception {
        for (String endpoint : new String[] {"/api/v1/top-ups", "/api/v1/transfers"}) {
            mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(post(endpoint).header(HttpHeaders.AUTHORIZATION, "Bearer invalid")
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"amountPaise\":0,\"currency\":\"INR\"}",
            "{\"amountPaise\":-1,\"currency\":\"INR\"}",
            "{\"amountPaise\":10.0,\"currency\":\"INR\"}",
            "{\"amountPaise\":\"10\",\"currency\":\"INR\"}",
            "{\"amountPaise\":9223372036854775808,\"currency\":\"INR\"}",
            "{\"amountPaise\":10,\"currency\":\"USD\"}",
            "{\"amountPaise\":10}",
            "{\"currency\":\"INR\"}"
    })
    void rejectsInvalidTopUpInputs(String body) throws Exception {
        Client owner = register();
        mvc.perform(post("/api/v1/top-ups").header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.token())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        assertThat(balance(owner)).isZero();
    }

    @Test
    void rejectsMissingInvalidAndSelfRecipientsAndInsufficientFunds() throws Exception {
        Client owner = register();
        Client recipient = register();
        request("/api/v1/transfers", owner,
                Map.of("amountPaise", -1, "currency", "INR", "receiverWalletId", recipient.walletId()))
                .andExpect(status().isBadRequest());
        request("/api/v1/transfers", owner,
                Map.of("amountPaise", 1, "currency", "USD", "receiverWalletId", recipient.walletId()))
                .andExpect(status().isBadRequest());
        request("/api/v1/transfers", owner, Map.of("amountPaise", 1, "currency", "INR"))
                .andExpect(status().isBadRequest());
        request("/api/v1/transfers", owner, Map.of("amountPaise", 1, "currency", "INR", "receiverWalletId", "invalid"))
                .andExpect(status().isBadRequest());
        request("/api/v1/transfers", owner,
                Map.of("amountPaise", 1, "currency", "INR", "receiverWalletId", owner.walletId()))
                .andExpect(status().isBadRequest());
        request("/api/v1/transfers", owner,
                Map.of("amountPaise", 1, "currency", "INR", "receiverWalletId", UUID.randomUUID()))
                .andExpect(status().isNotFound());
        request("/api/v1/transfers", owner,
                Map.of("amountPaise", 1, "currency", "INR", "receiverWalletId", recipient.walletId()))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.detail").value("Insufficient funds"));
        assertThat(balance(owner)).isZero();
        assertThat(balance(recipient)).isZero();
    }

    @Test
    void preservesTheMaximumPaiseAcrossHistoryAndAOnePaiseTransfer() throws Exception {
        Client sender = register();
        Client recipient = register();
        UUID topUp = assertCompleted(request("/api/v1/top-ups", sender,
                Map.of("amountPaise", Long.MAX_VALUE, "currency", "INR")), "TOP_UP", Long.MAX_VALUE);
        entityManager.flush();
        var history = history(sender, "/api/v1/transactions/" + topUp)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(history).get("amountPaise").longValue()).isEqualTo(Long.MAX_VALUE);

        UUID transfer = assertCompleted(request("/api/v1/transfers", sender,
                Map.of("amountPaise", 1, "currency", "INR", "receiverWalletId", recipient.walletId())),
                "TRANSFER", 1);
        entityManager.flush();
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
        assertJournal(topUp, "TOP_UP", Long.MAX_VALUE);
        assertJournal(transfer, "TRANSFER", 1);
        assertReconciliation(sender, Long.MAX_VALUE - 1);
        assertReconciliation(recipient, 1);
    }

    @Test
    void reportsWalletBalanceOverflowWithoutSqlDetails() throws Exception {
        Client owner = register();
        assertCompleted(request("/api/v1/top-ups", owner, Map.of("amountPaise", Long.MAX_VALUE, "currency", "INR")),
                "TOP_UP", Long.MAX_VALUE);
        request("/api/v1/top-ups", owner, Map.of("amountPaise", 1, "currency", "INR"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.detail").value("Wallet balance would exceed the supported limit"));
    }

    @Test
    void rollsBackSenderDebitWhenTransferCreditOverflows() throws Exception {
        Client sender = register();
        Client receiver = register();
        jdbc.update("UPDATE public.wallets SET balance_paise = 10 WHERE id = ?", sender.walletId());
        jdbc.update("UPDATE public.wallets SET balance_paise = ? WHERE id = ?", Long.MAX_VALUE, receiver.walletId());
        // Commit fixture balances so the HTTP request owns its transaction.
        TestTransaction.flagForCommit();
        TestTransaction.end();

        try {
            String key = UUID.randomUUID().toString();
            var payload = Map.of("amountPaise", 1, "currency", "INR", "receiverWalletId", receiver.walletId());
            request("/api/v1/transfers", sender, payload, key)
                    .andExpect(status().is(422))
                    .andExpect(jsonPath("$.detail").value("Wallet balance would exceed the supported limit"));
            assertThat(balance(sender)).isEqualTo(10);
            assertThat(balance(receiver)).isEqualTo(Long.MAX_VALUE);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM public.ledger_entries e
                    JOIN public.accounts a ON e.account_id = a.id WHERE a.wallet_id IN (?, ?)
                    """, Integer.class, sender.walletId(), receiver.walletId())).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM public.idempotency_records WHERE idempotency_key = ?",
                    Integer.class, key)).isZero();

            TestTransaction.start();
            try {
                jdbc.update("UPDATE public.wallets SET balance_paise = 0 WHERE id = ?", receiver.walletId());
                assertCompleted(request("/api/v1/transfers", sender, payload, key), "TRANSFER", 1);
                entityManager.flush();
                jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
                assertThat(balance(sender)).isEqualTo(9);
                assertThat(balance(receiver)).isEqualTo(1);
            } finally {
                TestTransaction.flagForRollback();
                TestTransaction.end();
            }
        } finally {
            for (Client client : new Client[] {sender, receiver}) {
                UUID wallet = client.walletId();
                UUID user = jdbc.queryForObject("SELECT user_id FROM public.wallets WHERE id = ?", UUID.class, wallet);
                jdbc.update("DELETE FROM public.accounts WHERE wallet_id = ?", wallet);
                jdbc.update("DELETE FROM public.wallets WHERE id = ?", wallet);
                jdbc.update("DELETE FROM public.users WHERE id = ?", user);
            }
        }
    }

    private void assertReconciliation(Client client, long amount) {
        var result = reconciliation.reconcileWallet(client.walletId()).orElseThrow();
        assertThat(result.matches()).isTrue();
        assertThat(result.storedPaise()).isEqualTo(amount);
        assertThat(result.ledgerPaise()).isEqualByComparingTo(Long.toString(amount));
    }

    private ResultActions request(String endpoint, Client client, Map<String, ?> body) throws Exception {
        return request(endpoint, client, body, UUID.randomUUID().toString());
    }

    private ResultActions request(String endpoint, Client client, Map<String, ?> body, String key) throws Exception {
        return mvc.perform(post(endpoint).header(HttpHeaders.AUTHORIZATION, "Bearer " + client.token())
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private UUID assertCompleted(ResultActions result, String type, long amount) throws Exception {
        String body = result.andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value(type))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andReturn().getResponse().getContentAsString();
        var response = json.readTree(body);
        assertThat(response.get("amountPaise").longValue()).isEqualTo(amount);
        return UUID.fromString(response.get("transactionReference").asText());
    }

    private List<Map<String, Object>> journalRows(UUID reference) {
        return jdbc.queryForList("""
                SELECT id, account_id, direction, amount_paise, currency, created_at
                FROM public.ledger_entries WHERE transaction_id = ? ORDER BY id
                """, reference);
    }

    private void assertJournal(UUID reference, String type, long amount) {
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.transactions WHERE id = ? AND transaction_type = ? AND amount_paise = ?
                """, Integer.class, reference, type, amount)).isEqualTo(1);
        assertThat(jdbc.queryForList("""
                SELECT direction FROM public.ledger_entries WHERE transaction_id = ? AND amount_paise = ?
                """, String.class, reference, amount)).containsExactlyInAnyOrder("DEBIT", "CREDIT");
    }

    private Client register() throws Exception {
        return register(false);
    }

    private Client registerAdmin() throws Exception {
        return register(true);
    }

    private Client register(boolean admin) throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        String password = "test-password";
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password, "name", "Test"))))
                .andExpect(status().isCreated());
        if (admin) {
            jdbc.update("UPDATE public.users SET role = 'ADMIN' WHERE email = ?", email);
            entityManager.clear();
        }
        String body = mvc.perform(post("/api/v1/auth/login").header("X-LedgerFlow-Session", "1").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID wallet = jdbc.queryForObject("""
                SELECT w.id FROM public.wallets w JOIN public.users u ON u.id = w.user_id WHERE u.email = ?
                """, UUID.class, email);
        return new Client(wallet, json.readTree(body).get("accessToken").asText());
    }

    private ResultActions reverse(Client admin, UUID id, String key) throws Exception {
        return mvc.perform(post("/api/v1/transactions/{id}/reverse", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token()).header("Idempotency-Key", key));
    }

    private ResultActions history(Client client, String url) throws Exception {
        return mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, "Bearer " + client.token()));
    }

    private long balance(Client client) {
        return jdbc.queryForObject("SELECT balance_paise FROM public.wallets WHERE id = ?",
                Long.class, client.walletId());
    }

    private record Client(UUID walletId, String token) {
        @Override
        public String toString() {
            return "Client[walletId=" + walletId + "]";
        }
    }
}

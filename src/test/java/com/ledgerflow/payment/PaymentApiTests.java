package com.ledgerflow.payment;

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

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Transactional
class PaymentApiTests {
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

    private void assertJournal(UUID reference, String type, long amount) {
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.transactions WHERE id = ? AND transaction_type = ? AND amount_paise = ?
                """, Integer.class, reference, type, amount)).isEqualTo(1);
        assertThat(jdbc.queryForList("""
                SELECT direction FROM public.ledger_entries WHERE transaction_id = ? AND amount_paise = ?
                """, String.class, reference, amount)).containsExactlyInAnyOrder("DEBIT", "CREDIT");
    }

    private Client register() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        String password = "test-password";
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password, "name", "Test"))))
                .andExpect(status().isCreated());
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID wallet = jdbc.queryForObject("""
                SELECT w.id FROM public.wallets w JOIN public.users u ON u.id = w.user_id WHERE u.email = ?
                """, UUID.class, email);
        return new Client(wallet, json.readTree(body).get("accessToken").asText());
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

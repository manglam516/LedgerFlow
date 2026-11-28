package com.ledgerflow.idempotency;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
public class IdempotencyService {
    private static final Pattern KEY_FORMAT = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private final IdempotencyRepository records;
    private final JdbcClient jdbc;

    IdempotencyService(IdempotencyRepository records, JdbcClient jdbc) {
        this.records = records;
        this.jdbc = jdbc;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public IdempotentResponse execute(UUID userId, String key, String requestHash,
                                      Supplier<IdempotentResponse> action) {
        if (!KEY_FORMAT.matcher(key).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Idempotency-Key must be 1 to 128 characters using letters, digits, '.', '_', ':' or '-'");
        }

        boolean acquired = acquire(userId, key, requestHash);
        // A separate READ COMMITTED statement can see the winning transaction after the insert waits.
        IdempotencyRecord record = records.findByUserIdAndIdempotencyKey(userId, key)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Wallet is unavailable"));
        if (acquired) {
            IdempotentResponse response = action.get();
            record.complete(response);
            return response;
        }
        if (!record.requestHash().equals(requestHash)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Idempotency-Key has already been used for a different request");
        }
        return record.response();
    }

    private boolean acquire(UUID userId, String key, String requestHash) {
        String previousTimeout = jdbc.sql("SELECT current_setting('lock_timeout')").query(String.class).single();
        jdbc.sql("SELECT set_config('lock_timeout', '5s', true)").query(String.class).single();
        int inserted;
        try {
            inserted = records.acquire(UUID.randomUUID(), userId, key, requestHash);
        } catch (DataAccessException error) {
            if (error.getMostSpecificCause() instanceof SQLException sql && "55P03".equals(sql.getSQLState())) {
                // PostgreSQL has aborted this transaction. Let the transaction interceptor roll it back.
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Idempotency key is busy. Retry with the same key.", error) {
                    @Override
                    public HttpHeaders getHeaders() {
                        HttpHeaders headers = new HttpHeaders();
                        headers.set(HttpHeaders.RETRY_AFTER, "1");
                        return headers;
                    }
                };
            }
            throw error;
        }
        jdbc.sql("SELECT set_config('lock_timeout', :timeout, true)")
                .param("timeout", previousTimeout).query(String.class).single();
        return inserted == 1;
    }
}

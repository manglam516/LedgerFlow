package com.ledgerflow.payment;

import com.ledgerflow.idempotency.IdempotentResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentRetryTests {
    private final PaymentRetry retry = new PaymentRetry();

    @ParameterizedTest
    @ValueSource(strings = {"40P01", "55P03"})
    void retriesATransientFailure(String sqlState) {
        var attempts = new AtomicInteger();
        var expected = new IdempotentResponse(UUID.randomUUID(), 201, "{}");

        assertThat(retry.execute(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw failure(sqlState);
            }
            return expected;
        })).isSameAs(expected);
        assertThat(attempts).hasValue(2);
    }

    @Test
    void stopsAfterThreeFailedAttemptsAndReturnsRetryable503() {
        var attempts = new AtomicInteger();

        assertThatThrownBy(() -> retry.execute(() -> {
            attempts.incrementAndGet();
            throw failure("55P03");
        })).isInstanceOfSatisfying(ResponseStatusException.class, error -> {
            assertThat(error.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(error.getHeaders().getFirst("Retry-After")).isEqualTo("1");
        });
        assertThat(attempts).hasValue(3);
    }

    @Test
    void doesNotRetryBalanceOverflowOrAnAlreadyMappedKeyTimeout() {
        for (RuntimeException failure : new RuntimeException[] {failure("22003"),
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Key is busy", failure("55P03"))}) {
            var attempts = new AtomicInteger();
            assertThatThrownBy(() -> retry.execute(() -> {
                attempts.incrementAndGet();
                throw failure;
            })).isSameAs(failure);
            assertThat(attempts).hasValue(1);
        }
    }

    private DataAccessResourceFailureException failure(String sqlState) {
        return new DataAccessResourceFailureException("Test database failure", new SQLException("test", sqlState));
    }
}

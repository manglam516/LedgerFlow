package com.ledgerflow.payment;

import com.ledgerflow.idempotency.IdempotentResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

@Component
class PaymentRetry {
    private static final int MAX_ATTEMPTS = 3;

    IdempotentResponse execute(Supplier<IdempotentResponse> attempt) {
        // A retry must run after the failed transaction has ended.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return attempt.get();
        }

        for (int number = 1; ; number++) {
            try {
                return attempt.get();
            } catch (RuntimeException error) {
                if (!isRetryable(error)) {
                    throw error;
                }
                if (number == MAX_ATTEMPTS) {
                    throw paymentBusy(error);
                }
                backOff(number);
            }
        }
    }

    private static boolean isRetryable(RuntimeException error) {
        // Key acquisition already has its own wait and retry response.
        if (error instanceof ResponseStatusException) {
            return false;
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql
                    && ("40P01".equals(sql.getSQLState()) || "55P03".equals(sql.getSQLState()))) {
                return true;
            }
        }
        return false;
    }

    private static void backOff(int attempt) {
        long delayMs = 25L * attempt + ThreadLocalRandom.current().nextLong(25);
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw paymentBusy(error);
        }
    }

    private static ResponseStatusException paymentBusy(Throwable cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Wallet is busy. Retry with the same Idempotency-Key.", cause) {
            @Override
            public HttpHeaders getHeaders() {
                HttpHeaders headers = new HttpHeaders();
                headers.set(HttpHeaders.RETRY_AFTER, "1");
                return headers;
            }
        };
    }
}

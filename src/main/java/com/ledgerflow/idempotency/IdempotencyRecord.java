package com.ledgerflow.idempotency;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idempotency_records", schema = "public")
class IdempotencyRecord {
    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, updatable = false, length = 64)
    private String requestHash;

    @Column(name = "transaction_id")
    private UUID transactionId;

    @Column(name = "response_status")
    private Integer responseStatus;

    @Column(name = "response_body", columnDefinition = "text")
    private String responseBody;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    protected IdempotencyRecord() {
    }

    String requestHash() {
        return requestHash;
    }

    void complete(IdempotentResponse response) {
        transactionId = response.transactionId();
        responseStatus = response.status();
        responseBody = response.body();
    }

    IdempotentResponse response() {
        if (transactionId == null || responseStatus == null || responseBody == null) {
            throw new IllegalStateException("Idempotency response was not completed");
        }
        return new IdempotentResponse(transactionId, responseStatus, responseBody);
    }
}

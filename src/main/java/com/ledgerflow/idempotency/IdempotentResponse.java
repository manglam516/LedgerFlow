package com.ledgerflow.idempotency;

import java.util.UUID;

public record IdempotentResponse(UUID transactionId, int status, String body) {
}

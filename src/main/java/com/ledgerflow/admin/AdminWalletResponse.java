package com.ledgerflow.admin;

import java.time.Instant;
import java.util.UUID;

record AdminWalletResponse(UUID id, UUID userId, long balancePaise, String currency,
                           Instant createdAt, Instant updatedAt) {
}

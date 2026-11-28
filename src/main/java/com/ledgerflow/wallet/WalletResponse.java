package com.ledgerflow.wallet;

import java.time.Instant;
import java.util.UUID;

public record WalletResponse(UUID id, long balancePaise, String currency, Instant createdAt, Instant updatedAt) {
}

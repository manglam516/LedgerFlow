package com.ledgerflow.payment;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.UUID;

record TransferRequest(
        @NotNull UUID receiverWalletId,
        @NotNull @Positive @JsonDeserialize(using = PaiseDeserializer.class) Long amountPaise,
        @NotNull @Pattern(regexp = "INR") String currency
) {
}

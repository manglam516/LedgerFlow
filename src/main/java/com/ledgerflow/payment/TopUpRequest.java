package com.ledgerflow.payment;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.annotation.JsonDeserialize;

record TopUpRequest(
        @NotNull @Positive @JsonDeserialize(using = PaiseDeserializer.class) Long amountPaise,
        @NotNull @Pattern(regexp = "INR") String currency
) {
}

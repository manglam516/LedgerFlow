package com.ledgerflow.payment;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class PaymentController {
    private final PaymentService payments;

    PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PostMapping("/top-ups")
    @ResponseStatus(HttpStatus.CREATED)
    PaymentResponse topUp(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TopUpRequest request) {
        return payments.topUp(UUID.fromString(jwt.getSubject()), request.amountPaise());
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    PaymentResponse transfer(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TransferRequest request) {
        return payments.transfer(UUID.fromString(jwt.getSubject()), request.receiverWalletId(), request.amountPaise());
    }
}

package com.ledgerflow.payment;

import com.ledgerflow.idempotency.IdempotentResponse;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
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
    ResponseEntity<String> topUp(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") String key,
                                 @Valid @RequestBody TopUpRequest request) {
        return respond(payments.topUp(UUID.fromString(jwt.getSubject()), key, request));
    }

    @PostMapping("/transfers")
    ResponseEntity<String> transfer(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") String key,
                                    @Valid @RequestBody TransferRequest request) {
        return respond(payments.transfer(UUID.fromString(jwt.getSubject()), key, request));
    }

    @PostMapping("/transactions/{id}/reverse")
    ResponseEntity<String> reverse(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                   @RequestHeader("Idempotency-Key") String key) {
        return respond(payments.reverse(UUID.fromString(jwt.getSubject()), id, key));
    }

    private ResponseEntity<String> respond(IdempotentResponse response) {
        return ResponseEntity.status(response.status()).contentType(MediaType.APPLICATION_JSON).body(response.body());
    }
}

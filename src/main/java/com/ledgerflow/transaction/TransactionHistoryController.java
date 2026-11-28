package com.ledgerflow.transaction;

import com.ledgerflow.ledger.TransactionType;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transactions")
class TransactionHistoryController {
    private final TransactionHistoryService history;

    TransactionHistoryController(TransactionHistoryService history) {
        this.history = history;
    }

    @GetMapping
    TransactionPage list(@AuthenticationPrincipal Jwt jwt,
                         @RequestParam(required = false) TransactionType type,
                         @RequestParam(required = false) TransactionResponse.Status status,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                         @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return history.list(UUID.fromString(jwt.getSubject()), type, status, from, to, page, size);
    }

    @GetMapping("/{id}")
    TransactionResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return history.find(UUID.fromString(jwt.getSubject()), id);
    }
}

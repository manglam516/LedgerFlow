package com.ledgerflow.wallet;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/wallets/me")
class WalletController {
    private final WalletService wallets;

    WalletController(WalletService wallets) {
        this.wallets = wallets;
    }

    @GetMapping
    WalletResponse wallet(@AuthenticationPrincipal Jwt jwt) {
        return wallets.getWallet(UUID.fromString(jwt.getSubject()));
    }

    @GetMapping("/balance")
    WalletBalanceResponse balance(@AuthenticationPrincipal Jwt jwt) {
        return wallets.getBalance(UUID.fromString(jwt.getSubject()));
    }
}

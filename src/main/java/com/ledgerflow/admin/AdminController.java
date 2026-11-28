package com.ledgerflow.admin;

import com.ledgerflow.ledger.ReconciliationReport;
import com.ledgerflow.ledger.TransactionType;
import com.ledgerflow.transaction.TransactionHistoryService;
import com.ledgerflow.transaction.TransactionPage;
import com.ledgerflow.transaction.TransactionResponse;
import com.ledgerflow.user.Role;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
class AdminController {
    private final AdminService admin;
    private final TransactionHistoryService transactions;

    AdminController(AdminService admin, TransactionHistoryService transactions) {
        this.admin = admin;
        this.transactions = transactions;
    }

    @ModelAttribute
    void checkCurrentRole(@AuthenticationPrincipal Jwt jwt) {
        admin.requireAdmin(UUID.fromString(jwt.getSubject()));
    }

    @GetMapping("/users")
    AdminPage<AdminUserResponse> users(@RequestParam(required = false) Role role,
                                       @RequestParam(required = false) String email,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        return admin.users(role, email, page, size);
    }

    @GetMapping("/wallets")
    AdminPage<AdminWalletResponse> wallets(@RequestParam(required = false) UUID userId,
                                           @RequestParam(required = false) Long minBalancePaise,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        return admin.wallets(userId, minBalancePaise, page, size);
    }

    @GetMapping("/transactions")
    TransactionPage transactions(@RequestParam(required = false) UUID walletId,
                                 @RequestParam(required = false) TransactionType type,
                                 @RequestParam(required = false) TransactionResponse.Status status,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                 @RequestParam(defaultValue = "0") int page,
                                 @RequestParam(defaultValue = "20") int size) {
        return transactions.listByWallet(walletId, type, status, from, to, page, size);
    }

    @GetMapping("/analytics")
    AdminAnalyticsResponse analytics() {
        return admin.analytics();
    }

    @GetMapping("/reconciliation")
    ReconciliationReport reconcile(@RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size) {
        return admin.reconcile(page, size);
    }
}

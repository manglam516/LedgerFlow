package com.ledgerflow.payment;

import com.ledgerflow.ledger.TransactionType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

final class PaymentFingerprint {
    private PaymentFingerprint() {
    }

    static String of(TransactionType type, long amountPaise, String currency, UUID receiverWalletId) {
        String receiver = receiverWalletId == null ? "" : receiverWalletId.toString();
        return hash("payment:v1\n" + type.name() + "\n" + amountPaise + "\n" + currency + "\n" + receiver);
    }

    static String reversal(UUID originalTransactionId) {
        return hash("payment:v1\nREVERSAL\n" + originalTransactionId);
    }

    private static String hash(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }
}

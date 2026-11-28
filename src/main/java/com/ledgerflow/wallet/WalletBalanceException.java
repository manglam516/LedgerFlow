package com.ledgerflow.wallet;

public class WalletBalanceException extends IllegalStateException {
    public enum Reason {
        INSUFFICIENT_FUNDS,
        BALANCE_LIMIT
    }

    private final Reason reason;

    WalletBalanceException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}

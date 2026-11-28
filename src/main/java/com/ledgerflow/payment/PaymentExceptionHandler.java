package com.ledgerflow.payment;

import com.ledgerflow.wallet.WalletBalanceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = PaymentController.class)
class PaymentExceptionHandler {
    @ExceptionHandler(WalletBalanceException.class)
    ProblemDetail rejectBalanceChange(WalletBalanceException error) {
        String detail = switch (error.reason()) {
            case INSUFFICIENT_FUNDS -> "Insufficient funds";
            case BALANCE_LIMIT -> "Wallet balance would exceed the supported limit";
        };
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, detail);
    }
}

package com.ledgerflow.admin;

import java.math.BigDecimal;

record AdminAnalyticsResponse(String currency, long totalUsers, long totalWallets,
                              BigDecimal totalWalletBalancePaise, long totalTransactions,
                              TransactionTotals topUps, TransactionTotals transfers, TransactionTotals reversals,
                              BigDecimal grossPaymentVolumePaise, BigDecimal netPaymentVolumePaise) {
    record TransactionTotals(long count, BigDecimal volumePaise) {
    }
}

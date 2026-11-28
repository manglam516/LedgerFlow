package com.ledgerflow.transaction;

import java.util.List;

public record TransactionPage(List<TransactionResponse> items, int page, int size, boolean hasNext) {
}

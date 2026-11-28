package com.ledgerflow.transaction;

import java.util.List;

record TransactionPage(List<TransactionResponse> items, int page, int size, boolean hasNext) {
}

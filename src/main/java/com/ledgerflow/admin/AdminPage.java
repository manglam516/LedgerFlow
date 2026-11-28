package com.ledgerflow.admin;

import java.util.List;

record AdminPage<T>(List<T> items, int page, int size, boolean hasNext) {
    static <T> AdminPage<T> of(List<T> rows, int page, int size) {
        boolean hasNext = rows.size() > size;
        return new AdminPage<>(hasNext ? rows.subList(0, size) : rows, page, size, hasNext);
    }
}

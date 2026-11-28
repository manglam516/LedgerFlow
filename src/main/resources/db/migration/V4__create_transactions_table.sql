CREATE TABLE transactions (
    id UUID PRIMARY KEY,
    transaction_type TEXT NOT NULL,
    amount_paise BIGINT NOT NULL,
    currency TEXT NOT NULL DEFAULT 'INR',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT transactions_type_allowed CHECK (transaction_type IN ('TOP_UP', 'TRANSFER')),
    CONSTRAINT transactions_amount_positive CHECK (amount_paise > 0),
    CONSTRAINT transactions_currency_inr CHECK (currency = 'INR')
);

CREATE TABLE wallets (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    balance_paise BIGINT NOT NULL DEFAULT 0,
    currency TEXT NOT NULL DEFAULT 'INR',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT wallets_user_unique UNIQUE (user_id),
    CONSTRAINT wallets_user_fk FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT wallets_balance_nonnegative CHECK (balance_paise >= 0),
    CONSTRAINT wallets_currency_inr CHECK (currency = 'INR')
);

INSERT INTO wallets (id, user_id)
SELECT gen_random_uuid(), id FROM users;

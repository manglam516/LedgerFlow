CREATE TABLE accounts (
    id UUID PRIMARY KEY,
    wallet_id UUID UNIQUE REFERENCES wallets (id),
    account_type TEXT NOT NULL,
    currency TEXT NOT NULL DEFAULT 'INR',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT accounts_type_wallet CHECK (
        (account_type = 'WALLET' AND wallet_id IS NOT NULL)
        OR (account_type = 'CLEARING' AND wallet_id IS NULL)
    ),
    CONSTRAINT accounts_currency_inr CHECK (currency = 'INR')
);

CREATE UNIQUE INDEX accounts_single_clearing
    ON accounts (account_type) WHERE account_type = 'CLEARING';

INSERT INTO accounts (id, wallet_id, account_type)
SELECT gen_random_uuid(), id, 'WALLET' FROM wallets;

INSERT INTO accounts (id, account_type)
VALUES (gen_random_uuid(), 'CLEARING');

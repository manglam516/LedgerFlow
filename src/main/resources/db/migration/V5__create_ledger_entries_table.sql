CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY,
    transaction_id UUID NOT NULL REFERENCES transactions (id),
    account_id UUID NOT NULL REFERENCES accounts (id),
    direction TEXT NOT NULL,
    amount_paise BIGINT NOT NULL,
    currency TEXT NOT NULL DEFAULT 'INR',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT ledger_entries_transaction_direction_unique UNIQUE (transaction_id, direction),
    CONSTRAINT ledger_entries_direction_allowed CHECK (direction IN ('DEBIT', 'CREDIT')),
    CONSTRAINT ledger_entries_amount_positive CHECK (amount_paise > 0),
    CONSTRAINT ledger_entries_currency_inr CHECK (currency = 'INR')
);

CREATE INDEX ledger_entries_account_idx ON ledger_entries (account_id);

CREATE FUNCTION verify_transaction_postings() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM public.ledger_entries debit
        JOIN public.ledger_entries credit ON credit.transaction_id = debit.transaction_id
        WHERE debit.transaction_id = NEW.id
          AND debit.direction = 'DEBIT'
          AND credit.direction = 'CREDIT'
          AND debit.account_id <> credit.account_id
          AND debit.amount_paise = NEW.amount_paise
          AND credit.amount_paise = NEW.amount_paise
    ) THEN
        RAISE EXCEPTION 'Transaction % requires one matching debit and credit on distinct accounts', NEW.id
            USING ERRCODE = '23514', CONSTRAINT = 'transactions_balanced_postings';
    END IF;
    RETURN NULL;
END;
$$;

-- The header is inserted first. Check the complete pair at commit.
-- The unique direction constraint prevents adding any further entries later.
CREATE CONSTRAINT TRIGGER transactions_balanced_postings
AFTER INSERT ON transactions
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION verify_transaction_postings();

CREATE FUNCTION reject_ledger_history_changes() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% on % would modify ledger history', TG_OP, TG_TABLE_NAME
        USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER ledger_entries_append_only
BEFORE UPDATE OR DELETE OR TRUNCATE ON ledger_entries
FOR EACH STATEMENT EXECUTE FUNCTION reject_ledger_history_changes();

CREATE TRIGGER transactions_append_only
BEFORE UPDATE OR DELETE OR TRUNCATE ON transactions
FOR EACH STATEMENT EXECUTE FUNCTION reject_ledger_history_changes();

-- Keep the meaning of historical wallet postings stable.
CREATE TRIGGER accounts_identity_immutable
BEFORE UPDATE ON accounts
FOR EACH STATEMENT EXECUTE FUNCTION reject_ledger_history_changes();

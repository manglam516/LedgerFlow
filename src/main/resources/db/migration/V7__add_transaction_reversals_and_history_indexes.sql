ALTER TABLE transactions
    ADD COLUMN original_transaction_id UUID REFERENCES transactions (id),
    ADD CONSTRAINT transactions_one_reversal UNIQUE (original_transaction_id),
    DROP CONSTRAINT transactions_type_allowed,
    ADD CONSTRAINT transactions_type_allowed CHECK (
        (transaction_type IN ('TOP_UP', 'TRANSFER') AND original_transaction_id IS NULL)
        OR (transaction_type = 'REVERSAL' AND original_transaction_id IS NOT NULL AND original_transaction_id <> id)
    );

CREATE FUNCTION verify_reversal_postings() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM public.transactions original
        JOIN public.ledger_entries original_entry ON original_entry.transaction_id = original.id
        JOIN public.ledger_entries reversal_entry ON reversal_entry.transaction_id = NEW.id
            AND reversal_entry.account_id = original_entry.account_id
            AND reversal_entry.direction <> original_entry.direction
        WHERE original.id = NEW.original_transaction_id
          AND original.transaction_type IN ('TOP_UP', 'TRANSFER')
          AND original.amount_paise = NEW.amount_paise
        GROUP BY original.id
        HAVING count(*) = 2
    ) THEN
        RAISE EXCEPTION 'Reversal % must fully invert its original posting', NEW.id
            USING ERRCODE = '23514', CONSTRAINT = 'transactions_reversal_postings';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER transactions_reversal_postings
AFTER INSERT ON transactions
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW WHEN (NEW.transaction_type = 'REVERSAL')
EXECUTE FUNCTION verify_reversal_postings();

-- Start history and reconciliation queries from the authenticated wallet's ledger account.
CREATE INDEX ledger_entries_account_transaction_idx ON ledger_entries (account_id, transaction_id);
DROP INDEX ledger_entries_account_idx;

CREATE INDEX transactions_created_id_idx ON transactions (created_at DESC, id DESC);

BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;

WITH posting AS (
    SELECT t.id, t.amount_paise, t.currency, t.transaction_type,
           count(e.id) AS entries, count(DISTINCT e.account_id) AS accounts,
           count(*) FILTER (WHERE e.direction = 'DEBIT') AS debits,
           count(*) FILTER (WHERE e.direction = 'CREDIT') AS credits,
           sum(CASE WHEN e.direction = 'CREDIT' THEN e.amount_paise::numeric
                    WHEN e.direction = 'DEBIT' THEN -e.amount_paise::numeric END) AS net,
           bool_and(e.amount_paise = t.amount_paise AND e.currency = t.currency) AS same_amount_currency
    FROM transactions t LEFT JOIN ledger_entries e ON e.transaction_id = t.id
    GROUP BY t.id
), wallet_projection AS (
    SELECT w.id, w.balance_paise,
           count(DISTINCT a.id) AS accounts,
           coalesce(sum(e.amount_paise::numeric) FILTER (WHERE e.direction = 'CREDIT'), 0)
               - coalesce(sum(e.amount_paise::numeric) FILTER (WHERE e.direction = 'DEBIT'), 0) AS balance
    FROM wallets w LEFT JOIN accounts a ON a.wallet_id = w.id
    LEFT JOIN ledger_entries e ON e.account_id = a.id
    GROUP BY w.id
), violations AS (
    SELECT
        (SELECT count(*) FROM wallet_projection WHERE balance_paise < 0) AS negative,
        (SELECT count(*) FROM wallet_projection WHERE accounts <> 1 OR balance <> balance_paise) AS drift,
        (SELECT count(*) FROM posting WHERE entries <> 2 OR accounts <> 2 OR debits <> 1 OR credits <> 1
            OR net IS DISTINCT FROM 0::numeric OR same_amount_currency IS DISTINCT FROM true) AS unbalanced,
        (SELECT count(*) FROM (
            SELECT user_id, idempotency_key FROM idempotency_records GROUP BY 1, 2 HAVING count(*) > 1
            UNION ALL
            SELECT NULL::uuid, original_transaction_id::text
            FROM transactions WHERE original_transaction_id IS NOT NULL GROUP BY 2 HAVING count(*) > 1
        ) duplicates) AS duplicate_keys_or_reversals,
        (SELECT count(*) FROM posting p FULL JOIN idempotency_records i ON i.transaction_id = p.id
         WHERE p.id IS NULL OR i.id IS NULL OR i.response_status IS DISTINCT FROM 201
            OR (i.response_body::jsonb ->> 'transactionReference') IS DISTINCT FROM p.id::text
            OR (i.response_body::jsonb ->> 'amountPaise') IS DISTINCT FROM p.amount_paise::text
            OR (i.response_body::jsonb ->> 'currency') IS DISTINCT FROM p.currency
            OR (i.response_body::jsonb ->> 'type') IS DISTINCT FROM p.transaction_type) AS partial
)
SELECT json_build_object(
    'wallets', (SELECT count(*) FROM wallet_projection),
    'postings', (SELECT count(*) FROM posting),
    'entries', (SELECT count(*) FROM ledger_entries),
    'claims', (SELECT count(*) FROM idempotency_records),
    'flyway', (SELECT string_agg(version, ',' ORDER BY installed_rank) FROM flyway_schema_history WHERE success),
    'failed_migrations', (SELECT count(*) FROM flyway_schema_history WHERE NOT success),
    'negative', negative, 'drift', drift, 'unbalanced', unbalanced,
    'duplicate_keys_or_reversals', duplicate_keys_or_reversals, 'partial', partial
) FROM violations;

COMMIT;

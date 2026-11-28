CREATE TABLE idempotency_records (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id),
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    transaction_id UUID UNIQUE REFERENCES transactions (id),
    response_status INTEGER,
    response_body TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT idempotency_user_key_unique UNIQUE (user_id, idempotency_key),
    CONSTRAINT idempotency_key_format CHECK (idempotency_key ~ '^[A-Za-z0-9._:-]{1,128}$'),
    CONSTRAINT idempotency_request_hash_format CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT idempotency_response_complete CHECK (
        (transaction_id IS NULL AND response_status IS NULL AND response_body IS NULL)
        OR (transaction_id IS NOT NULL AND response_status IS NOT NULL AND response_status BETWEEN 200 AND 299
            AND response_body IS NOT NULL AND response_body <> '')
    )
);

CREATE FUNCTION verify_idempotency_response() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM public.idempotency_records
        WHERE id = NEW.id AND transaction_id IS NULL
    ) THEN
        RAISE EXCEPTION 'An idempotency claim requires a successful response before commit'
            USING ERRCODE = '23514', CONSTRAINT = 'idempotency_claim_completed';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER idempotency_claim_completed
AFTER INSERT OR UPDATE ON idempotency_records
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION verify_idempotency_response();

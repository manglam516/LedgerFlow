CREATE TABLE users (
    id UUID PRIMARY KEY,
    name TEXT NOT NULL,
    email VARCHAR(254) NOT NULL,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL DEFAULT 'USER',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT users_name_not_blank CHECK (btrim(name) <> ''),
    CONSTRAINT users_email_canonical CHECK (
        email <> '' AND email = lower(btrim(email))
    ),
    CONSTRAINT users_email_unique UNIQUE (email),
    CONSTRAINT users_role_allowed CHECK (role IN ('USER', 'ADMIN'))
);

CREATE TABLE public.refresh_session_families (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES public.users (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    CHECK (expires_at > created_at)
);

CREATE INDEX refresh_session_families_user_idx ON public.refresh_session_families (user_id);
CREATE INDEX refresh_session_families_expiry_idx ON public.refresh_session_families (expires_at);

CREATE TABLE public.refresh_session_tokens (
    token_hash BYTEA PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    family_id UUID NOT NULL REFERENCES public.refresh_session_families (id) ON DELETE CASCADE,
    rotated_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX refresh_session_tokens_active_idx
    ON public.refresh_session_tokens (family_id) WHERE rotated_at IS NULL;
CREATE INDEX refresh_session_tokens_family_idx ON public.refresh_session_tokens (family_id);

-- "Sign in" on a desktop: the one-time code a signed-in browser hands to it. Stored as a hash, a few minutes long,
-- and only good together with the secret the desktop kept (PKCE).
CREATE TABLE desktop_code (
    code_hash  CHAR(64)    PRIMARY KEY,
    account_id BIGINT      NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    challenge  TEXT        NOT NULL,
    name       TEXT        NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

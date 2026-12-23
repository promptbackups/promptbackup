-- PromptBackup Cloud billing. What Razorpay last said about each subscription; no card or UPI details.
CREATE TABLE subscription (
    id            TEXT        PRIMARY KEY,
    account_id    BIGINT      NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    status        TEXT        NOT NULL,
    paid_count    INTEGER     NOT NULL DEFAULT 0,
    paid_until    TIMESTAMPTZ,
    charge_at     TIMESTAMPTZ,
    -- set when the first charge was put off until time already paid for runs out
    starts_at     TIMESTAMPTZ,
    cancel_at_end BOOLEAN     NOT NULL DEFAULT false,
    short_url     TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_subscription_account ON subscription (account_id);

-- notices already handled, so a repeat costs nothing
CREATE TABLE razorpay_event (
    id          TEXT        PRIMARY KEY,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

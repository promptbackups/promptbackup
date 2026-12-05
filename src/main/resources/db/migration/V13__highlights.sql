-- Highlights: passages of a chat someone marked to come back to, each with an optional note. The chat's text is never
-- changed. A highlight keeps the passage as the page shows it (quote), up to 64 characters on each side of it (prefix,
-- suffix) and where it starts in the shown text (position), so the page can find it again, also after an edit moved
-- it. A chat's highlights go away with the chat. A new table: existing data is untouched.
CREATE TABLE highlight (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    prompt_id  BIGINT      NOT NULL REFERENCES prompt_entry (id) ON DELETE CASCADE,
    field      VARCHAR(8)  NOT NULL CHECK (field IN ('prompt', 'response')),
    quote      TEXT        NOT NULL,
    prefix     TEXT        NOT NULL DEFAULT '',
    suffix     TEXT        NOT NULL DEFAULT '',
    position   INTEGER     NOT NULL CHECK (position >= 0),
    note       TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- A chat's highlights in the order of its text, and the list of every highlight, newest first.
CREATE INDEX ix_highlight_prompt ON highlight (prompt_id, field, position);
CREATE INDEX ix_highlight_created ON highlight (created_at DESC, id DESC);

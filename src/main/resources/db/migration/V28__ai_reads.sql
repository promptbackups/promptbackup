-- What AI tools read: one row each time an AI tool connected over MCP searched or read the user's chats, notes,
-- marks or workspaces, so the user can see when, which tool, what it asked and which chats and notes it was given.
-- A new table only: nothing that is here changes. It stays on this computer, is never in a backup, and keeps 30 days
-- (AiReadPurge).
CREATE TABLE ai_read (
    id          BIGSERIAL    PRIMARY KEY,
    read_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    tool        TEXT         NOT NULL,             -- the MCP tool: search_prompts, get_conversation, ...
    client      TEXT,                              -- the AI tool's name, from how it calls itself (null: unknown)
    user_agent  TEXT,                              -- how it called itself (the request's User-Agent), cut short
    asked       JSONB        NOT NULL DEFAULT '{}', -- what it asked: the tool's arguments, long texts cut short
    found       INTEGER      NOT NULL DEFAULT 0,   -- how many there were: matches, questions, workspaces, ...
    chat_ids    BIGINT[]     NOT NULL DEFAULT '{}', -- the chats it was given, in that order
    note_ids    BIGINT[]     NOT NULL DEFAULT '{}'  -- the notes it was given, in that order
);

CREATE INDEX ix_ai_read_read_at ON ai_read (read_at DESC, id DESC);

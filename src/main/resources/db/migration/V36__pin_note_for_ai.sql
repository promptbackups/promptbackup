-- A note can be pinned for AI tools, like a conversation (V35): the AI tools connected over MCP list it as a resource,
-- to bring it into a new session in one pick. Only adds: a nullable column without a default (no note changes, no
-- table rewrite) and a small partial index over the few pinned notes, which lists them in the order they were pinned.
ALTER TABLE note ADD COLUMN ai_pinned_at TIMESTAMPTZ;
CREATE INDEX ix_note_ai_pinned ON note (ai_pinned_at, id) WHERE ai_pinned_at IS NOT NULL;

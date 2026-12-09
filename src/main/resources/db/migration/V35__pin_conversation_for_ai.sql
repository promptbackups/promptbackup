-- A conversation can be pinned for AI tools: the AI tools connected over MCP list it as a resource, to bring it into a
-- new session in one pick. Only adds: a nullable column without a default (no chat changes, no table rewrite) and a
-- small partial index over the few pinned chats, which lists them and finds whether a chat saved into a conversation
-- joins a pinned one.
ALTER TABLE prompt_entry ADD COLUMN ai_pinned_at TIMESTAMPTZ;
CREATE INDEX ix_prompt_entry_ai_pinned ON prompt_entry (workspace_id, conversation_id) WHERE ai_pinned_at IS NOT NULL;

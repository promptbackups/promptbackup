-- A conversation can be hidden from AI tools, not only a whole workspace: its chats (or a chat alone) are not found
-- or read by the AI tools connected over MCP, while the app shows them as always. Only adds: a nullable column
-- without a default (no chat changes, no table rewrite) and a small partial index over the few hidden chats, which
-- finds whether a chat saved into a conversation joins a hidden one.
ALTER TABLE prompt_entry ADD COLUMN ai_hidden_at TIMESTAMPTZ;
CREATE INDEX ix_prompt_entry_ai_hidden ON prompt_entry (workspace_id, conversation_id) WHERE ai_hidden_at IS NOT NULL;

-- A conversation its user keeps coming back to can be pinned to the top: listed under Pinned in the sidebar and first
-- among the conversations. Only adds: a nullable column without a default (no chat changes, no table rewrite) and a
-- small partial index over the few pinned chats, which lists them and finds whether a chat saved into a conversation
-- joins a pinned one.
ALTER TABLE prompt_entry ADD COLUMN pinned_at TIMESTAMPTZ;
CREATE INDEX ix_prompt_entry_pinned ON prompt_entry (workspace_id, conversation_id) WHERE pinned_at IS NOT NULL;

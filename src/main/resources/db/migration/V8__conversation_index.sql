-- Threads: the exchanges of one conversation in a workspace, in the order they were asked. Only exchanges that came
-- with a conversation id (chat imports, AI tools that send one) are indexed, so the others cost nothing.
CREATE INDEX ix_prompt_entry_conversation ON prompt_entry (workspace_id, conversation_id, created_at)
    WHERE conversation_id IS NOT NULL;

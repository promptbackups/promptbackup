-- The name of the conversation a chat belongs to: as the AI tool it came from calls it (a ChatGPT or Claude title, a
-- Claude Code session's name) or as its user renamed it. Every chat of the conversation carries it. Nullable: chats
-- saved before this, and chats saved without a conversation, have none (importing a history again fills it in).
ALTER TABLE prompt_entry ADD COLUMN conversation_title TEXT;

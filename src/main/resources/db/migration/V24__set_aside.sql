-- Set aside: a question of a conversation its user marked as a detour (a side question, or one needed only once).
-- Reading the conversation on one page folds it away with its answer, every time; nothing is deleted, and search still
-- finds it. set_aside_at: when it was set aside; null = in the conversation's main line. Backups and Recently deleted
-- keep it. A nullable column without a default doesn't rewrite the table; it is read only with the chats of one
-- conversation, which are found by their own index, so it needs no index of its own.
ALTER TABLE prompt_entry ADD COLUMN set_aside_at TIMESTAMPTZ;

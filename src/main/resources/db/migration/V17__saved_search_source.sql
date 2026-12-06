-- The AI tool filter in saved searches: a saved search of chats can keep only those saved by one AI tool (the chats'
-- source, e.g. claude-code-mcp). A new nullable column: existing saved searches are for every tool, and no table is
-- rewritten.
ALTER TABLE saved_search ADD COLUMN source TEXT;

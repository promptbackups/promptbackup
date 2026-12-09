-- Hide from AI tools: a workspace whose chats and notes the AI tools connected to PromptBackup (MCP) can't find or
-- read, as if it weren't there; the app shows it as before, and saving to it still works. ai_hidden_at: when the user
-- hid it; null = AI tools read it like any other. Backups carry it. A nullable column without a default doesn't
-- rewrite the table, and the list of workspaces is small: no index.
ALTER TABLE workspace ADD COLUMN ai_hidden_at TIMESTAMPTZ;

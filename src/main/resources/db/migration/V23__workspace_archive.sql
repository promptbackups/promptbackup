-- Archive: a workspace taken out of the sidebar's list without touching anything in it, and put back with Restore.
-- archived_at: when it was archived; null = in the list. A new chat or note saved to it clears it (the work goes on
-- there); chats moved into it don't. Backups carry it. A nullable column without a default doesn't rewrite the table,
-- and the list of workspaces is small: no index.
ALTER TABLE workspace ADD COLUMN archived_at TIMESTAMPTZ;

-- Recently deleted: a deleted chat waits here for 30 days before it is gone for good, so a slip can be undone.
--   id          the chat's own id: a restore gives it back (prompt_entry ids come from a sequence, never reused)
--   workspace   the workspace's name when the chat was deleted, to bring it back even if the workspace is gone
--   chat        the chat's other columns as they were (model, source, conversation, tags, times, star, ...)
--   highlights  the chat's highlights; note_ids: the notes made from it, linked to it again on restore
-- Its code blocks and keys-and-passwords findings are not kept: they are read again from the text on restore.
-- Nothing else reads this table, so searches, counts, threads and backups never see a deleted chat.
CREATE TABLE deleted_chat (
    id           BIGINT       PRIMARY KEY,
    workspace_id BIGINT       REFERENCES workspace (id) ON DELETE SET NULL,
    workspace    VARCHAR(255) NOT NULL,
    prompt       TEXT         NOT NULL,
    response     TEXT         NOT NULL,
    chat         JSONB        NOT NULL,
    highlights   JSONB        NOT NULL DEFAULT '[]',
    note_ids     BIGINT[]     NOT NULL DEFAULT '{}',
    deleted_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
-- newest first for the list, oldest first for the clean-up after 30 days
CREATE INDEX ix_deleted_chat_deleted ON deleted_chat (deleted_at DESC, id DESC);
-- deleting a workspace sets workspace_id to null here
CREATE INDEX ix_deleted_chat_workspace ON deleted_chat (workspace_id);

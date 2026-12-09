-- AI tools can suggest marks too: that a passage of a chat is a decision, an open question or a dead end (action
-- mark), or that decisions, open questions or dead ends no longer hold (action outdated). Like every suggestion it
-- changes nothing until its user applies it. Only the check on the action widens to let the two new words in, and
-- nullable columns without defaults are added: every suggestion waiting stays as it is.
ALTER TABLE suggestion DROP CONSTRAINT suggestion_action_check;
ALTER TABLE suggestion ADD CONSTRAINT suggestion_action_check
    CHECK (action IN ('move', 'rename', 'delete', 'mark', 'outdated'));

ALTER TABLE suggestion ADD COLUMN kind text;         -- mark: decision, question or dead_end
ALTER TABLE suggestion ADD COLUMN field text;        -- mark: where its words are, prompt or response
ALTER TABLE suggestion ADD COLUMN quote text;        -- mark: its words, as the AI tool gave them
ALTER TABLE suggestion ADD COLUMN note text;         -- mark: a note to keep with it
ALTER TABLE suggestion ADD COLUMN mark_ids bigint[]; -- outdated: the marks (chat_ids: their chats)

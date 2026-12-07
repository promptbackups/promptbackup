-- A reminder: the day its user wants to come back to this chat. From that day on the chat is due, and the reminders
-- list shows it first. Nullable: most chats have none. Setting one is not an edit, so updated_at stays.
-- A nullable column without a default doesn't rewrite the table.
ALTER TABLE prompt_entry ADD COLUMN remind_on DATE;

-- Few chats have one: a partial index serves the reminders list (the oldest day first) and its counts, and adds no
-- work for the other rows.
CREATE INDEX ix_prompt_entry_remind_on ON prompt_entry (remind_on, id) WHERE remind_on IS NOT NULL;

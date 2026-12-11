-- The pinned conversations in an order of one's own: pin_rank is a pinned chat's place in the sidebar's Pinned list,
-- lowest first; a conversation takes the lowest place of its chats. A new pin goes on top (one above the lowest
-- place); setting the order numbers the pinned conversations 1, 2, 3 ... again. Null = no place: pins from before this
-- version, and after "newest pin first", follow the placed ones, the newest pin first. Unpinning clears the place, so
-- pinning again puts the conversation on top.
-- A nullable column without a default doesn't rewrite the table, and no chat changes; the pinned chats are few and
-- already found through ix_prompt_entry_pinned, so it needs no index of its own.
ALTER TABLE prompt_entry ADD COLUMN pin_rank BIGINT;

-- Starred chats in an order of one's own: star_rank is a starred chat's place in the Starred list, lowest first.
-- A new star goes on top (one below the lowest place); moving a chat numbers the starred ones 1, 2, 3 ... again.
-- Null = no place yet (stars from before this version): those follow the placed ones, newest star first, and get one
-- at the first move. Taking a star off keeps the place, so a star given back after a slip returns to where it was.
-- A nullable column without a default doesn't rewrite the table; the Starred list is small and already found through
-- ix_prompt_entry_starred, so it needs no index of its own.
ALTER TABLE prompt_entry ADD COLUMN star_rank BIGINT;

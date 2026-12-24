-- Whether a value found is one that, once blanked out, has its other copies masked by Sync to cloud (not one under 8
-- characters, a word or a name in code), so that the question before blanking out can say so without reading the chats.
-- Null for what was found before this column: it counts as not masked until the chat is checked again.
ALTER TABLE secret_finding ADD COLUMN copies_masked BOOLEAN;

-- A workspace's colour (null: none, the app's teal): a dot by its name and the edge of its chats and notes in a list,
-- so that the chats of several workspaces stand apart. Additive: a nullable column, no default, no table rewrite;
-- every workspace keeps no colour until its user picks one. Blue, yellow and red are the colours any two of which,
-- and each next to the teal, stay easy to tell apart in both themes.
ALTER TABLE workspace ADD COLUMN color VARCHAR(16) CHECK (color IN ('blue', 'yellow', 'red'));

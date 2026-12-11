-- Workspaces in an order of one's own (the sidebar's list, and every menu that picks a workspace): list_rank is a
-- workspace's place, lowest first. Null = no place: without an order of one's own no workspace has one and they are
-- listed by name, as before. Setting the order numbers every workspace 1, 2, 3 ...; a new workspace then takes the
-- place after the last one; "Back to A-Z" clears them all.
-- A nullable column without a default doesn't rewrite the table, and no workspace changes; workspaces are few, so it
-- needs no index.
ALTER TABLE workspace ADD COLUMN list_rank BIGINT;

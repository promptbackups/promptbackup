-- The name the cloud gave a workspace or notebook it made for sync, so that "Remove the cloud copy" can take away
-- those it left empty without touching what was made there. NULL for everything else, and always on the desktop.
ALTER TABLE workspace ADD COLUMN sync_created_as VARCHAR(255);
ALTER TABLE notebook  ADD COLUMN sync_created_as VARCHAR(255);

-- The cloud marks every chat and note sync created, so that "Remove the cloud copy" can take them all, whichever
-- computer sent them, and nothing that was saved straight into the cloud. Always false on the desktop.
ALTER TABLE prompt_entry ADD COLUMN sync_made BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE note         ADD COLUMN sync_made BOOLEAN NOT NULL DEFAULT false;
-- On the desktop: the account a removal that has not finished was for (NULL for a pasted token).
ALTER TABLE sync_setting ADD COLUMN removal_email TEXT;

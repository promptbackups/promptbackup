-- Set while "Remove the cloud copy" has started and not finished, so that the dialog does not offer to upload again
-- what the person asked to remove, also after a restart or a sign-in. Turning sync on again, or finishing, clears it.
ALTER TABLE sync_setting ADD COLUMN removal_unfinished BOOLEAN NOT NULL DEFAULT false;

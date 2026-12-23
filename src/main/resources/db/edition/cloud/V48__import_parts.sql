-- What a chat imported from parts of a split ChatGPT download shows and still waits for, so that parts chosen later can
-- be put into it (PBACKUP-22). NULL for every other chat. Backups don't carry it: a chat without it is at worst added
-- again, never rewritten because of its loss.
ALTER TABLE prompt_entry ADD COLUMN import_parts jsonb;

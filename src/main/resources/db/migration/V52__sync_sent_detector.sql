-- On the desktop, of each chat and note last sent: which secret detector blanked it and a hash of what was sent, so
-- that a better detector sends again what it blanks differently, and nothing else. NULL: not known.
ALTER TABLE sync_sent ADD COLUMN detector  SMALLINT;
ALTER TABLE sync_sent ADD COLUMN sent_hash VARCHAR(64);

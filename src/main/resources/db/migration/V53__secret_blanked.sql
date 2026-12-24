-- Of each key or password blanked out on this PC: the SHA-256 and the length of the value, never the value itself, so
-- that Sync to cloud can mask its other copies in what it sends. Rows are only added.
CREATE TABLE secret_blanked (
    fingerprint VARCHAR(64) PRIMARY KEY,
    length      INTEGER     NOT NULL
);

-- how many of those there were when each chat and note last sent was masked: with more, it is looked at again
ALTER TABLE sync_sent ADD COLUMN blanked INTEGER;

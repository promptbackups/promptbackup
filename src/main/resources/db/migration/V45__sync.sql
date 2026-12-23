-- Sync to cloud (desktop to cloud). Every chat and note gets an id that means the same on both sides; the desktop
-- remembers a fingerprint of what it last sent, so new, edited and deleted ones are found by comparing.
ALTER TABLE prompt_entry ADD COLUMN sync_id UUID NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE note         ADD COLUMN sync_id UUID NOT NULL DEFAULT gen_random_uuid();
CREATE UNIQUE INDEX uq_prompt_entry_sync ON prompt_entry (sync_id);
CREATE UNIQUE INDEX uq_note_sync ON note (sync_id);

-- one row: off until the user turns it on
CREATE TABLE sync_setting (
    one            BOOLEAN     PRIMARY KEY DEFAULT true CHECK (one),
    enabled        BOOLEAN     NOT NULL DEFAULT false,
    url            TEXT,
    token          TEXT,
    last_synced_at TIMESTAMPTZ,
    last_error     TEXT
);

CREATE TABLE sync_sent (
    sync_id     UUID        PRIMARY KEY,
    kind        VARCHAR(10) NOT NULL,
    fingerprint VARCHAR(32) NOT NULL
);

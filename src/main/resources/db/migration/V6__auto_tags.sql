-- Tags worked out from the text by com.kvn.promptstore.tagging (on this PC; nothing is sent anywhere).
--   auto_tags       which of `tags` were added automatically, so a better extractor can redo them without touching
--                   tags a person or an AI tool chose
--   tagged_version  the extractor version that last tagged the row; 0 = never. The background backfill picks up
--                   rows below the current version. A person editing the tags sets it to current and auto_tags to {}.
-- Adding a column with a constant default doesn't rewrite the table.
ALTER TABLE prompt_entry
    ADD COLUMN auto_tags      TEXT[]   NOT NULL DEFAULT '{}',
    ADD COLUMN tagged_version SMALLINT NOT NULL DEFAULT 0;

ALTER TABLE note
    ADD COLUMN auto_tags      TEXT[]   NOT NULL DEFAULT '{}',
    ADD COLUMN tagged_version SMALLINT NOT NULL DEFAULT 0;

CREATE INDEX ix_prompt_entry_tagged_version ON prompt_entry (tagged_version);
CREATE INDEX ix_note_tagged_version ON note (tagged_version);

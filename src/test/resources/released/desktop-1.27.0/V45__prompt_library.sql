-- The prompt library (PBACKUP-27): every prompt template gets a description, tags, a star and how often it was used
-- on this PC (copied in the app, or run as a slash command). Tags are kept as typed and compared without case, so one
-- prompt can be in several groups. Columns are only added, with defaults: existing templates are untouched and join
-- the library with no description, no tags, no star and no uses. Version 45: V43 and V44 belong to other changes.
ALTER TABLE prompt_template
    ADD COLUMN description  VARCHAR(500) NOT NULL DEFAULT '',
    ADD COLUMN tags         TEXT[]       NOT NULL DEFAULT '{}',
    ADD COLUMN starred_at   TIMESTAMPTZ,
    ADD COLUMN use_count    INTEGER      NOT NULL DEFAULT 0,
    ADD COLUMN last_used_at TIMESTAMPTZ;

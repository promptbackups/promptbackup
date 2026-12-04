-- Iteration 2: workspace path, spec-sized metadata columns, tags + model in the prompt full-text vector,
-- notebooks (every note lives in one), note provenance (source prompt), note tags in the note vector,
-- and full-text vectors that can never overflow Postgres' 1 MB tsvector limit (large CJK/emoji text used to fail
-- the whole insert with "string is too long for tsvector"; the stored text itself is never shortened).

-- array_to_string() is only STABLE; for text[] it is deterministic, so this wrapper may be used in generated columns.
CREATE FUNCTION pb_join_tags(tags TEXT[]) RETURNS TEXT
    LANGUAGE sql IMMUTABLE PARALLEL SAFE
AS $$ SELECT coalesce(array_to_string(tags, ' '), '') $$;

-- to_tsvector over at most max_chars, halving the indexed prefix until the vector fits (never raises)
CREATE FUNCTION pb_tsv(txt TEXT, max_chars INT) RETURNS TSVECTOR
    LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE
AS $$
DECLARE
    n INT := max_chars;
BEGIN
    LOOP
        BEGIN
            RETURN to_tsvector('english'::regconfig, left(coalesce(txt, ''), n));
        EXCEPTION WHEN program_limit_exceeded THEN
            n := n / 2;
        END;
    END LOOP;
END
$$;

-- prompt document vector, weights: prompt A, tags B, response C, model D (same halving guard on the whole vector)
CREATE FUNCTION pb_prompt_doc_tsv(prompt TEXT, tags TEXT[], response TEXT, model TEXT) RETURNS TSVECTOR
    LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE
AS $$
DECLARE
    n INT := 250000;
BEGIN
    LOOP
        BEGIN
            RETURN setweight(to_tsvector('english'::regconfig, left(coalesce(prompt, ''), n)), 'A') ||
                   setweight(to_tsvector('english'::regconfig, pb_join_tags(tags)), 'B') ||
                   setweight(to_tsvector('english'::regconfig, left(coalesce(response, ''), n)), 'C') ||
                   setweight(to_tsvector('english'::regconfig, coalesce(model, '')), 'D');
        EXCEPTION WHEN program_limit_exceeded THEN
            n := n / 2;
        END;
    END LOOP;
END
$$;

-- note document vector, weights: title A, content B, tags C
CREATE FUNCTION pb_note_doc_tsv(title TEXT, content TEXT, tags TEXT[]) RETURNS TSVECTOR
    LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE
AS $$
DECLARE
    n INT := 250000;
BEGIN
    LOOP
        BEGIN
            RETURN setweight(to_tsvector('english'::regconfig, coalesce(title, '')), 'A') ||
                   setweight(to_tsvector('english'::regconfig, left(coalesce(content, ''), n)), 'B') ||
                   setweight(to_tsvector('english'::regconfig, pb_join_tags(tags)), 'C');
        EXCEPTION WHEN program_limit_exceeded THEN
            n := n / 2;
        END;
    END LOOP;
END
$$;

-- ---------------------------------------------------------------- workspaces
ALTER TABLE workspace ALTER COLUMN name TYPE VARCHAR(255);
ALTER TABLE workspace ADD COLUMN path TEXT;

-- ---------------------------------------------------------------- prompts
ALTER TABLE prompt_entry ALTER COLUMN model TYPE VARCHAR(128);
ALTER TABLE prompt_entry ALTER COLUMN source TYPE VARCHAR(64);
ALTER TABLE prompt_entry ALTER COLUMN source SET DEFAULT 'manual';
ALTER TABLE prompt_entry ALTER COLUMN conversation_id TYPE VARCHAR(255);

DROP INDEX IF EXISTS ix_prompt_entry_doc_tsv;
DROP INDEX IF EXISTS ix_prompt_entry_prompt_tsv;
DROP INDEX IF EXISTS ix_prompt_entry_response_tsv;
ALTER TABLE prompt_entry DROP COLUMN doc_tsv, DROP COLUMN prompt_tsv, DROP COLUMN response_tsv;
ALTER TABLE prompt_entry
    ADD COLUMN prompt_tsv   TSVECTOR GENERATED ALWAYS AS (pb_tsv(prompt, 250000)) STORED,
    ADD COLUMN response_tsv TSVECTOR GENERATED ALWAYS AS (pb_tsv(response, 250000)) STORED,
    ADD COLUMN doc_tsv      TSVECTOR GENERATED ALWAYS AS (pb_prompt_doc_tsv(prompt, tags, response, model)) STORED;
CREATE INDEX ix_prompt_entry_doc_tsv ON prompt_entry USING gin (doc_tsv);
CREATE INDEX ix_prompt_entry_prompt_tsv ON prompt_entry USING gin (prompt_tsv);
CREATE INDEX ix_prompt_entry_response_tsv ON prompt_entry USING gin (response_tsv);

-- ---------------------------------------------------------------- notebooks
CREATE TABLE notebook (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    workspace_id BIGINT       NOT NULL REFERENCES workspace (id) ON DELETE CASCADE,
    name         VARCHAR(255) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_notebook_name ON notebook (workspace_id, lower(name));

-- existing notes move into a "General" notebook of their workspace
INSERT INTO notebook (workspace_id, name)
SELECT DISTINCT workspace_id, 'General' FROM note;

ALTER TABLE note ADD COLUMN notebook_id BIGINT REFERENCES notebook (id) ON DELETE CASCADE;
UPDATE note n SET notebook_id = nb.id
FROM notebook nb
WHERE nb.workspace_id = n.workspace_id AND nb.name = 'General';
ALTER TABLE note ALTER COLUMN notebook_id SET NOT NULL;
CREATE INDEX ix_note_notebook_updated ON note (notebook_id, updated_at DESC);
CREATE INDEX ix_note_updated ON note (updated_at DESC);

-- ---------------------------------------------------------------- notes
ALTER TABLE note ALTER COLUMN source TYPE VARCHAR(64);
ALTER TABLE note ALTER COLUMN source SET DEFAULT 'manual';
ALTER TABLE note ADD COLUMN model VARCHAR(128);
ALTER TABLE note ADD COLUMN source_prompt_id BIGINT REFERENCES prompt_entry (id) ON DELETE SET NULL;
ALTER TABLE note ADD COLUMN source_prompt TEXT;
CREATE INDEX ix_note_source_prompt ON note (source_prompt_id);

-- title grows to 500; generated columns that read title/content must be dropped first
DROP INDEX IF EXISTS ix_note_doc_tsv;
ALTER TABLE note DROP COLUMN doc_tsv, DROP COLUMN title_tsv, DROP COLUMN content_tsv;
ALTER TABLE note ALTER COLUMN title TYPE VARCHAR(500);
ALTER TABLE note
    ADD COLUMN title_tsv   TSVECTOR GENERATED ALWAYS AS (pb_tsv(title, 500)) STORED,
    ADD COLUMN content_tsv TSVECTOR GENERATED ALWAYS AS (pb_tsv(content, 250000)) STORED,
    ADD COLUMN doc_tsv     TSVECTOR GENERATED ALWAYS AS (pb_note_doc_tsv(title, content, tags)) STORED;
CREATE INDEX ix_note_doc_tsv ON note USING gin (doc_tsv);

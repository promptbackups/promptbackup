-- PromptBackup schema: workspaces, verbatim prompt/response entries, notes.
-- Search: weighted english tsvectors (generated, stored) + pg_trgm for fuzzy/exact/regex.

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE workspace (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name        VARCHAR(200) NOT NULL,
    description TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_workspace_name ON workspace (lower(name));

CREATE TABLE prompt_entry (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    workspace_id    BIGINT       NOT NULL REFERENCES workspace (id) ON DELETE CASCADE,
    prompt          TEXT         NOT NULL,
    response        TEXT         NOT NULL DEFAULT '',
    model           VARCHAR(100),
    source          VARCHAR(50)  NOT NULL DEFAULT 'api',
    conversation_id VARCHAR(200),
    tags            TEXT[]       NOT NULL DEFAULT '{}',
    content_hash    CHAR(64)     NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- tsvector input is capped so huge dumps never hit the 1 MB tsvector limit; text itself is stored whole.
    prompt_tsv      TSVECTOR GENERATED ALWAYS AS (to_tsvector('english'::regconfig, left(prompt, 250000))) STORED,
    response_tsv    TSVECTOR GENERATED ALWAYS AS (to_tsvector('english'::regconfig, left(response, 250000))) STORED,
    doc_tsv         TSVECTOR GENERATED ALWAYS AS (
                        setweight(to_tsvector('english'::regconfig, left(prompt, 250000)), 'A') ||
                        setweight(to_tsvector('english'::regconfig, left(response, 250000)), 'B')) STORED,
    CONSTRAINT uq_prompt_entry_content UNIQUE (workspace_id, content_hash)
);
CREATE INDEX ix_prompt_entry_ws_created ON prompt_entry (workspace_id, created_at DESC);
CREATE INDEX ix_prompt_entry_created ON prompt_entry (created_at DESC);
CREATE INDEX ix_prompt_entry_model ON prompt_entry (model);
CREATE INDEX ix_prompt_entry_tags ON prompt_entry USING gin (tags);
CREATE INDEX ix_prompt_entry_doc_tsv ON prompt_entry USING gin (doc_tsv);
CREATE INDEX ix_prompt_entry_prompt_tsv ON prompt_entry USING gin (prompt_tsv);
CREATE INDEX ix_prompt_entry_response_tsv ON prompt_entry USING gin (response_tsv);
CREATE INDEX ix_prompt_entry_prompt_trgm ON prompt_entry USING gin (prompt gin_trgm_ops);
CREATE INDEX ix_prompt_entry_response_trgm ON prompt_entry USING gin (response gin_trgm_ops);

CREATE TABLE note (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    workspace_id BIGINT       NOT NULL REFERENCES workspace (id) ON DELETE CASCADE,
    title        VARCHAR(300) NOT NULL,
    content      TEXT         NOT NULL DEFAULT '',
    tags         TEXT[]       NOT NULL DEFAULT '{}',
    source       VARCHAR(50)  NOT NULL DEFAULT 'api',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    title_tsv    TSVECTOR GENERATED ALWAYS AS (to_tsvector('english'::regconfig, title)) STORED,
    content_tsv  TSVECTOR GENERATED ALWAYS AS (to_tsvector('english'::regconfig, left(content, 250000))) STORED,
    doc_tsv      TSVECTOR GENERATED ALWAYS AS (
                     setweight(to_tsvector('english'::regconfig, title), 'A') ||
                     setweight(to_tsvector('english'::regconfig, left(content, 250000)), 'B')) STORED
);
CREATE INDEX ix_note_ws_created ON note (workspace_id, created_at DESC);
CREATE INDEX ix_note_tags ON note USING gin (tags);
CREATE INDEX ix_note_doc_tsv ON note USING gin (doc_tsv);
CREATE INDEX ix_note_title_trgm ON note USING gin (title gin_trgm_ops);
CREATE INDEX ix_note_content_trgm ON note USING gin (content gin_trgm_ops);

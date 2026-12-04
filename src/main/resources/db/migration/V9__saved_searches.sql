-- Saved searches ("smart folders"): a search with all its filters, kept under a name and shown in the sidebar. The
-- values are the search box's own (target 'prompts' or 'notes'; mode, scope and sort in lower case; dates are whole
-- days). A saved search of one workspace or notebook goes away with it; one of every workspace has no workspace_id.
-- A new table: existing data is untouched.
CREATE TABLE saved_search (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name         VARCHAR(255) NOT NULL,
    target       VARCHAR(10)  NOT NULL DEFAULT 'prompts' CHECK (target IN ('prompts', 'notes')),
    workspace_id BIGINT REFERENCES workspace (id) ON DELETE CASCADE,
    notebook_id  BIGINT REFERENCES notebook (id) ON DELETE CASCADE,
    q            TEXT         NOT NULL DEFAULT '',
    mode         VARCHAR(10)  NOT NULL DEFAULT 'fulltext',
    scope        VARCHAR(10)  NOT NULL DEFAULT 'all',
    sort         VARCHAR(10)  NOT NULL DEFAULT 'auto',
    model        TEXT,
    tags         TEXT[]       NOT NULL DEFAULT '{}',
    date_from    DATE,
    date_to      DATE,
    starred      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Names are unique ignoring case; the sidebar lists them in this order.
CREATE UNIQUE INDEX ux_saved_search_name ON saved_search (lower(name));

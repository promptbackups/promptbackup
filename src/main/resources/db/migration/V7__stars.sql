-- Stars: an answer someone starred to find again; starred_at is when (null = not starred). Starring is not an edit,
-- so updated_at stays as it was. Like everything else, stars stay on this PC.
-- A nullable column without a default doesn't rewrite the table.
ALTER TABLE prompt_entry ADD COLUMN starred_at TIMESTAMPTZ;

-- Few answers are starred: a partial index serves the Starred view, the starred count of each workspace and the
-- newest-first order, and adds no work for the other rows.
CREATE INDEX ix_prompt_entry_starred ON prompt_entry (workspace_id, created_at) WHERE starred_at IS NOT NULL;

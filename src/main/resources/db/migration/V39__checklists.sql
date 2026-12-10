-- Checklists: the to-do lists AI tools write in their answers ("- [ ] step", "1. [x] step"), ticked off here and
-- found again under Checklists. The answer's text is never changed: its user's ticks are kept beside it. Everything
-- happens on this PC (com.kvn.promptstore.checklist).
--   checklist_items    how many checklist items the answer holds, in the order the answer view draws them (0: none)
--   checklist_open     how many of them are not done (an item the AI wrote as done counts as done until unticked)
--   checklist_ticks    its user's own ticks, [{"position", "key", "done", "at"}] (null: none); the key names the
--                      item's words, so a tick never passes to another item when the answer is edited
--   checklist_version  the reader version that last counted the answer; 0 = never. A background job counts the
--                      answers below the current version (saved before this existed, or restored from a backup).
-- Columns with constant defaults and a nullable one: existing data is untouched and no table is rewritten.
ALTER TABLE prompt_entry ADD COLUMN checklist_items SMALLINT NOT NULL DEFAULT 0;
ALTER TABLE prompt_entry ADD COLUMN checklist_open SMALLINT NOT NULL DEFAULT 0;
ALTER TABLE prompt_entry ADD COLUMN checklist_ticks JSONB;
ALTER TABLE prompt_entry ADD COLUMN checklist_version SMALLINT NOT NULL DEFAULT 0;

-- the Checklists list and its counts: only the answers with a checklist, a few among many
CREATE INDEX ix_prompt_entry_checklist ON prompt_entry (workspace_id, created_at) WHERE checklist_items > 0;
-- the background job's look for answers left to read
CREATE INDEX ix_prompt_entry_checklist_version ON prompt_entry (checklist_version);

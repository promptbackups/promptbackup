-- Highlight kinds: a highlight can say what its passage is to the project, a decision (what was settled) or an open
-- question (what is still to settle). None (null) is a plain highlight, as every highlight made before. A new nullable
-- column without a default: existing highlights are untouched.
ALTER TABLE highlight ADD COLUMN kind VARCHAR(16) CHECK (kind IN ('decision', 'question'));

-- A project's decisions and open questions, newest first, without reading through the plain highlights.
CREATE INDEX ix_highlight_kind ON highlight (created_at DESC, id DESC) WHERE kind IS NOT NULL;

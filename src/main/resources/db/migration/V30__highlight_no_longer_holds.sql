-- A mark can stop holding: a decision replaced or reversed, an open question answered, a dead end worth trying again.
-- Its user says so on the mark, which stays, as history, with when it stopped holding; none (null) holds, as every mark
-- made before. A new nullable column without a default: existing highlights are untouched.
ALTER TABLE highlight ADD COLUMN outdated_at TIMESTAMPTZ;

-- The Highlights list puts what still holds first, newest first: its first page from this index, not from a sort of
-- every highlight (0.5 ms instead of 22 over 60,000).
CREATE INDEX ix_highlight_holding ON highlight ((outdated_at IS NOT NULL), created_at DESC, id DESC);

-- Dead ends: a third kind of highlight next to decisions and open questions, for what was tried or considered and
-- ruled out, so it isn't tried again. Only the check on the kind widens to let the new word in: every highlight stays
-- as it is, and any other word is still refused.
ALTER TABLE highlight DROP CONSTRAINT highlight_kind_check;
ALTER TABLE highlight ADD CONSTRAINT highlight_kind_check CHECK (kind IN ('decision', 'question', 'dead_end'));

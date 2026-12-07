-- A chapter its user started at this question: the name of the topic a long conversation turns to here. The questions
-- after it, up to the next chapter, are that chapter's. Nullable: most questions start none.
ALTER TABLE prompt_entry ADD COLUMN chapter TEXT;

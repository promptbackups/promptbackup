-- A short name its user gave this question ("Report of December 1"), shown in place of its first words wherever the
-- questions of its conversation are listed. Nullable: most questions have none. Only adds a column; no chat changes.
ALTER TABLE prompt_entry ADD COLUMN question_name TEXT;

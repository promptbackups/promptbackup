-- Which of what the user marked went along with a read of an AI tool: how many decisions, open questions, dead ends
-- and plain highlights it was shown with the chats it found or read, by kind ({"dead_end": 1, "highlight": 2}). Only
-- adds a column: every read listed so far stays as it was, with none.
ALTER TABLE ai_read ADD COLUMN marks JSONB NOT NULL DEFAULT '{}';

-- Which imported request a chat an AI tool saved stands for. The Copilot import doesn't save a request again when
-- Copilot saved it itself through PromptBackup while it ran; this row keeps that chat from standing for a second
-- request asking the same, in another session imported in a later part or another import. The chat itself is never
-- changed. A chat's row goes away with the chat. A new table: existing data is untouched.
CREATE TABLE import_match (
    prompt_id       BIGINT      PRIMARY KEY REFERENCES prompt_entry (id) ON DELETE CASCADE,
    source          TEXT        NOT NULL,
    conversation_id TEXT        NOT NULL,
    matched_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- The code library: the fenced code blocks of every saved answer (the "Code" view and the MCP tool search_code), read
-- out of the response on this PC by com.kvn.promptstore.code. Nothing is sent anywhere. The blocks are worked out
-- again from the answer whenever it changes, so they are never the only copy of anything.
--   position      the block's place among the answer's code blocks, as the answer view draws them (1 = first)
--   language      one name per language, in lower case ("py" and "python" are both python); "text" when unlabelled
--   code          the code exactly as in the answer (line endings as LF)
--   code_version  on prompt_entry: the extractor version that last read the answer; 0 = never. A background job reads
--                 the answers below the current version (saved before this existed, or restored from a backup).
-- A new table and a column with a constant default: existing data is untouched and no table is rewritten.
CREATE TABLE code_block (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    prompt_id  BIGINT      NOT NULL REFERENCES prompt_entry (id) ON DELETE CASCADE,
    position   SMALLINT    NOT NULL,
    language   VARCHAR(40) NOT NULL,
    code       TEXT        NOT NULL,
    line_count INT         NOT NULL,
    CONSTRAINT uq_code_block_position UNIQUE (prompt_id, position)
);

CREATE INDEX ix_code_block_language ON code_block (language);
-- searching inside code: case-insensitive substrings (pg_trgm is installed by V1)
CREATE INDEX ix_code_block_code_trgm ON code_block USING gin (code gin_trgm_ops);

ALTER TABLE prompt_entry ADD COLUMN code_version SMALLINT NOT NULL DEFAULT 0;
CREATE INDEX ix_prompt_entry_code_version ON prompt_entry (code_version);

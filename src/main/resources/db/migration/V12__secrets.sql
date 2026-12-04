-- The "Keys and passwords" check: keys, tokens and passwords pasted into saved chats, found on this PC by
-- com.kvn.promptstore.secret. Nothing is sent anywhere. What is found is worked out again whenever the exchange
-- changes, so it never holds more than the chat itself: where the value is, what kind it looks like, a few characters
-- of it (hint), the text around it and the start of the question with every secret masked, and a SHA-256 fingerprint.
--   field           which text: 'prompt' or 'response'
--   start_at/end_at where the value is, in UTF-16 code units (as Java and JavaScript count; end exclusive)
--   secret_version  on prompt_entry: the detector version that last checked the exchange; 0 = never. A background job
--                   checks those below the current version (saved before this existed, or restored from a backup).
-- secret_ignored: values someone marked "Not a secret", by fingerprint; they are not flagged again in any chat.
-- New tables and a column with a constant default: existing data is untouched and no table is rewritten.
CREATE TABLE secret_finding (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    prompt_id   BIGINT       NOT NULL REFERENCES prompt_entry (id) ON DELETE CASCADE,
    field       VARCHAR(8)   NOT NULL CHECK (field IN ('prompt', 'response')),
    kind        VARCHAR(40)  NOT NULL,
    start_at    INT          NOT NULL,
    end_at      INT          NOT NULL,
    hint        VARCHAR(80)  NOT NULL,
    before_text VARCHAR(200) NOT NULL,
    after_text  VARCHAR(200) NOT NULL,
    question    VARCHAR(400) NOT NULL,
    fingerprint CHAR(64)     NOT NULL
);

CREATE INDEX ix_secret_finding_prompt ON secret_finding (prompt_id);
CREATE INDEX ix_secret_finding_fingerprint ON secret_finding (fingerprint);

CREATE TABLE secret_ignored (
    fingerprint CHAR(64)    PRIMARY KEY,
    kind        VARCHAR(40) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE prompt_entry ADD COLUMN secret_version SMALLINT NOT NULL DEFAULT 0;
CREATE INDEX ix_prompt_entry_secret_version ON prompt_entry (secret_version);

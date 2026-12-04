-- Stored copies of the images, videos and audio in saved notes (the Chrome extension uploads them with an AI answer).
-- Content-addressed: the SHA-256 of the bytes is the id, so a file is stored once and note Markdown references it as
-- /api/attachments/<sha256>/<name>, the same in every database an export is restored into. An attachment lives as long
-- as some note or prompt text mentions its id (unreferenced ones are deleted after a grace period).
-- Media is already compressed: the bytes are kept out of line without TOAST compression.
CREATE TABLE attachment (
    sha256       CHAR(64)     PRIMARY KEY,
    content_type VARCHAR(127) NOT NULL,
    filename     VARCHAR(255) NOT NULL,
    size_bytes   BIGINT       NOT NULL,
    source_url   TEXT,
    data         BYTEA        NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_attachment_sha256 CHECK (sha256 ~ '^[0-9a-f]{64}$')
);
ALTER TABLE attachment ALTER COLUMN data SET STORAGE EXTERNAL;
CREATE INDEX ix_attachment_created ON attachment (created_at);

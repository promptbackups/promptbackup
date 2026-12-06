-- "Contains" in saved searches: a saved search of chats can keep only those holding code blocks, images, videos, audio
-- clips or highlights (the ids of com.kvn.promptstore.search.ContentKind, in that order). A new column with a constant
-- default: existing saved searches contain nothing in particular, and no table is rewritten.
ALTER TABLE saved_search ADD COLUMN content_kinds TEXT[] NOT NULL DEFAULT '{}';

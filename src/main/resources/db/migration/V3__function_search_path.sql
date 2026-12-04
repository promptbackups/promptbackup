-- pg_dump / pg_restore (and any session) may run with search_path = ''. The generated tsvector columns call these
-- helpers, whose bodies used unqualified names (pb_join_tags), so a restored dump silently lost every prompt and note.
-- Pin each helper's search path; results are unchanged, so no table rewrite is needed.
ALTER FUNCTION pb_join_tags(TEXT[]) SET search_path = pg_catalog, public;
ALTER FUNCTION pb_tsv(TEXT, INT) SET search_path = pg_catalog, public;
ALTER FUNCTION pb_prompt_doc_tsv(TEXT, TEXT[], TEXT, TEXT) SET search_path = pg_catalog, public;
ALTER FUNCTION pb_note_doc_tsv(TEXT, TEXT, TEXT[]) SET search_path = pg_catalog, public;

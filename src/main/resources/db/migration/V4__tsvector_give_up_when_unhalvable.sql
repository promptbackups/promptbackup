-- The document vectors halve the long text (prompt/response, note content) until the tsvector fits in 1 MB. When the
-- parts that are not halved (title, tags, model) overflow on their own, the old loop halved n to 0 and then spun
-- forever, hanging the INSERT. Now it gives up with an empty vector. Results for every input that used to work are
-- unchanged, so no table rewrite is needed. CREATE OR REPLACE resets function settings: the search_path pin from V3
-- is repeated here.
CREATE OR REPLACE FUNCTION pb_prompt_doc_tsv(prompt TEXT, tags TEXT[], response TEXT, model TEXT) RETURNS TSVECTOR
    LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE
    SET search_path = pg_catalog, public
AS $$
DECLARE
    n INT := 250000;
BEGIN
    LOOP
        BEGIN
            RETURN setweight(to_tsvector('english'::regconfig, left(coalesce(prompt, ''), n)), 'A') ||
                   setweight(to_tsvector('english'::regconfig, pb_join_tags(tags)), 'B') ||
                   setweight(to_tsvector('english'::regconfig, left(coalesce(response, ''), n)), 'C') ||
                   setweight(to_tsvector('english'::regconfig, coalesce(model, '')), 'D');
        EXCEPTION WHEN program_limit_exceeded THEN
            IF n = 0 THEN
                RETURN ''::tsvector;
            END IF;
            n := n / 2;
        END;
    END LOOP;
END
$$;

CREATE OR REPLACE FUNCTION pb_note_doc_tsv(title TEXT, content TEXT, tags TEXT[]) RETURNS TSVECTOR
    LANGUAGE plpgsql IMMUTABLE PARALLEL SAFE
    SET search_path = pg_catalog, public
AS $$
DECLARE
    n INT := 250000;
BEGIN
    LOOP
        BEGIN
            RETURN setweight(to_tsvector('english'::regconfig, coalesce(title, '')), 'A') ||
                   setweight(to_tsvector('english'::regconfig, left(coalesce(content, ''), n)), 'B') ||
                   setweight(to_tsvector('english'::regconfig, pb_join_tags(tags)), 'C');
        EXCEPTION WHEN program_limit_exceeded THEN
            IF n = 0 THEN
                RETURN ''::tsvector;
            END IF;
            n := n / 2;
        END;
    END LOOP;
END
$$;

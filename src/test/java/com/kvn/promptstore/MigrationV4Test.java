package com.kvn.promptstore;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The tsvector builders halve the long text on overflow; when the parts they cannot halve (title, tags, model)
 * overflow on their own they must give up with an empty vector instead of looping forever.
 */
class MigrationV4Test extends ApiTestSupport {

    /** ~4 MB of distinct lexemes: far over the 1 MB tsvector limit. */
    private static final String HUGE = "(select string_agg(md5(i::text), ' ') from generate_series(1, 120000) i)";

    private String run(String sql) {
        return new TransactionTemplate(getBean(PlatformTransactionManager.class)).execute(status -> {
            jdbc.sql("set local statement_timeout = '20s'").update();
            return jdbc.sql(sql).query(String.class).single();
        });
    }

    @Test
    void noteVectorEndsWhenTheTitleAloneOverflows() {
        assertThat(run("select pb_note_doc_tsv(" + HUGE + ", 'content', '{}')::text")).isEmpty();
    }

    @Test
    void promptVectorEndsWhenTheModelAloneOverflows() {
        assertThat(run("select pb_prompt_doc_tsv('prompt', '{}', 'response', " + HUGE + ")::text")).isEmpty();
    }

    @Test
    void longBodiesAreStillHalvedAndIndexed() {
        assertThat(run("select pb_note_doc_tsv('kafka title', " + HUGE + ", '{}')::text")).contains("'kafka'");
    }
}

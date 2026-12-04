package com.kvn.promptstore;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Review C1: pg_dump/pg_restore run with search_path = '' — the generated tsvector columns must still compute,
 * otherwise a logical backup restores silently empty.
 */
class MigrationV3Test extends ApiTestSupport {

    @Test
    void generatedColumnsWorkWithEmptySearchPath() {
        new TransactionTemplate(getBean(PlatformTransactionManager.class)).executeWithoutResult(status -> {
            jdbc.sql("set local search_path = ''").update();
            long ws = jdbc.sql("insert into public.workspace(name) values ('restore-test') returning id")
                    .query(Long.class).single();
            jdbc.sql("""
                    insert into public.prompt_entry(workspace_id, prompt, response, tags, model, content_hash)
                    values (?, 'restored prompt', 'restored response', '{dumped}', 'm', 'h')""").param(ws).update();
            long nb = jdbc.sql("insert into public.notebook(workspace_id, name) values (?, 'General') returning id")
                    .param(ws).query(Long.class).single();
            jdbc.sql("insert into public.note(workspace_id, notebook_id, title, content, tags) values (?, ?, 't', 'c', '{x}')")
                    .params(ws, nb).update();
        });
        assertThat(jdbc.sql("select count(*) from prompt_entry where doc_tsv @@ to_tsquery('english', 'dumped')")
                .query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from note").query(Long.class).single()).isEqualTo(1L);
    }
}

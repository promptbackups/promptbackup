package com.kvn.promptstore;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PromptStoreApplicationTests {

    @Autowired
    JdbcClient jdbc;

    @Test
    void contextLoadsAndSchemaIsMigrated() {
        Integer trgm = jdbc.sql("select count(*) from pg_extension where extname = 'pg_trgm'")
                .query(Integer.class).single();
        assertThat(trgm).isEqualTo(1);

        var tables = jdbc.sql("""
                select table_name from information_schema.tables
                where table_schema = 'public' and table_name in ('workspace', 'prompt_entry', 'note')
                order by table_name""").query(String.class).list();
        assertThat(tables).containsExactly("note", "prompt_entry", "workspace");
    }
}

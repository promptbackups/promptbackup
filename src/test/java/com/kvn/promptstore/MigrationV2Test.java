package com.kvn.promptstore;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** V1 → V2 upgrade path on a separate database, plus V2 schema behaviour on the app database. */
class MigrationV2Test extends ApiTestSupport {

    @Autowired
    PostgreSQLContainer postgres;

    private DataSource freshDatabase(String name) {
        jdbc.sql("DROP DATABASE IF EXISTS " + name).update();
        jdbc.sql("CREATE DATABASE " + name).update();
        String url = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
    }

    @Test
    void v1NotesMoveIntoGeneralNotebook() {
        DataSource ds = freshDatabase("migv2");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target("1").load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        long ws = db.sql("insert into workspace(name) values ('legacy') returning id").query(Long.class).single();
        db.sql("insert into note(workspace_id, title, content) values (?, 'Old note', 'kept\r\nverbatim')").param(ws).update();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();

        var row = db.sql("""
                select nb.name, nb.workspace_id, n.content from note n join notebook nb on nb.id = n.notebook_id""")
                .query((rs, i) -> new Object[] {rs.getString(1), rs.getLong(2), rs.getString(3)}).single();
        assertThat(row[0]).isEqualTo("General");
        assertThat(row[1]).isEqualTo(ws);
        assertThat(row[2]).isEqualTo("kept\r\nverbatim");
    }

    @Test
    void promptDocVectorIncludesTagsAndModel() {
        long ws = jdbc.sql("insert into workspace(name) values ('w') returning id").query(Long.class).single();
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, tags, content_hash)
                values (?, 'p', 'r', 'zebramodel', '{zebratag}', 'h')""").param(ws).update();

        assertThat(jdbc.sql("select ts_filter(doc_tsv, '{b}') @@ to_tsquery('english', 'zebratag') from prompt_entry")
                .query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("select ts_filter(doc_tsv, '{d}') @@ to_tsquery('english', 'zebramodel') from prompt_entry")
                .query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("select ts_filter(doc_tsv, '{c}') @@ to_tsquery('english', 'r') from prompt_entry")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void notebookNamesAreUniquePerWorkspaceIgnoringCase() {
        long ws = jdbc.sql("insert into workspace(name) values ('w') returning id").query(Long.class).single();
        jdbc.sql("insert into notebook(workspace_id, name) values (?, 'General')").param(ws).update();
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                jdbc.sql("insert into notebook(workspace_id, name) values (?, 'general')").param(ws).update())
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }
}

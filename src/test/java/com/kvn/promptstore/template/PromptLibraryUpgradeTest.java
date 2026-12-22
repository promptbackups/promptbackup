package com.kvn.promptstore.template;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import com.kvn.promptstore.ApiTestSupport;

/**
 * An update keeps every prompt template exactly as it was (PBACKUP-27, like UpgradeKeepsDataTest): the prompt
 * library's columns are added empty (no description, no tags, no star, no uses), and the old templates take part in
 * what's new.
 */
class PromptLibraryUpgradeTest extends ApiTestSupport {

    /** The newest migration before the prompt library on the branch it was built on (V43 and V44 came with others). */
    private static final String BEFORE_LIBRARY = "42";

    @Autowired
    PostgreSQLContainer postgres;

    private DataSource freshDatabase(String name) {
        jdbc.sql("DROP DATABASE IF EXISTS " + name).update();
        jdbc.sql("CREATE DATABASE " + name).update();
        String url = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
    }

    @Test
    void templatesSavedBeforeTheLibraryStayByteForByteAndJoinIt() {
        DataSource ds = freshDatabase("upgrade_library");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_LIBRARY).load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("""
                insert into prompt_template(name, command, body, created_at, updated_at)
                values ('Code review', 'code-review', '  Review {{file}}\r\n\tnaïve 🚀  \r\n', '2026-12-01T10:00:00Z',
                        '2026-12-02T10:00:00Z'),
                       ('Explain', 'explain', 'Explain {{topic}}', '2026-12-03T10:00:00Z', '2026-12-03T10:00:00Z')""")
                .update();
        String old = "select id, name, command, body, created_at, updated_at from prompt_template order by id";
        String before = db.sql(old).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(old).query().listOfRows().toString()).isEqualTo(before);
        assertThat(db.sql("""
                select count(*) from prompt_template
                where description = '' and tags = '{}' and starred_at is null and use_count = 0
                  and last_used_at is null""").query(Long.class).single()).isEqualTo(2);
        // the old rows take part in what's new: tags, a star and a use
        assertThat(db.sql("""
                update prompt_template set tags = '{Java,review}', starred_at = now(), use_count = use_count + 1,
                       last_used_at = now(), description = 'Finds bugs' where command = 'code-review'""").update())
                .isEqualTo(1);
        assertThat(db.sql("select body from prompt_template where command = 'code-review'").query(String.class)
                .single()).isEqualTo("  Review {{file}}\r\n\tnaïve 🚀  \r\n");
    }
}

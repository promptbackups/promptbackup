package com.kvn.promptstore;

import static org.assertj.core.api.Assertions.assertThat;

import static org.mockito.Mockito.mock;

import com.kvn.promptstore.support.RestartLoop;
import com.kvn.promptstore.sync.SyncService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The desktop and the cloud edition number some migrations differently (docs/adr/0009): the released ones keep their
 * numbers and their bytes, both editions end up with the same database, and a desktop updated from 1.27.0 or 1.28.0
 * keeps every row, with sync off.
 */
class EditionMigrationsTest extends ApiTestSupport {

    /** Number in the desktop's own folder to the number of the same change in the cloud's. */
    private static final Map<String, String> TWINS = Map.of("45", "47", "46", "48", "47", "45", "48", "46");
    private static final Pattern VERSIONED = Pattern.compile("V(\\d+)__.*\\.sql");

    @Autowired
    PostgreSQLContainer postgres;

    private DataSource freshDatabase(String name) {
        jdbc.sql("DROP DATABASE IF EXISTS " + name).update();
        jdbc.sql("CREATE DATABASE " + name).update();
        String url = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
    }

    private static Flyway flyway(DataSource ds, String... locations) {
        return Flyway.configure().dataSource(ds).locations(locations).load();
    }

    /** Version to the lines of the file (line endings aside, which Flyway's checksum ignores too). */
    private static Map<String, List<String>> migrations(String folder) throws IOException {
        Map<String, List<String>> files = new TreeMap<>();
        // subfolders too: Flyway runs what is in them
        for (var resource : new PathMatchingResourcePatternResolver()
                .getResources("classpath*:" + folder + "/**/*.sql")) {
            var name = VERSIONED.matcher(resource.getFilename());
            assertThat(name.matches()).as(resource.getFilename()).isTrue();
            var lines = resource.getContentAsString(StandardCharsets.UTF_8).lines().toList();
            assertThat(files.put(name.group(1), lines)).as("one file per version in " + folder).isNull();
        }
        return files;
    }

    @Test
    void theSharedFolderStopsAt44AndTheEditionsHoldTheSameChangesUnderTheirOwnNumbers() throws IOException {
        assertThat(migrations("db/migration").keySet().stream().map(Integer::parseInt).filter(version -> version < 49))
                .as("below V49 the shared folder holds V1 to V44 and nothing new: the next shared migration is V49 "
                        + "(docs/adr/0009)")
                .containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 44).boxed().toList());
        var desktop = migrations("db/edition/desktop");
        var cloud = migrations("db/edition/cloud");
        assertThat(desktop.keySet()).containsExactlyInAnyOrderElementsOf(TWINS.keySet());
        assertThat(cloud.keySet()).containsExactlyInAnyOrderElementsOf(TWINS.values());
        TWINS.forEach((mine, theirs) -> assertThat(cloud.get(theirs)).as("cloud V%s is desktop V%s", theirs, mine)
                .isEqualTo(desktop.get(mine)));
    }

    @Test
    void theMigrationsThatHaveRunAreUnchanged() throws IOException {
        var desktop = migrations("db/edition/desktop");
        var cloud = migrations("db/edition/cloud");
        assertThat(desktop.get("45")).isEqualTo(migrations("released/desktop-1.27.0").get("45"));
        assertThat(desktop.get("46")).isEqualTo(migrations("released/desktop-1.28.0").get("46"));
        var live = migrations("released/cloud-88f557d");
        assertThat(cloud.get("45")).isEqualTo(live.get("45"));
        assertThat(cloud.get("46")).isEqualTo(live.get("46"));
    }

    /** Columns, indexes and constraints of {@code public}, one per line. */
    private static List<String> shape(DataSource ds) {
        JdbcClient db = JdbcClient.create(ds);
        return db.sql("""
                select 'column ' || table_name || '.' || column_name || ' ' || udt_name || ' ' || is_nullable || ' '
                       || coalesce(column_default, '') || ' ' || coalesce(character_maximum_length::text, '')
                from information_schema.columns where table_schema = 'public' and table_name <> 'flyway_schema_history'
                union all
                select 'index ' || indexdef from pg_indexes
                where schemaname = 'public' and tablename <> 'flyway_schema_history'
                union all
                select 'constraint ' || conrelid::regclass::text || ' ' || conname || ' ' || pg_get_constraintdef(oid)
                from pg_constraint where connamespace = 'public'::regnamespace and conrelid <> 0
                      and conrelid::regclass::text <> 'flyway_schema_history'
                order by 1""").query(String.class).list();
    }

    @Test
    void aNewDesktopAndANewCloudDatabaseHaveTheSameShape() {
        DataSource desktop = freshDatabase("shape_desktop");
        DataSource cloud = freshDatabase("shape_cloud");
        flyway(desktop, Editions.desktop()).migrate();
        flyway(cloud, Editions.cloud()).migrate();

        assertThat(shape(desktop)).isNotEmpty().isEqualTo(shape(cloud));
    }

    private static final String EXACT = "  keep\r\n\tme: naïve 🚀 -----BEGIN x-----  \r\n";

    @Test
    void aDesktopUpdatedFrom1270KeepsEveryRowByteForByteAndSyncIsOff() {
        DataSource ds = freshDatabase("upgrade_127");
        // what 1.27.0 had: the shared migrations up to 44 and its own V45, byte for byte as released
        Flyway.configure().dataSource(ds).locations("classpath:db/migration", "classpath:released/desktop-1.27.0")
                .target("45").load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        fill(db);

        assertUpdateKeepsEveryRow(ds, db, "45", "46", "47", "48", "49", "50", "51", "52", "53", "54");
    }

    @Test
    void aDesktopUpdatedFrom1280KeepsEveryRowByteForByteAndSyncIsOff() {
        DataSource ds = freshDatabase("upgrade_128");
        // 1.28.0 had V46 in the shared folder: the same file, so its database takes the move as no change at all
        Flyway.configure().dataSource(ds).locations("classpath:db/migration", "classpath:released/desktop-1.27.0",
                "classpath:released/desktop-1.28.0").target("46").load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        fill(db);
        db.sql("update prompt_entry set import_parts = '{\"waiting\": [\"file-1\"]}' where response = 'a'").update();

        assertUpdateKeepsEveryRow(ds, db, "45", "46", "47", "48", "49", "50", "51", "52", "53", "54");
    }

    private static void assertUpdateKeepsEveryRow(DataSource ds, JdbcClient db, String... versionsFrom45) {
        var columns = UpgradeSnapshot.columnsOf(db, "public");
        var before = columns.read(db);
        assertThat(before.get("prompt_entry")).startsWith("2 rows");
        assertThat(before.get("prompt_template")).startsWith("1 rows");

        Flyway update = flyway(ds, Editions.desktop()); // what installing the next version does
        update.migrate();
        update.validate();

        assertThat(columns.read(db)).isEqualTo(before);
        assertThat(db.sql("select version from flyway_schema_history where version::int >= 45 order by version::int")
                .query(String.class).list()).containsExactly(versionsFrom45);
        assertThat(db.sql("select prompt from prompt_entry where response = 'a'").query(String.class).single())
                .isEqualTo(EXACT);
        assertThat(db.sql("""
                select count(distinct sync_id) from (select sync_id from prompt_entry union all
                    select sync_id from note) ids""").query(Long.class).single())
                .as("every chat and note gets an id of its own").isEqualTo(3);
        assertThat(db.sql("select count(*) from sync_setting").query(Long.class).single()).isZero();
        var sync = new SyncService(db, mock(RestartLoop.class)).status();
        assertThat(sync.enabled()).isFalse();
        assertThat(sync.hasToken()).isFalse();
        assertThat(sync.pending()).isZero();
    }

    private static void fill(JdbcClient db) {
        long ws = db.sql("insert into workspace(name, description, path) values ('garden', 'mine', 'C:/g') returning id")
                .query(Long.class).single();
        long nb = db.sql("insert into notebook(workspace_id, name) values (?, 'Beds') returning id").param(ws)
                .query(Long.class).single();
        long chat = db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, conversation_id,
                                         conversation_title, tags, content_hash, starred_at)
                values (?, ?, 'a', 'm', 'claude-code-mcp', 'c1', 'Beds', '{soil}', 'h1', now()) returning id""")
                .params(ws, EXACT).query(Long.class).single();
        db.sql("insert into prompt_entry(workspace_id, prompt, response, content_hash) values (?, 'p2', ?, 'h2')")
                .params(ws, EXACT).update();
        db.sql("insert into note(workspace_id, notebook_id, title, content, tags) values (?, ?, 'T', ?, '{soil}')")
                .params(ws, nb, EXACT).update();
        db.sql("""
                insert into highlight(prompt_id, field, quote, position, note) values (?, 'prompt', 'keep', 2, 'why')""")
                .param(chat).update();
        db.sql("insert into saved_search(name, q, tags) values ('soil', 'soil', '{soil}')").update();
        db.sql("""
                insert into prompt_template(name, command, body, description, tags, starred_at, use_count,
                                            last_used_at)
                values ('Plan', 'plan', ?, 'beds', '{Garden}', now(), 3, now())""").param(EXACT).update();
        db.sql("""
                insert into attachment(sha256, content_type, filename, size_bytes, data)
                values (repeat('a', 64), 'image/png', 'bed.png', 3, '\\x010203')""").update();
        db.sql("insert into claude_code_keeping(id, turned_off, sessions_kept) values (1, true, 7)").update();
        db.sql("insert into backup_copies(folder, keep_newest) values ('E:\\PromptBackup', 10)").update();
    }
}

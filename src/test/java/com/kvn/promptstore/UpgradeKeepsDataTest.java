package com.kvn.promptstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Updating PromptBackup keeps every conversation: a database written by 1.3.0 (schema V6, what that setup created and
 * what the setup keeps in %ProgramData%\PromptBackup) migrates to the newest schema with every workspace, notebook,
 * note, prompt and attachment unchanged, byte for byte. The new columns start empty (nothing starred) and the old rows
 * take part in what's new: imported chats become threads, and stars and related answers work on them.
 */
class UpgradeKeepsDataTest extends ApiTestSupport {

    /** The last schema version 1.3.0 shipped. */
    private static final String RELEASED_1_3 = "6";

    /** Every column a 1.3.0 database has, per table: what an update must not change. */
    private static final Map<String, String> OLD_COLUMNS = Map.of(
            "workspace", "select id, name, description, path, created_at from workspace",
            "notebook", "select id, workspace_id, name, created_at from notebook",
            "note", """
                    select id, workspace_id, notebook_id, title, content, tags, source, model, source_prompt_id,
                           source_prompt, created_at, updated_at, auto_tags, tagged_version from note""",
            "prompt_entry", """
                    select id, workspace_id, prompt, response, model, source, conversation_id, tags, content_hash,
                           created_at, updated_at, auto_tags, tagged_version from prompt_entry""",
            "attachment", "select sha256, content_type, filename, size_bytes, source_url, data, created_at from attachment");

    @Autowired
    PostgreSQLContainer postgres;

    private DataSource freshDatabase(String name) {
        jdbc.sql("DROP DATABASE IF EXISTS " + name).update();
        jdbc.sql("CREATE DATABASE " + name).update();
        String url = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
    }

    private static Map<String, String> fingerprints(JdbcClient db) {
        Map<String, String> out = new TreeMap<>();
        OLD_COLUMNS.forEach((table, select) -> out.put(table, db.sql("""
                select count(*) || ' rows, md5 ' || md5(coalesce(string_agg(t::text, '|' order by t::text), ''))
                from (%s) t""".formatted(select)).query(String.class).single()));
        return out;
    }

    @Test
    void aDatabaseWrittenBy13KeepsEveryRowByteForByteWhenUpdated() {
        DataSource ds = freshDatabase("upgrade13");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(RELEASED_1_3).load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        long ws = db.sql("insert into workspace(name, description, path) values ('prompt-store', 'mine', 'C:/code/ps') returning id")
                .query(Long.class).single();
        long nb = db.sql("insert into notebook(workspace_id, name) values (?, 'Kafka') returning id").param(ws)
                .query(Long.class).single();
        long first = db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, conversation_id, tags, content_hash,
                                         created_at, updated_at, auto_tags, tagged_version)
                values (?, 'How do I retry a Kafka consumer?', '  Use a retry topic.\r\n```java\r\nint x = 1;\r\n```\r\n  ',
                        'gpt-5.1', 'chatgpt-import', 'chat-42', '{kafka,retry}', 'h1', '2026-11-20T10:00:00Z',
                        '2026-11-20T10:00:00Z', '{retry}', 3) returning id""").param(ws).query(Long.class).single();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, conversation_id, content_hash,
                                         created_at, updated_at)
                values (?, 'And with a delay? naïve 🚀', 'Add a backoff.', 'gpt-5.1', 'chatgpt-import', 'chat-42', 'h2',
                        '2026-11-20T10:05:00Z', '2026-11-20T10:05:00Z')""").param(ws).update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, content_hash, created_at, updated_at)
                values (?, 'Kafka consumer retry with exponential backoff', 'Use @RetryableTopic.', 'claude-opus-5-5',
                        'claude-code-mcp', 'h3', '2026-11-21T09:00:00Z', '2026-11-21T09:00:00Z')""").param(ws).update();
        db.sql("""
                insert into note(workspace_id, notebook_id, title, content, tags, source, model, source_prompt_id,
                                 source_prompt)
                values (?, ?, 'Retry', 'kept\r\nverbatim  ', '{kafka}', 'manual', 'gpt-5.1', ?, 'How do I retry?')""")
                .params(ws, nb, first).update();
        db.sql("""
                insert into attachment(sha256, content_type, filename, size_bytes, data)
                values (repeat('a', 64), 'image/png', 'diagram.png', 3, '\\x010203')""").update();
        Map<String, String> before = fingerprints(db);

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(fingerprints(db)).isEqualTo(before);
        assertThat(db.sql("select count(*) from prompt_entry where starred_at is not null").query(Long.class).single())
                .isZero();
        // the old rows take part in what's new: starring, and the conversation index for threads
        assertThat(db.sql("update prompt_entry set starred_at = now() where id = ?").param(first).update()).isEqualTo(1);
        assertThat(db.sql("select count(*) from pg_indexes where indexname = 'ix_prompt_entry_conversation'")
                .query(Long.class).single()).isEqualTo(1);
        assertThat(db.sql("select count(*) from prompt_entry where workspace_id = ? and conversation_id = 'chat-42'")
                .param(ws).query(Long.class).single()).isEqualTo(2);
    }

    /** The last schema version before dead ends: highlights could be decisions and open questions only. */
    private static final String BEFORE_DEAD_ENDS = "26";

    @Test
    void marksMadeBeforeDeadEndsKeepTheirKindsWhenUpdated() {
        DataSource ds = freshDatabase("upgrade26");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_DEAD_ENDS).load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        long ws = db.sql("insert into workspace(name) values ('shop') returning id").query(Long.class).single();
        long chat = db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, content_hash)
                values (?, 'Which database?', 'Go with Postgres 17. Retry forever. Is a replica needed?', 'gpt-5.1',
                        'manual', 'h1') returning id""").param(ws).query(Long.class).single();
        for (Object[] mark : new Object[][] {{"Go with Postgres 17.", 0, "decision"}, {"Retry forever.", 21, null},
                {"Is a replica needed?", 36, "question"}}) {
            db.sql("""
                    insert into highlight(prompt_id, field, quote, position, note, kind)
                    values (?, 'response', ?, ?, ?, ?)""").params(chat, mark[0], mark[1], "kept", mark[2]).update();
        }
        String select = "select id, prompt_id, field, quote, prefix, suffix, position, note, kind, created_at, "
                + "updated_at from highlight order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).isEqualTo(before);
        // a mark made before can now be a dead end, and a word no version knows is still refused
        assertThat(db.sql("update highlight set kind = 'dead_end' where kind is null").update()).isEqualTo(1);
        assertThat(db.sql("select count(*) from highlight where kind = 'dead_end'").query(Long.class).single())
                .isEqualTo(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> db.sql("update highlight set kind = 'todo'").update())
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    /** The last schema version before the list of what AI tools read named the marks that went along with a read. */
    private static final String BEFORE_MARKS_GIVEN = "28";

    @Test
    void readsListedBeforeMarksWentAlongStayAsTheyWereWhenUpdated() {
        DataSource ds = freshDatabase("upgrade28");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_MARKS_GIVEN).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("""
                insert into ai_read(read_at, tool, client, user_agent, asked, found, chat_ids, note_ids)
                values ('2026-12-09T10:00:00Z', 'search_prompts', 'Claude Code', 'claude-cli/2.1.331',
                        '{"query": "kafka retry"}', 3, '{1,2}', '{}')""").update();
        String select = "select id, read_at, tool, client, user_agent, asked::text, found, chat_ids::text, "
                + "note_ids::text from ai_read order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).isEqualTo(before);
        assertThat(db.sql("select marks::text from ai_read").query(String.class).single()).isEqualTo("{}");
    }

    /** The last schema version before a mark could stop holding (a decision replaced, an open question answered). */
    private static final String BEFORE_NO_LONGER_HOLDS = "29";

    @Test
    void marksMadeBeforeAllStillHoldWhenUpdated() {
        DataSource ds = freshDatabase("upgrade29");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_NO_LONGER_HOLDS).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        long ws = db.sql("insert into workspace(name) values ('shop') returning id").query(Long.class).single();
        long chat = db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, model, source, content_hash)
                values (?, 'Which database?', 'Go with Postgres 17. Retry forever. Is a replica needed?', 'gpt-5.1',
                        'manual', 'h1') returning id""").param(ws).query(Long.class).single();
        for (Object[] mark : new Object[][] {{"Go with Postgres 17.", 0, "decision"},
                {"Retry forever.", 21, "dead_end"}, {"Is a replica needed?", 36, "question"}, {"Postgres", 8, null}}) {
            db.sql("""
                    insert into highlight(prompt_id, field, quote, position, note, kind)
                    values (?, 'response', ?, ?, ?, ?)""").params(chat, mark[0], mark[1], "kept", mark[2]).update();
        }
        String select = "select id, prompt_id, field, quote, prefix, suffix, position, note, kind, created_at, "
                + "updated_at from highlight order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).isEqualTo(before);
        assertThat(db.sql("select count(*) from highlight where outdated_at is not null").query(Long.class).single())
                .isZero(); // every mark made before still holds
        assertThat(db.sql("update highlight set outdated_at = now() where kind = 'decision'").update()).isEqualTo(1);
    }

    /** The last schema version before AI tools could suggest marks. */
    private static final String BEFORE_SUGGESTED_MARKS = "30";

    @Test
    void suggestionsWaitingBeforeStayAsTheyWereWhenUpdated() {
        DataSource ds = freshDatabase("upgrade30");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_SUGGESTED_MARKS).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("""
                insert into suggestion(action, chat_ids, workspace, title, reason, source)
                values ('move', '{3,4}', 'k8s', null, 'About Kubernetes', 'claude-code-mcp'),
                       ('rename', '{5}', null, 'CSV in Python', null, 'copilot-mcp'),
                       ('delete', '{6}', null, null, 'Tests', null)""").update();
        String select = "select id, action, chat_ids::text, workspace, title, reason, source, created_at "
                + "from suggestion order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).isEqualTo(before);
        assertThat(db.sql("select count(*) from suggestion where kind is null and field is null and quote is null "
                + "and note is null and mark_ids is null").query(Long.class).single()).isEqualTo(3);
        db.sql("insert into suggestion(action, chat_ids, kind, field, quote) values ('mark', '{7}', 'decision', "
                + "'response', 'Use Kafka')").update(); // the new actions are let in
        db.sql("insert into suggestion(action, chat_ids, mark_ids) values ('outdated', '{7}', '{9}')").update();
        assertThat(db.sql("select count(*) from suggestion").query(Long.class).single()).isEqualTo(5);
    }

    /** The last schema version before a workspace could have a colour. */
    private static final String BEFORE_WORKSPACE_COLORS = "31";

    @Test
    void workspacesMadeBeforeColoursStayAsTheyWereWhenUpdated() {
        DataSource ds = freshDatabase("upgrade31");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_WORKSPACE_COLORS).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("""
                insert into workspace(name, description, path, archived_at, ai_hidden_at)
                values ('shop-api', 'payments', 'C:\\code\\shop', null, null),
                       ('health', null, null, now(), now())""").update();
        String select = "select id, name, description, path, created_at, archived_at, ai_hidden_at "
                + "from workspace order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).isEqualTo(before);
        assertThat(db.sql("select count(*) from workspace where color is null").query(Long.class).single())
                .isEqualTo(2); // no workspace gets a colour by itself
        assertThat(db.sql("update workspace set color = 'blue' where name = 'shop-api'").update()).isEqualTo(1);
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> db.sql("update workspace set color = 'green'").update())
                .as("only the colours the page draws").isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    /** The last schema version before a notebook could keep an order for its notes. */
    private static final String BEFORE_NOTE_ORDER = "32";

    @Test
    void notebooksMadeBeforeNoteOrdersStayAsTheyWereWhenUpdated() {
        DataSource ds = freshDatabase("upgrade32");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_NOTE_ORDER).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('study')").update();
        db.sql("""
                insert into notebook(workspace_id, name)
                select id, 'Story' from workspace union all select id, 'Week 10' from workspace""").update();
        db.sql("""
                insert into note(workspace_id, notebook_id, title, content)
                select workspace_id, id, 'Chapter 10', 'the end' from notebook where name = 'Story'
                union all select workspace_id, id, 'chapter 2', 'the middle' from notebook where name = 'Story'""")
                .update();
        String select = "select id, workspace_id, name, created_at, updated_at from notebook order by id";
        String notes = "select id, workspace_id, notebook_id, title, content, tags, source, created_at, updated_at, "
                + "auto_tags, tagged_version from note order by id";
        String before = db.sql(select).query().listOfRows().toString();
        String notesBefore = db.sql(notes).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).isEqualTo(before);
        assertThat(db.sql(notes).query().listOfRows().toString()).as("no note changes").isEqualTo(notesBefore);
        assertThat(db.sql("select count(*) from notebook where note_order is null").query(Long.class).single())
                .isEqualTo(2); // every notebook keeps the usual order: the last edited first
        assertThat(db.sql("select title from note order by title_key").query(String.class).list())
                .as("the notes there already get their title's key").containsExactly("chapter 2", "Chapter 10");
        assertThat(db.sql("update notebook set note_order = 'title' where name = 'Story'").update()).isEqualTo(1);
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> db.sql("update notebook set note_order = 'random'").update())
                .as("only the orders the page offers").isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(db.sql("select pb_natural_key('Week 2') < pb_natural_key('Week 10')").query(Boolean.class).single())
                .as("numbers in names in number order").isTrue();
    }

    /** The last migration before a conversation could be hidden from AI tools. */
    private static final String BEFORE_CONVERSATIONS_HIDDEN = "33";

    @Test
    void chatsSavedBeforeConversationsCouldBeHiddenStayAsTheyWereAndInSightWhenUpdated() {
        DataSource ds = freshDatabase("upgrade33");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_CONVERSATIONS_HIDDEN)
                .load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('research')").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, conversation_id, content_hash)
                select id, 'Why is there inflation in my game?', 'Too much gold.', 'c-game', 'h1' from workspace
                union all
                select id, 'How does inflation change wages?', 'Real wages fall.', null, 'h2' from workspace""")
                .update();
        String select = "select id, workspace_id, prompt, response, model, source, conversation_id, tags, created_at, "
                + "updated_at, starred_at, conversation_title, chapter, remind_on, set_aside_at from prompt_entry "
                + "order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no chat changes").isEqualTo(before);
        assertThat(db.sql("select count(*) from prompt_entry where ai_hidden_at is null").query(Long.class).single())
                .as("every chat stays in sight of AI tools").isEqualTo(2);
    }

    /** The last migration before a conversation could be pinned for AI tools. */
    private static final String BEFORE_CONVERSATIONS_PINNED = "34";

    @Test
    void chatsSavedBeforeConversationsCouldBePinnedStayAsTheyWereAndUnpinnedWhenUpdated() {
        DataSource ds = freshDatabase("upgrade34");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_CONVERSATIONS_PINNED)
                .load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('research')").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, conversation_id, content_hash, ai_hidden_at)
                select id, 'How long should the cache keep an entry?', 'Ten minutes.', 'c-cache', 'h1', null
                from workspace
                union all
                select id, 'Why is there inflation in my game?', 'Too much gold.', 'c-game', 'h2', now()
                from workspace""").update();
        String select = "select id, workspace_id, prompt, response, model, source, conversation_id, tags, created_at, "
                + "updated_at, starred_at, conversation_title, chapter, remind_on, set_aside_at, ai_hidden_at "
                + "from prompt_entry order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no chat changes").isEqualTo(before);
        assertThat(db.sql("select count(*) from prompt_entry where ai_pinned_at is null").query(Long.class).single())
                .as("nothing is pinned for AI tools until the user pins it").isEqualTo(2);
    }

    /** The last migration before a note could be pinned for AI tools. */
    private static final String BEFORE_NOTES_PINNED = "35";

    @Test
    void notesWrittenBeforeNotesCouldBePinnedStayAsTheyWereAndUnpinnedWhenUpdated() {
        DataSource ds = freshDatabase("upgrade35");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_NOTES_PINNED).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('shop-api')").update();
        db.sql("insert into notebook(workspace_id, name) select id, 'Project' from workspace").update();
        db.sql("""
                insert into note(workspace_id, notebook_id, title, content)
                select workspace_id, id, 'Project brief', 'Java 21, PostgreSQL 17.' from notebook
                union all select workspace_id, id, 'Release checklist', 'Tag, build, deploy.' from notebook""")
                .update();
        String select = "select id, workspace_id, notebook_id, title, content, tags, source, model, created_at, "
                + "updated_at, auto_tags, tagged_version from note order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no note changes").isEqualTo(before);
        assertThat(db.sql("select count(*) from note where ai_pinned_at is null").query(Long.class).single())
                .as("no note is pinned for AI tools until the user pins it").isEqualTo(2);
    }

    /** The last migration before a question could be given a name. */
    private static final String BEFORE_QUESTION_NAMES = "36";

    @Test
    void chatsSavedBeforeQuestionsCouldBeNamedStayAsTheyWereAndUnnamedWhenUpdated() {
        DataSource ds = freshDatabase("upgrade36");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_QUESTION_NAMES).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('research')").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, conversation_id, content_hash, chapter)
                select id, 'Daily report, December 1', 'All green.', 'c-daily', 'h1', 'Reports'
                from workspace
                union all
                select id, 'Daily report, December 2', 'One alert.', 'c-daily', 'h2', null
                from workspace""").update();
        String select = "select id, workspace_id, prompt, response, model, source, conversation_id, tags, created_at, "
                + "updated_at, starred_at, conversation_title, chapter, remind_on, set_aside_at, ai_hidden_at, "
                + "ai_pinned_at from prompt_entry order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no chat changes").isEqualTo(before);
        assertThat(db.sql("select count(*) from prompt_entry where question_name is null").query(Long.class).single())
                .as("no question has a name until its user gives it one").isEqualTo(2);
    }

    /** The last migration before a conversation could be pinned to the top. */
    private static final String BEFORE_PINS_TO_TOP = "37";

    @Test
    void chatsSavedBeforeConversationsCouldBePinnedToTheTopStayAsTheyWereAndUnpinnedWhenUpdated() {
        DataSource ds = freshDatabase("upgrade37");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_PINS_TO_TOP).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('garden')").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, conversation_id, content_hash, ai_pinned_at,
                                         question_name)
                select id, 'Garden report, December 1', 'All green.', 'c-garden', 'h1', now(), 'Tomatoes cut back'
                from workspace
                union all
                select id, 'Garden report, December 2', 'Aphids.', 'c-garden', 'h2', now(), null
                from workspace""").update();
        String select = "select id, workspace_id, prompt, response, model, source, conversation_id, tags, created_at, "
                + "updated_at, starred_at, conversation_title, chapter, remind_on, set_aside_at, ai_hidden_at, "
                + "ai_pinned_at, question_name from prompt_entry order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no chat changes").isEqualTo(before);
        assertThat(db.sql("select count(*) from prompt_entry where pinned_at is null").query(Long.class).single())
                .as("pinned for AI tools is not pinned to the top: nothing is, until its user pins it").isEqualTo(2);
    }

    /** The last migration before the checklists of answers could be ticked off. */
    private static final String BEFORE_CHECKLISTS = "38";

    @Test
    void chatsSavedBeforeChecklistsCouldBeTickedStayAsTheyWereAndAreReadAfterTheUpdate() {
        DataSource ds = freshDatabase("upgrade38");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_CHECKLISTS).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('garden')").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, pinned_at)
                select id, 'Plan the beds', '- [ ] Buy seeds
                - [x] Dig the bed', 'h1', now()
                from workspace
                union all
                select id, 'What is mulch?', 'A layer on the soil.', 'h2', null
                from workspace""").update();
        String select = "select id, workspace_id, prompt, response, model, source, conversation_id, tags, created_at, "
                + "updated_at, starred_at, conversation_title, chapter, remind_on, set_aside_at, ai_hidden_at, "
                + "ai_pinned_at, question_name, pinned_at from prompt_entry order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no chat changes").isEqualTo(before);
        assertThat(db.sql("""
                select count(*) from prompt_entry
                where checklist_version = 0 and checklist_items = 0 and checklist_open = 0 and checklist_ticks is null""")
                .query(Long.class).single())
                .as("nothing ticked, and not read yet: the background job reads them after the update").isEqualTo(2);
    }

    /** The last migration before the pinned conversations could be put in an order of one's own. */
    private static final String BEFORE_PIN_ORDER = "39";

    @Test
    void conversationsPinnedBeforeThereWasAnOrderStayPinnedNewestPinFirst() {
        DataSource ds = freshDatabase("upgrade39");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_PIN_ORDER).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('garden')").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, conversation_id, content_hash, pinned_at)
                select id, 'Plan the beds', '- [ ] Buy seeds', 'c-beds', 'h1', timestamptz '2026-12-10 08:00+00'
                from workspace
                union all
                select id, 'Prune the roses', 'In March.', 'c-roses', 'h2', timestamptz '2026-12-10 09:00+00'
                from workspace
                union all
                select id, 'What is mulch?', 'A layer on the soil.', null, 'h3', null
                from workspace""").update();
        String select = "select id, workspace_id, prompt, response, model, source, conversation_id, tags, created_at, "
                + "updated_at, starred_at, conversation_title, chapter, remind_on, set_aside_at, ai_hidden_at, "
                + "ai_pinned_at, question_name, pinned_at, checklist_items, checklist_open, checklist_ticks, "
                + "checklist_version from prompt_entry order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no chat changes").isEqualTo(before);
        assertThat(db.sql("select count(*) from prompt_entry where pin_rank is null").query(Long.class).single())
                .as("no places yet: the pins follow the order they were made in, the newest first").isEqualTo(3);
    }

    /** The last migration before the workspaces could be put in an order of one's own. */
    private static final String BEFORE_WORKSPACE_ORDER = "40";

    @Test
    void workspacesFromBeforeThereWasAnOrderStayAsTheyWereListedByName() {
        DataSource ds = freshDatabase("upgrade40");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_WORKSPACE_ORDER).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("""
                insert into workspace(name, description, path, archived_at, color)
                values ('garden', 'Beds and roses', 'C:\\\\garden', null, 'blue'),
                       ('Kafka', null, null, timestamptz '2026-12-01 08:00+00', null),
                       ('course 10', null, null, null, null),
                       ('course 9', null, null, null, 'red')""").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select id, 'Plan the beds', 'Here is a plan.', 'h1' from workspace where name = 'garden'""").update();
        String select = "select id, name, description, path, created_at, archived_at, ai_hidden_at, color "
                + "from workspace order by id";
        String before = db.sql(select).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // what an update does

        assertThat(db.sql(select).query().listOfRows().toString()).as("no workspace changes").isEqualTo(before);
        assertThat(db.sql("select count(*) from workspace where list_rank is null").query(Long.class).single())
                .as("no order of one's own yet: still listed by name").isEqualTo(4);
        assertThat(db.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1);
    }

    /** The last migration before backups could also be copied to a second folder. */
    private static final String BEFORE_BACKUP_COPIES = "42";
    /** The migration that keeps the folder for the copies, a setting of this PC. */
    private static final String BACKUP_COPIES = "43";

    @Test
    void anUpdateAddsTheCopiesSettingEmptyAndKeepsItOnceChosen() {
        DataSource ds = freshDatabase("upgrade42");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BEFORE_BACKUP_COPIES).load()
                .migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('garden')").update();
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select id, 'Plan the beds', 'Here is a plan.', 'h1' from workspace""").update();
        db.sql("insert into claude_code_keeping(id, turned_off, sessions_kept) values (1, true, 7)").update();
        String chats = "select id, workspace_id, prompt, response, created_at from prompt_entry order by id";
        String keeping = "select turned_off, sessions_kept from claude_code_keeping";
        String chatsBefore = db.sql(chats).query().listOfRows().toString();
        String keepingBefore = db.sql(keeping).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(BACKUP_COPIES).load().migrate();

        assertThat(db.sql(chats).query().listOfRows().toString()).as("no chat changes").isEqualTo(chatsBefore);
        assertThat(db.sql(keeping).query().listOfRows().toString()).isEqualTo(keepingBefore);
        assertThat(db.sql("select count(*) from backup_copies").query(Long.class).single())
                .as("no folder for copies until its user chooses one").isZero();
        assertThat(db.sql("select count(*) from backup_copy_file").query(Long.class).single())
                .as("no copies made by this PC yet").isZero();

        db.sql("""
                insert into backup_copies(folder, keep_newest, copied_name, copied_as, copied_at)
                values ('E:\\PromptBackup', 10, 'promptbackup-20261219-023000.json.gz',
                        'promptbackup-20261219-023000.json.gz', now())""").update();
        db.sql("""
                insert into backup_copy_file(folder, name, size, sha256)
                values ('E:\\PromptBackup', 'promptbackup-20261219-023000.json.gz', 2048, repeat('ab', 32))""").update();
        String setting = "select folder, chosen_at, keep_newest, copied_name, copied_as, copied_at, problem, failures "
                + "from backup_copies";
        String made = "select folder, name, size, sha256, made_at, temporary from backup_copy_file";
        String settingBefore = db.sql(setting).query().listOfRows().toString();
        String madeBefore = db.sql(made).query().listOfRows().toString();

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate(); // every later update

        assertThat(db.sql(setting).query().listOfRows().toString()).as("the folder stays chosen")
                .isEqualTo(settingBefore);
        assertThat(db.sql(made).query().listOfRows().toString()).as("this PC's copies stay known as its own")
                .isEqualTo(madeBefore);
        assertThat(db.sql("select folder from backup_copies").query(String.class).single())
                .isEqualTo("E:\\PromptBackup");
        assertThatThrownBy(() -> db.sql("insert into backup_copies(id, folder) values (2, 'F:\\x')").update())
                .as("one folder per PC").isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
}

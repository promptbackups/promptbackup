package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.kvn.promptstore.Editions;
import com.kvn.promptstore.TestcontainersConfiguration;
import com.kvn.promptstore.support.RestartLoop;
import com.kvn.promptstore.cloud.AccountSchemas;
import com.kvn.promptstore.cloud.AccountStore;
import com.kvn.promptstore.cloud.Tenant;
import com.kvn.promptstore.cloud.TokenService;
import com.kvn.promptstore.web.BadRequestException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** A desktop database of its own syncing into a real cloud edition over HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "promptstore.cloud.invited=sync@b.test")
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
class SyncEndToEndTest {

    @LocalServerPort
    int port;
    @Autowired
    AccountStore accounts;
    @Autowired
    TokenService tokens;
    @Autowired
    PostgreSQLContainer postgres;
    @Autowired
    JdbcClient cloudDb;
    @Autowired
    AccountSchemas schemas;
    @Autowired
    SyncReceiver receiver;

    private final HttpClient http = HttpClient.newHttpClient();
    private JdbcClient desk;
    private SyncService sync;
    /** An AI tool's token: the tests read and write the cloud with it. */
    private String token;
    /** This computer's own. */
    private String computer;
    @Autowired
    com.kvn.promptstore.cloud.SessionService sessions;
    /** Each test has a cloud account of its own. */
    private String subject;

    @BeforeEach
    void desktop() throws Exception {
        sync = newDesktop();
        subject = "sub-" + UUID.randomUUID();
        long account = accounts.signedIn(subject, "sync@b.test").id();
        schemas.prepare(account);
        token = tokens.issue(account, "an AI tool");
        computer = tokens.issueForSync(account, "desktop");
    }

    /** A desktop with a database of its own; {@code desk} is its database from now on. */
    private SyncService newDesktop() throws Exception {
        String name = "desk_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); var s = c.createStatement()) {
            s.execute("create database " + name);
        }
        var ds = new DriverManagerDataSource(postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1"),
                postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(ds).locations(Editions.desktop()).load().migrate();
        desk = JdbcClient.create(ds);
        return new SyncService(desk, mock(RestartLoop.class));
    }

    /** Signs this computer in as the browser does, and confirms the upload when asked to. */
    private void signIn(SyncService computer, boolean confirm) {
        var account = accounts.signedIn(subject, "sync@b.test");
        computer.signedIn(url(), tokens.issueForSync(account.id(), "a computer"), "sync@b.test");
        if (confirm) {
            computer.confirm("sync@b.test");
        }
    }

    /** What was saved straight into the cloud, as it is stored: every column a later change would touch. */
    private List<String> savedInTheCloud(String start) {
        String schema = cloudSchema();
        return cloudDb.sql("select 'chat ' || id || ' ' || prompt || ' ' || response || ' ' || updated_at from " + schema
                + ".prompt_entry where prompt like :like union all select 'note ' || id || ' ' || content || ' ' "
                + "|| updated_at from " + schema + ".note where content like :like order by 1")
                .param("like", start + "%").query(String.class).list();
    }

    private long count(String from) {
        return cloudDb.sql("select count(*) from " + cloudSchema() + "." + from).query(Long.class).single();
    }

    private String cloud(String method, String path, String body) throws Exception {
        return cloud(token, method, path, body);
    }

    private String cloud(String bearer, String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url() + path))
                .header("Authorization", "Bearer " + bearer).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    /** Every note's text in the account, over MCP search. */
    private String cloudNotes() throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url() + "/mcp"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"search_notes\",\"arguments\":{\"query\":\"wombats\"}}}"));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    private String url() {
        return "http://127.0.0.1:" + port;
    }

    private long chat(String workspace, String prompt, String response) {
        desk.sql("insert into workspace(name) values (?) on conflict do nothing").param(workspace).update();
        return desk.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select id, ?, ?, encode(sha256(convert_to(? || ?, 'UTF8')), 'hex') from workspace where name = ?
                returning id""").params(prompt, response, prompt, response, workspace).query(Long.class).single();
    }

    private void note(String title, String content) {
        desk.sql("insert into workspace(name) values ('notes') on conflict do nothing").update();
        desk.sql("""
                insert into notebook(workspace_id, name) select id, 'General' from workspace where name = 'notes'
                on conflict do nothing""").update();
        desk.sql("""
                insert into note(workspace_id, notebook_id, title, content)
                select workspace_id, id, ?, ? from notebook limit 1""").params(title, content).update();
    }

    private void on() {
        sync.configure(true, url(), computer);
    }

    @Test
    void offByDefaultAndNothingLeaves() throws Exception {
        chat("p", "stays here quokka", "a");
        sync.syncNow();
        assertThat(sync.status().enabled()).isFalse();
        assertThat(cloud("GET", "/api/prompts?q=quokka", null)).doesNotContain("stays here");
    }

    @Test
    void newEditedAndDeletedChatsFollow() throws Exception {
        long id = chat("p", "first wombat question", "first answer");
        note("wombat note", "about wombats");
        on();
        sync.syncNow();
        assertThat(sync.status().lastError()).isNull();
        assertThat(sync.status().pending()).isZero();
        assertThat(cloud("GET", "/api/prompts?q=wombat", null)).contains("first answer");
        assertThat(cloudNotes()).contains("about wombats");

        desk.sql("update prompt_entry set response = 'better answer' where id = ?").param(id).update();
        desk.sql("update note set content = 'more about wombats'").update();
        assertThat(sync.status().pending()).isEqualTo(2);
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?q=wombat", null)).contains("better answer")
                .doesNotContain("first answer");
        assertThat(cloudNotes()).contains("more about wombats");

        desk.sql("delete from prompt_entry").update();
        desk.sql("delete from note").update();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?q=wombat", null)).doesNotContain("better answer");
        assertThat(cloudNotes()).doesNotContain("wombats");
        assertThat(cloud("GET", "/api/trash", null)).contains("wombat");
    }

    @Test
    void keysAreBlankedBeforeSendingAndKeptHere() throws Exception {
        String key = "AKIA" + "IOSFODNN7REALKEY";
        chat("p", "use echidna key " + key, "ok");
        on();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?q=echidna", null)).contains("echidna").doesNotContain(key);
        assertThat(desk.sql("select prompt from prompt_entry").query(String.class).single()).contains(key);
    }

    @Test
    void whatWasSavedInTheCloudIsNeverTouched() throws Exception {
        cloud("POST", "/api/prompts",
                "{\"workspace\":\"p\",\"prompt\":\"numbat both\",\"response\":\"same\"}");
        chat("p", "numbat both", "same");
        on();
        sync.syncNow();
        desk.sql("delete from prompt_entry").update();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?q=numbat", null)).contains("numbat both");
    }

    @Test
    void hiddenFromAiStaysHere() throws Exception {
        long id = chat("p", "secret bilby plan", "a");
        desk.sql("update prompt_entry set ai_hidden_at = now() where id = ?").param(id).update();
        on();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?q=bilby", null)).doesNotContain("secret bilby");
    }

    @Test
    void hidingASentChatFromAiRemovesItsCloudCopy() throws Exception {
        long id = chat("p", "quokka question", "a");
        on();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?q=quokka", null)).contains("quokka question");

        desk.sql("update prompt_entry set ai_hidden_at = now() where id = ?").param(id).update();
        sync.syncNow();

        assertThat(cloud("GET", "/api/prompts?q=quokka", null)).doesNotContain("quokka question");
        assertThat(cloud("GET", "/api/trash", null)).contains("quokka question");
    }

    @Test
    void notesOfAWorkspaceHiddenFromAiAreNotSentAndLeaveTheCloudWhenHiddenLater() throws Exception {
        note("wombat diary", "secret wombats");
        desk.sql("update workspace set ai_hidden_at = now()").update();
        on();
        sync.syncNow();
        assertThat(cloudNotes()).doesNotContain("secret wombats");

        desk.sql("update workspace set ai_hidden_at = null").update();
        sync.syncNow();
        assertThat(cloudNotes()).contains("secret wombats");

        desk.sql("update workspace set ai_hidden_at = now()").update();
        sync.syncNow();
        assertThat(cloudNotes()).doesNotContain("secret wombats");
    }

    @Test
    void removingTheCloudCopyDeletesWhatWasSentAndTurnsSyncOff() throws Exception {
        chat("p", "dingo question", "a");
        on();
        sync.syncNow();
        sync.removeCloudCopy();
        assertThat(cloud("GET", "/api/prompts?q=dingo", null)).doesNotContain("dingo question");
        assertThat(sync.status().enabled()).isFalse();
    }

    /**
     * A restore, or a second computer, knows nothing of what the first one sent. Removal takes all of it, and nothing
     * that was saved straight into the cloud: not even the same words.
     */
    @Test
    void removingTheCloudCopyTakesWhatAnyComputerSentAndNothingSavedThere() throws Exception {
        cloud("POST", "/api/prompts", "{\"workspace\":\"p\",\"prompt\":\"direct tenrec\",\"response\":\"a\"}");
        cloud("POST", "/api/notes", "{\"workspace\":\"p\",\"content\":\"direct tenrec note\"}");
        var direct = savedInTheCloud("direct");
        assertThat(direct).hasSize(2);
        chat("p", "direct tenrec", "a"); // saved in the cloud first: never sync's
        note("direct tenrec note", "direct tenrec note"); // a note is a second one, and sync's
        for (int i = 0; i < 130; i++) { // more than one batch of each side
            chat("p", "tenrec " + i, "a");
        }
        signIn(sync, true);
        sync.syncNow();
        assertThat(sync.status().lastError()).isNull();
        assertThat(count("prompt_entry where sync_made")).isEqualTo(130);
        assertThat(count("note where sync_made")).isEqualTo(1);

        SyncService second = newDesktop(); // nothing sent from here, and nothing confirmed
        signIn(second, false);
        second.removeCloudCopy();

        assertThat(count("prompt_entry where sync_made")).isZero();
        assertThat(count("note where sync_made")).isZero();
        assertThat(count("prompt_entry")).isEqualTo(1);
        assertThat(count("deleted_chat")).as("chats wait in Recently deleted").isEqualTo(130);
        assertThat(savedInTheCloud("direct")).isEqualTo(direct);
        assertThat(second.status().hasToken()).isFalse();
    }

    /** A computer with sync still on must not put back what was removed: it is signed out, and says so. */
    @Test
    void removingTheCloudCopySignsTheOtherComputersOut() throws Exception {
        var account = accounts.signedIn(subject, "sync@b.test");
        var someoneElse = accounts.signedIn("sub-" + UUID.randomUUID(), "sync@b.test");
        String theirs = tokens.issueForSync(someoneElse.id(), "their computer");
        chat("p", "pangolin from the first", "a");
        signIn(sync, true);
        sync.syncNow();
        SyncService first = sync;
        JdbcClient firstDesk = desk;

        SyncService second = newDesktop();
        signIn(second, false);
        second.removeCloudCopy();
        desk = firstDesk;
        chat("p", "pangolin written later", "a");
        first.syncNow();

        assertThat(first.status().enabled()).isFalse();
        assertThat(first.status().hasToken()).isFalse();
        assertThat(first.status().lastError()).contains("signed out of your cloud account")
                .doesNotContain("both copies stay");
        assertThat(cloud("GET", "/api/prompts?size=100", null)).as("an AI tool's token still works")
                .contains("\"totalElements\":0,");
        assertThat(tokens.verify(theirs, true)).as("another account's computer").isPresent();
        assertThat(account.id()).isNotEqualTo(someoneElse.id());
    }

    /** The cloud blanks keys on save, perhaps more than an older desktop did: what matches only then is not sync's. */
    @Test
    void aChatThatMatchesOneSavedThereOnlyOnceBlankedIsNotClaimed() throws Exception {
        String key = "AKIA" + "IOSFODNN7REALKEY";
        cloud("POST", "/api/prompts",
                "{\"workspace\":\"p\",\"prompt\":\"direct aardvark " + key + "\",\"response\":\"a\"}");
        var account = accounts.signedIn(subject, "sync@b.test");
        var sent = item("direct aardvark " + key);
        var direct = savedInTheCloud("direct");

        assertThat(Tenant.call(cloudSchema(), () -> receiver.receive(List.of(sent), account)).done())
                .containsExactly(sent.id());
        Tenant.call(cloudSchema(), () -> receiver.delete(List.of(sent.id()), account));
        Tenant.call(cloudSchema(), () -> receiver.removeMade(account, null));

        assertThat(savedInTheCloud("direct")).isEqualTo(direct);
    }

    /** A chat of one's own, restored onto the copy sync made of the same words meanwhile, is still one's own. */
    @Test
    void aChatSavedThereAndRestoredOntoSyncsCopyIsNotRemoved() throws Exception {
        cloud("POST", "/api/prompts", "{\"workspace\":\"p\",\"prompt\":\"direct dunnart\",\"response\":\"a\"}");
        long direct = cloudDb.sql("select id from " + cloudSchema() + ".prompt_entry").query(Long.class).single();
        cloud("DELETE", "/api/prompts/" + direct, null);
        chat("p", "direct dunnart", "a");
        on();
        sync.syncNow();
        assertThat(cloud("POST", "/api/trash/restore", "{\"ids\":[" + direct + "]}")).contains("\"merged\":true");

        sync.removeCloudCopy();

        assertThat(cloud("GET", "/api/prompts?size=100", null)).contains("direct dunnart");
    }

    /** Once it is the person's own again, this computer's edit and delete go into its copy, not into that one. */
    @Test
    void aChatSavedThereAndRestoredOntoSyncsCopyNoLongerFollowsThisComputer() throws Exception {
        cloud("POST", "/api/prompts",
                "{\"workspace\":\"p\",\"prompt\":\"direct numbat\",\"response\":\"by hand\"}");
        long direct = cloudDb.sql("select id from " + cloudSchema() + ".prompt_entry").query(Long.class).single();
        cloud("DELETE", "/api/prompts/" + direct, null);
        long here = chat("p", "direct numbat", "by hand");
        on();
        sync.syncNow();
        assertThat(cloud("POST", "/api/trash/restore", "{\"ids\":[" + direct + "]}")).contains("\"merged\":true");
        var kept = savedInTheCloud("direct");

        desk.sql("update prompt_entry set response = 'edited on the PC' where id = ?").param(here).update();
        sync.syncNow();
        assertThat(savedInTheCloud("direct")).as("the edit is a copy of its own").hasSize(2).containsAll(kept);
        desk.sql("delete from prompt_entry").update();
        sync.syncNow();

        assertThat(sync.status().lastError()).isNull();
        assertThat(savedInTheCloud("direct")).isEqualTo(kept);
    }

    /** Saving the same words in the cloud afterwards makes them the person's own there too. */
    @Test
    void theSameWordsSavedThereAfterSyncSentThemAreKept() throws Exception {
        chat("p", "direct bilby", "a");
        chat("p", "direct bandicoot", "a");
        on();
        sync.syncNow();
        for (String words : List.of("direct bilby", "direct bandicoot")) {
            assertThat(cloud("POST", "/api/prompts",
                    "{\"workspace\":\"p\",\"prompt\":\"" + words + "\",\"response\":\"a\"}"))
                    .contains("\"duplicate\":true");
        }
        var kept = savedInTheCloud("direct");

        desk.sql("delete from prompt_entry where prompt = 'direct bilby'").update();
        sync.syncNow();
        assertThat(savedInTheCloud("direct")).isEqualTo(kept);
        sync.removeCloudCopy();

        assertThat(savedInTheCloud("direct")).hasSize(2).isEqualTo(kept);
    }

    /** Two chats an older desktop sends unblanked can be one once the cloud blanks them: that one is still sync's. */
    @Test
    void syncFindingItsOwnCopyAgainLeavesItSyncs() {
        var account = accounts.signedIn(subject, "sync@b.test");
        var first = item("quokka key " + "AKIA" + "IOSFODNN7REALKEY");
        var second = item("quokka key " + "AKIA" + "IOSFODNN7OTHERKY");

        Tenant.call(cloudSchema(), () -> receiver.receive(List.of(first, second), account));

        assertThat(count("prompt_entry")).isEqualTo(1);
        assertThat(count("prompt_entry where sync_made")).isEqualTo(1);
    }

    /**
     * A better detector blanks what an older one let through: what it blanks differently goes again. Nothing else does,
     * so what was deleted in the cloud does not come back.
     */
    @Test
    void aNewDetectorSendsAgainOnlyWhatItBlanksDifferently() throws Exception {
        String key = "AKIA" + "IOSFODNN7REALKEY";
        long keyed = chat("p", "numbat key " + key, "a");
        chat("p", "possum question", "a");
        note("possum note", "about possums");
        on();
        sync.syncNow();
        // as an older detector would have left it: sent with the key still in it
        cloudDb.sql("update " + cloudSchema() + ".prompt_entry set prompt = ? where prompt like 'numbat%'")
                .param("numbat key " + key).update();
        desk.sql("update sync_sent set sent_hash = 'as the older one sent it' "
                + "where sync_id = (select sync_id from prompt_entry where id = ?)").param(keyed).update();
        long possum = cloudDb.sql("select id from " + cloudSchema() + ".prompt_entry where prompt like 'possum%'")
                .query(Long.class).single();
        cloud("DELETE", "/api/prompts/" + possum, null);
        cloudDb.sql("delete from " + cloudSchema() + ".note").update();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?size=100", null)).as("nothing has changed yet").contains(key);

        sync.detector++;
        assertThat(sync.status().pending()).isPositive();
        sync.syncNow();

        assertThat(sync.status().lastError()).isNull();
        assertThat(sync.status().pending()).isZero();
        assertThat(cloud("GET", "/api/prompts?size=100", null)).contains("numbat key").doesNotContain(key)
                .contains("\"totalElements\":1,");
        assertThat(count("note")).isZero();
    }

    /** Removing signs computers out and empties a lot at once: not something an AI tool's token may ask for. */
    @Test
    void anAiToolsTokenCannotRemoveTheCloudCopy() throws Exception {
        chat("p", "possum question", "a");
        on();
        sync.syncNow();
        var account = accounts.signedIn(subject, "sync@b.test");
        String other = tokens.issueForSync(account.id(), "another computer");

        for (String path : List.of("/api/sync/remove-made", "/api/sync/remove-names")) {
            assertThat(post(path, "Authorization", "Bearer " + token)).as(path).isEqualTo(401);
        }
        assertThat(count("prompt_entry")).isEqualTo(1);
        assertThat(tokens.verify(other, true)).isPresent();

        // the person, signed in to the cloud in a browser, may
        assertThat(post("/api/sync/remove-made", "Cookie", "__session=" + sessions.start(account.id())))
                .isEqualTo(200);
        assertThat(count("prompt_entry")).isZero();
    }

    private int post(String path, String header, String value) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url() + path))
                .header(header, value).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("[]"));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    /**
     * Hidden, shown and edited again, then the old copies restored in the cloud: the one whose sync id a newer copy holds
     * comes back with a new one, and one restore of several does not fail for all.
     */
    @Test
    void anOldCopyRestoredInTheCloudComesBackBesideTheNewerOne() throws Exception {
        long edited = chat("p", "quoll question", "old answer");
        chat("p", "bandicoot question", "a");
        on();
        sync.syncNow();
        desk.sql("update prompt_entry set ai_hidden_at = now()").update();
        sync.syncNow();
        desk.sql("update prompt_entry set ai_hidden_at = null").update();
        sync.syncNow();
        desk.sql("update prompt_entry set response = 'new answer' where id = ?").param(edited).update();
        sync.syncNow();
        List<Long> binned = cloudDb.sql("select id from " + cloudSchema() + ".deleted_chat order by id")
                .query(Long.class).list();
        assertThat(binned).hasSize(2);

        var restored = cloud("POST", "/api/trash/restore", "{\"ids\":" + binned + "}");

        assertThat(restored).contains("\"missing\":[]", "\"merged\":false", "\"merged\":true");
        assertThat(cloud("GET", "/api/prompts?size=100", null))
                .contains("\"totalElements\":3,", "old answer", "new answer");

        // the newer one still follows this computer, and both are still sync's to remove
        desk.sql("update prompt_entry set response = 'newest answer' where id = ?").param(edited).update();
        sync.syncNow();
        assertThat(sync.status().lastError()).isNull();
        assertThat(cloud("GET", "/api/prompts?size=100", null))
                .contains("\"totalElements\":3,", "old answer", "newest answer");
        sync.removeCloudCopy();
        assertThat(count("prompt_entry")).isZero();
    }

    /** A note in the named workspace and notebook of the desktop. */
    private void noteIn(String workspace, String notebook, String title, String content) {
        desk.sql("insert into workspace(name) values (?) on conflict do nothing").param(workspace).update();
        desk.sql("""
                insert into notebook(workspace_id, name) select id, ? from workspace where name = ?
                on conflict do nothing""").params(notebook, workspace).update();
        desk.sql("""
                insert into note(workspace_id, notebook_id, title, content)
                select b.workspace_id, b.id, ?, ? from notebook b join workspace w on w.id = b.workspace_id
                where w.name = ? and b.name = ?""").params(title, content, workspace, notebook).update();
    }

    private String cloudSchema() {
        return AccountSchemas.name(accounts.signedIn(subject, "sync@b.test").id());
    }

    /** The account's workspace and notebook names that start like this. */
    private List<String> cloudNames(String start) {
        String schema = cloudSchema();
        return cloudDb.sql("select name from " + schema + ".workspace where name like :like union all "
                + "select name from " + schema + ".notebook where name like :like")
                .param("like", start + "%").query(String.class).list();
    }

    /** Not even the old name of a workspace renamed here stays behind. */
    @Test
    void removingTheCloudCopyTakesTheNamesSyncMade() throws Exception {
        chat("ibex-before", "ibex question", "a");
        noteIn("ibex-notes", "ibex-book", "ibex note", "about ibexes");
        on();
        sync.syncNow();
        desk.sql("update workspace set name = 'ibex-after' where name = 'ibex-before'").update();
        sync.syncNow();
        assertThat(cloudNames("ibex")).containsExactlyInAnyOrder("ibex-before", "ibex-after", "ibex-notes",
                "ibex-book");

        sync.removeCloudCopy();

        assertThat(cloudNames("ibex")).isEmpty();
    }

    @Test
    void removingTheCloudCopyLeavesWhatWasMadeOrChangedInTheCloud() throws Exception {
        String schema = cloudSchema();
        cloud("POST", "/api/workspaces", "{\"name\":\"oryx-own\"}");
        cloud("POST", "/api/workspaces", "{\"name\":\"oryx-shared\"}");
        chat("oryx-shared", "oryx one", "a");
        noteIn("oryx-shared", "oryx-book", "oryx note", "about oryxes");
        for (String name : List.of("oryx-kept", "oryx-renamed", "oryx-described", "oryx-coloured", "oryx-hidden",
                "oryx-archived", "oryx-searched")) {
            chat(name, name + " question", "a");
        }
        noteIn("oryx-ordered", "oryx-sorted", "oryx other note", "about more oryxes");
        on();
        sync.syncNow();
        cloud("POST", "/api/prompts", "{\"workspace\":\"oryx-kept\",\"prompt\":\"saved there\",\"response\":\"a\"}");
        for (String change : List.of("name = 'oryx-mine' where name = 'oryx-renamed'",
                "description = 'my words' where name = 'oryx-described'",
                "color = 'blue' where name = 'oryx-coloured'", "ai_hidden_at = now() where name = 'oryx-hidden'",
                "archived_at = now() where name = 'oryx-archived'")) {
            cloudDb.sql("update " + schema + ".workspace set " + change).update();
        }
        cloudDb.sql("update " + schema + ".notebook set note_order = 'title' where name = 'oryx-sorted'").update();
        cloudDb.sql("insert into " + schema + ".saved_search(name, workspace_id) select 'oryx search', id from "
                + schema + ".workspace where name = 'oryx-searched'").update();

        sync.removeCloudCopy();

        // the notebook sync made in the person's own workspace goes; the workspace stays
        assertThat(cloudNames("oryx")).containsExactlyInAnyOrder("oryx-own", "oryx-shared", "oryx-kept", "oryx-mine",
                "oryx-described", "oryx-coloured", "oryx-hidden", "oryx-archived", "oryx-searched", "oryx-ordered",
                "oryx-sorted");
        assertThat(cloud("GET", "/api/prompts?size=100", null)).contains("saved there").doesNotContain("oryx one");
    }

    /** A chat the cloud is saving into an emptied workspace at that moment is not deleted along with it. */
    @Test
    void aSaveUnderWayKeepsTheWorkspaceItGoesInto() throws Exception {
        String schema = cloudSchema();
        chat("eland", "eland question", "a");
        on();
        sync.syncNow();
        desk.sql("delete from prompt_entry").update();
        sync.syncNow();
        try (var saving = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); var statement = saving.createStatement()) {
            saving.setAutoCommit(false);
            statement.execute("insert into " + schema + ".prompt_entry(workspace_id, prompt, response, content_hash) "
                    + "select id, 'saved meanwhile', 'a', 'eland' from " + schema + ".workspace where name = 'eland'");
            var removing = CompletableFuture.supplyAsync(() -> {
                try {
                    return cloud(computer, "POST", "/api/sync/remove-names", "[]");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            long until = System.currentTimeMillis() + 10_000;
            while (cloudDb.sql("select count(*) from pg_stat_activity where wait_event_type = 'Lock'")
                    .query(Long.class).single() == 0 && System.currentTimeMillis() < until) {
                Thread.sleep(10);
            }
            saving.commit();
            assertThat(removing.get(20, TimeUnit.SECONDS)).contains("done");
        }

        assertThat(cloud("GET", "/api/prompts?size=100", null)).contains("saved meanwhile");
        assertThat(cloudNames("eland")).containsExactly("eland");
    }

    /** Half removed, and sync off: the next run must not upload again what was taken away. */
    @Test
    void removingTheCloudCopySaysSoWhenSomethingCouldNotBeRemoved() throws Exception {
        String schema = cloudSchema();
        chat("p", "addax question", "a");
        chat("p", "stuck question", "a");
        on();
        sync.syncNow();
        cloudDb.sql("create or replace function public.pb_test_fail() returns trigger language plpgsql "
                + "as $$ begin raise exception 'test failure'; end $$").update();
        cloudDb.sql("create trigger pb_test_fail before delete on " + schema + ".prompt_entry "
                + "for each row when (old.prompt = 'stuck question') execute function public.pb_test_fail()").update();
        try {
            assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("Sync is now off");
            assertThat(sync.status().enabled()).isFalse();
            assertThat(sync.status().hasToken()).as("kept, to try again").isTrue();
            assertThat(sync.status().lastError()).contains("Sync is now off");

            sync.onTheClock();
            sync.syncNow();

            assertThat(cloud("GET", "/api/prompts?size=100", null)).contains("stuck question")
                    .doesNotContain("addax question");
        } finally {
            cloudDb.sql("drop trigger pb_test_fail on " + schema + ".prompt_entry").update();
        }

        sync.removeCloudCopy();

        assertThat(cloud("GET", "/api/prompts?size=100", null)).doesNotContain("stuck question", "addax question");
        assertThat(sync.status().hasToken()).isFalse();
    }

    @Test
    void aWrongTokenIsReportedAndNothingIsLost() {
        chat("p", "koala question", "a");
        sync.configure(true, url(), "pbk_wrong");
        sync.syncNow();
        assertThat(sync.status().lastError()).containsIgnoringCase("token");
        assertThat(sync.status().pending()).isEqualTo(1);
    }

    /**
     * Turns sync on through a server that stands between the desktop and the cloud and loses the answer to the first
     * upload: the cloud saves what was sent, and the desktop never hears of it. {@code lose} turns false once that has
     * happened.
     */
    private HttpServer onLosingTheFirstAnswer(AtomicBoolean lose) throws IOException {
        HttpServer between = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        between.createContext("/", exchange -> {
            var forward = HttpRequest.newBuilder(URI.create(url() + exchange.getRequestURI()))
                    .header("Authorization", exchange.getRequestHeaders().getFirst("Authorization"))
                    .header("Content-Type", "application/json")
                    .method(exchange.getRequestMethod(),
                            HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes()));
            HttpResponse<byte[]> answer;
            try {
                answer = http.send(forward.build(), HttpResponse.BodyHandlers.ofByteArray());
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            if (!exchange.getRequestURI().getPath().equals("/api/sync") || !lose.getAndSet(false)) {
                exchange.sendResponseHeaders(answer.statusCode(), answer.body().length);
                exchange.getResponseBody().write(answer.body());
            }
            exchange.close(); // without an answer when it is the one to lose
        });
        between.start();
        sync.configure(true, "http://127.0.0.1:" + between.getAddress().getPort(), computer);
        return between;
    }

    /** The connection drops after the cloud saved what was sent: the next run sends it again, and nothing doubles. */
    @Test
    void anAnswerLostOnTheWayIsSentAgainWithoutDuplicates() throws Exception {
        chat("p", "tapir question", "a");
        note("tapir note", "about tapirs");
        var lose = new AtomicBoolean(true);
        HttpServer between = onLosingTheFirstAnswer(lose);
        try {
            sync.syncNow();
            assertThat(lose).as("the answer was lost").isFalse();
            assertThat(cloud("GET", "/api/prompts?q=tapir", null)).as("after the cloud saved it")
                    .contains("tapir question");
            assertThat(sync.status().pending()).as("not known to have arrived").isEqualTo(2);
            assertThat(sync.status().lastError()).isNotNull();

            sync.syncNow();
            assertThat(sync.status().lastError()).isNull();
            assertThat(sync.status().pending()).isZero();
            assertThat(cloud("GET", "/api/prompts?q=tapir", null)).containsOnlyOnce("tapir question");
            assertThat(cloud("GET", "/api/notes/search?q=tapirs", null)).containsOnlyOnce("tapir note");
        } finally {
            between.stop(0);
        }
    }

    /**
     * The answer is lost after the cloud saved what was sent, and before the next run the chat is deleted here (or
     * hidden from AI tools): it must still leave the cloud.
     */
    @Test
    void aChatDeletedOrHiddenAfterALostAnswerStillLeavesTheCloud() throws Exception {
        long deleted = chat("p", "serval question", "a");
        long hidden = chat("p", "caracal question", "a");
        var lose = new AtomicBoolean(true);
        HttpServer between = onLosingTheFirstAnswer(lose);
        try {
            sync.syncNow();
            assertThat(cloud("GET", "/api/prompts?size=100", null)).contains("serval question", "caracal question");

            desk.sql("delete from prompt_entry where id = ?").param(deleted).update();
            desk.sql("update prompt_entry set ai_hidden_at = now() where id = ?").param(hidden).update();
            sync.syncNow();

            assertThat(sync.status().pending()).isZero();
            assertThat(cloud("GET", "/api/prompts?size=100", null))
                    .doesNotContain("serval question", "caracal question");
        } finally {
            between.stop(0);
        }
    }

    @Test
    void aNoteDeletedAfterALostAnswerStillLeavesTheCloud() throws Exception {
        note("margay note", "wombats and margays");
        var lose = new AtomicBoolean(true);
        HttpServer between = onLosingTheFirstAnswer(lose);
        try {
            sync.syncNow();
            assertThat(cloudNotes()).contains("wombats and margays");

            desk.sql("delete from note").update();
            sync.syncNow();

            assertThat(sync.status().pending()).isZero();
            assertThat(cloudNotes()).doesNotContain("margays");
        } finally {
            between.stop(0);
        }
    }

    /** "Remove the cloud copy" right after the lost answer, before anything was sent again. */
    @Test
    void removingTheCloudCopyAlsoTakesWhatWasSavedWhenTheAnswerWasLost() throws Exception {
        chat("p", "ocelot question", "a");
        note("ocelot note", "wombats and ocelots");
        var lose = new AtomicBoolean(true);
        HttpServer between = onLosingTheFirstAnswer(lose);
        try {
            sync.syncNow();
            assertThat(cloud("GET", "/api/prompts?size=100", null)).contains("ocelot question");
            assertThat(cloudNotes()).contains("wombats and ocelots");

            sync.removeCloudCopy();

            assertThat(cloud("GET", "/api/prompts?size=100", null)).doesNotContain("ocelot question");
            assertThat(cloudNotes()).doesNotContain("ocelots");
        } finally {
            between.stop(0);
        }
    }

    /** The cloud names a chat's whole conversation when one is saved with a name: sync must not do that. */
    @Test
    void aCloudChatWithoutANameKeepsNoneWhenTheDesktopsConversationArrives() throws Exception {
        String schema = cloudSchema();
        cloud("POST", "/api/prompts",
                "{\"workspace\":\"p\",\"prompt\":\"saved in the cloud\",\"response\":\"a\",\"conversationId\":\"c9\"}");
        long id = chat("p", "saved on the desktop", "a");
        desk.sql("update prompt_entry set conversation_id = 'c9', conversation_title = 'Desktop name' where id = ?")
                .param(id).update();
        on();

        sync.syncNow();

        assertThat(cloudDb.sql("select prompt || ': ' || coalesce(conversation_title, '-') from " + schema
                + ".prompt_entry order by prompt").query(String.class).list())
                .containsExactly("saved in the cloud: -", "saved on the desktop: Desktop name");
    }

    /** The cloud fails between saving an item and marking it as synced: nothing of it may stay, or the next run doubles it. */
    @Test
    void anItemTheCloudFailsOnHalfWayLeavesNothingBehind() throws Exception {
        String schema = cloudSchema();
        chat("p", "okapi question", "a");
        note("okapi note", "about okapis");
        on();
        cloudDb.sql("create or replace function public.pb_test_fail() returns trigger language plpgsql "
                + "as $$ begin raise exception 'test failure'; end $$").update();
        for (String table : List.of("prompt_entry", "note")) {
            cloudDb.sql("create trigger pb_test_fail before update of sync_id on " + schema + "." + table
                    + " for each row execute function public.pb_test_fail()").update();
        }
        try {
            sync.syncNow();
        } finally {
            for (String table : List.of("prompt_entry", "note")) {
                cloudDb.sql("drop trigger pb_test_fail on " + schema + "." + table).update();
            }
        }
        assertThat(sync.status().pending()).isEqualTo(2);
        assertThat(cloud("GET", "/api/prompts?q=okapi", null)).doesNotContain("okapi question");
        assertThat(cloud("GET", "/api/notes/search?q=okapis", null)).doesNotContain("okapi note");

        sync.syncNow();
        assertThat(sync.status().pending()).isZero();
        assertThat(cloud("GET", "/api/prompts?q=okapi", null)).containsOnlyOnce("okapi question");
        assertThat(cloud("GET", "/api/notes/search?q=okapis", null)).containsOnlyOnce("okapi note");
    }

    /**
     * A backup carries neither the sync ids nor what was sent, so the computer it is restored on is new to the cloud.
     * What the release notes and features.md say happens then.
     */
    @Test
    void afterARestoreOnAnotherComputerNotesAndLaterEditsAreAddedAgain() throws Exception {
        long edited = chat("p", "gecko question", "first");
        long deleted = chat("p", "iguana question", "kept");
        note("gecko note", "about geckos");
        on();
        sync.syncNow();

        desk.sql("update prompt_entry set sync_id = gen_random_uuid()").update();
        desk.sql("update note set sync_id = gen_random_uuid()").update();
        desk.sql("delete from sync_sent").update();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?size=100", null)).as("chats that are there already are not added")
                .contains("\"totalElements\":2,");
        assertThat(cloud("GET", "/api/notes/search?q=geckos", null)).as("a note is added again")
                .contains("\"total\":2,");

        desk.sql("update prompt_entry set response = 'second' where id = ?").param(edited).update();
        desk.sql("delete from prompt_entry where id = ?").param(deleted).update();
        sync.syncNow();
        assertThat(cloud("GET", "/api/prompts?size=100", null))
                .as("the edited chat is there twice, the one deleted here is still there")
                .contains("\"totalElements\":3,", "\"first\"", "\"second\"", "iguana question");
    }

    /** The connection's search path is all that keeps accounts apart, so sync checks it before it writes. */
    @Test
    void nothingIsWrittenOrDeletedThroughAConnectionInAnotherAccountsSchema() {
        var mine = accounts.signedIn(subject, "sync@b.test");
        var other = accounts.signedIn("sub-other", "other@b.test");
        String theirs = AccountSchemas.name(other.id());
        schemas.create(other.id());
        var saved = item("their own emu");
        assertThat(Tenant.call(theirs, () -> receiver.receive(List.of(saved), other)).done()).hasSize(1);

        var wrote = Tenant.call(theirs, () -> receiver.receive(List.of(item("a misplaced emu")), mine));
        var deleted = Tenant.call(theirs, () -> receiver.delete(List.of(saved.id()), mine));
        assertThatThrownBy(() -> Tenant.call(theirs, () -> receiver.removeNames(mine)))
                .isInstanceOf(IllegalStateException.class);
        var removed = Tenant.call(theirs, () -> receiver.removeMade(mine, null));
        assertThat(removed.done()).isEmpty();
        assertThat(removed.failed()).hasSize(1);

        assertThat(wrote.done()).isEmpty();
        assertThat(wrote.failed()).hasSize(1);
        assertThat(deleted.done()).isEmpty();
        assertThat(cloudDb.sql("select prompt from " + theirs + ".prompt_entry").query(String.class).list())
                .containsExactly("their own emu");
    }

    private static SyncItem item(String prompt) {
        return new SyncItem("chat", UUID.randomUUID(), "p", null, null, prompt, "a", null, null, null, null, null,
                List.of(), java.time.Instant.now());
    }

    @Test
    void theSavedTokenNeverGoesToAnotherAddress() {
        on();
        assertThatThrownBy(() -> sync.configure(true, "https://elsewhere.test", ""))
                .isInstanceOf(BadRequestException.class);
        assertThat(sync.status().url()).isEqualTo(url());
    }

    @Test
    void onlyHttpsAddressesExceptThisComputer() {
        assertThatThrownBy(() -> sync.configure(true, "http://example.com", "pbk_x"))
                .isInstanceOf(BadRequestException.class);
    }
}

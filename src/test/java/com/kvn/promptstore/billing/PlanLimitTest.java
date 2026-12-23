package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.kvn.promptstore.Editions;
import com.kvn.promptstore.support.RestartLoop;
import com.kvn.promptstore.sync.SyncService;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** PBACKUP-39: the free plan's chats. Only new saves pause; nothing is deleted or locked. */
class PlanLimitTest extends CloudBillingSupport {

    @Autowired
    PostgreSQLContainer postgres;

    private void makePro(Person who) {
        jdbc.sql("""
                insert into cloud.subscription(id, account_id, status, paid_count, paid_until)
                values (?, ?, 'active', 1, now() + interval '20 days')""")
                .params("sub_given_" + who.id(), who.id()).update();
    }

    @Test
    void theAccountPageShowsPlanAndUsage() {
        Person me = person();
        save(me, "one");

        assertThat(this.<String>account(me, "$.plan")).isEqualTo("free");
        assertThat(this.<Integer>account(me, "$.chats")).isEqualTo(1);
        assertThat(this.<Integer>account(me, "$.chatLimit")).isEqualTo(3);
        assertThat(this.<Integer>account(me, "$.warnAt")).isEqualTo(3);
    }

    @Test
    void theNextNewChatIsRefusedEveryWayItArrives() {
        Person me = person();
        fill(me);

        var refused = save(me, "one too many");
        assertThat(refused.statusCode()).isEqualTo(402);
        assertThat(refused.body()).contains("3 chats").contains("wasn't saved").contains("/profile.html")
                .contains("chat_limit");
        var tool = api(me, "POST", "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"backup_prompt\",\"arguments\":{\"workspace\":\"w\",\"prompt\":\"by tool\","
                + "\"response\":\"a\"}}}");
        assertThat(tool.body()).contains("\"isError\":true").contains("wasn't saved");
        var bulk = api(me, "POST", "/api/prompts/bulk",
                "{\"items\":[{\"workspace\":\"new\",\"prompt\":\"bulk\",\"response\":\"a\"}]}");
        assertThat(bulk.statusCode()).isEqualTo(402);
        assertThat(api(me, "GET", "/api/prompts", null).body()).contains("\"totalElements\":3")
                .doesNotContain("too many");
        assertThat(api(me, "GET", "/api/workspaces", null).body()).doesNotContain("\"new\"");
    }

    @Test
    void atTheLimitEverythingElseStillWorks() {
        Person me = person();
        fill(me);
        var listed = api(me, "GET", "/api/prompts?q=question", null);
        Number id = json(listed, "$.content[0].id");

        assertThat(save(me, "question 1").statusCode()).as("the same chat again").isEqualTo(200);
        assertThat(api(me, "GET", "/api/prompts/" + id, null).statusCode()).isEqualTo(200);
        assertThat(api(me, "PUT", "/api/prompts/" + id, "{\"response\":\"edited\"}").statusCode()).isEqualTo(200);
        assertThat(api(me, "POST", "/api/notes", "{\"workspace\":\"w\",\"content\":\"a note\"}").statusCode())
                .isEqualTo(201);
        assertThat(browser(me, "GET", "/api/account/export", null).statusCode()).isEqualTo(200);
        assertThat(api(me, "DELETE", "/api/prompts/" + id, null).statusCode()).isEqualTo(204);
        // Recently deleted still counts: it can all come back
        var still = save(me, "no room yet");
        assertThat(still.statusCode()).isEqualTo(402);
        assertThat(still.body()).contains("Recently deleted");
        assertThat(this.<Integer>account(me, "$.chats")).isEqualTo(3);
        // restoring is never refused
        assertThat(api(me, "POST", "/api/trash/restore", "{\"ids\":[" + id + "]}").statusCode()).isEqualTo(200);
        assertThat(api(me, "DELETE", "/api/prompts/" + id, null).statusCode()).isEqualTo(204);
        assertThat(api(me, "DELETE", "/api/trash", null).statusCode()).isBetween(200, 204);
        assertThat(save(me, "there is room now").statusCode()).isEqualTo(201);
    }

    @Test
    void savesAtOnceNeverPassTheLimit() {
        Person me = person();
        java.util.stream.IntStream.range(0, 10).parallel().forEach(i -> save(me, "at once " + i));

        assertThat(this.<Integer>account(me, "$.chats")).isEqualTo(3);
    }

    @Test
    void proHasNoChatLimit() {
        Person me = person();
        fill(me);
        makePro(me);

        assertThat(save(me, "fourth").statusCode()).isEqualTo(201);
        assertThat(this.<String>account(me, "$.plan")).isEqualTo("pro");
        assertThat(this.<Object>account(me, "$.chatLimit")).isNull();
        assertThat(this.<Long>account(me, "$.storageLimit")).isEqualTo(2147483648L);
    }

    @Test
    void aWaitingSyncSaysSoAndUploadsOnceThereIsRoom() throws Exception {
        Person me = person();
        String name = "desk_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); var s = c.createStatement()) {
            s.execute("create database " + name);
        }
        var ds = new DriverManagerDataSource(postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1"),
                postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(ds).locations(Editions.desktop()).load().migrate();
        JdbcClient desk = JdbcClient.create(ds);
        SyncService sync = new SyncService(desk, mock(RestartLoop.class));
        desk.sql("insert into workspace(name) values ('p')").update();
        for (int i = 1; i <= 120; i++) {
            desk.sql("""
                    insert into prompt_entry(workspace_id, prompt, response, content_hash)
                    select id, ?, 'a', encode(sha256(convert_to(? || 'a', 'UTF8')), 'hex') from workspace""")
                    .params("desk " + i, "desk " + i).update();
        }
        sync.configure(true, "http://127.0.0.1:" + port, me.token());

        sync.syncNow();

        assertThat(sync.status().pending()).isEqualTo(117);
        assertThat(sync.status().lastError()).contains("free cloud plan is full", "does not make room");
        assertThat(this.<Integer>account(me, "$.chats")).isEqualTo(3);
        // saving here carries on, and notes still go
        desk.sql("insert into notebook(workspace_id, name) select id, 'General' from workspace").update();
        desk.sql("""
                insert into note(workspace_id, notebook_id, title, content)
                select workspace_id, id, 't', 'a note all the same' from notebook""").update();
        sync.syncNow();
        assertThat(sync.status().pending()).isEqualTo(117);

        makePro(me);
        sync.syncNow();

        assertThat(sync.status().pending()).isZero();
        assertThat(sync.status().lastError()).isNull();
        assertThat(this.<Integer>account(me, "$.chats")).isEqualTo(120);
    }

    @Test
    void aDesktopIsToldWhetherThereIsRoom() {
        Person me = person();
        assertThat(api(me, "GET", "/api/sync/plan", null).body()).contains("\"room\":true");
        fill(me);
        var full = api(me, "GET", "/api/sync/plan", null);
        assertThat(full.body()).contains("\"room\":false");
        var refused = save(me, "one too many");
        assertThat(refused.body()).contains("in your cloud account");
    }
}

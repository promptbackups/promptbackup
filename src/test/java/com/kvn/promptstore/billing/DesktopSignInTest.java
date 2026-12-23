package com.kvn.promptstore.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.kvn.promptstore.Editions;
import com.kvn.promptstore.support.RestartLoop;
import com.kvn.promptstore.sync.SyncService;
import com.kvn.promptstore.sync.SyncSignIn;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * "Sign in" on the desktop (PBACKUP-38): a desktop database of its own against the real cloud edition over HTTP, the
 * browser's part played with the account's session. Here rather than beside sync for the accounts it needs.
 */
class DesktopSignInTest extends CloudBillingSupport {

    @Autowired
    PostgreSQLContainer postgres;

    private record Desk(JdbcClient db, SyncService sync, SyncSignIn signIn) {
    }

    private Desk desk(int chats) throws Exception {
        String name = "desk_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); var s = c.createStatement()) {
            s.execute("create database " + name);
        }
        var ds = new DriverManagerDataSource(postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1"),
                postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(ds).locations(Editions.desktop()).load().migrate();
        JdbcClient db = JdbcClient.create(ds);
        db.sql("insert into workspace(name) values ('p')").update();
        for (int i = 1; i <= chats; i++) {
            write(db, "desk " + i);
        }
        SyncService sync = new SyncService(db, mock(RestartLoop.class));
        return new Desk(db, sync, new SyncSignIn(sync, cloud()));
    }

    private static void write(JdbcClient db, String prompt) {
        db.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select id, ?, 'a', encode(sha256(convert_to(? || 'a', 'UTF8')), 'hex') from workspace""")
                .params(prompt, prompt).update();
    }

    private String cloud() {
        return "http://127.0.0.1:" + port;
    }

    private static Map<String, String> fragment(String url) {
        var values = new HashMap<String, String>();
        for (String pair : URI.create(url).getRawFragment().split("&")) {
            int eq = pair.indexOf('=');
            values.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return values;
    }

    /** What the person does in the browser: approves, and is sent back with a code. */
    private String approve(Person who, Map<String, String> asked) {
        var response = browser(who, "POST", "/api/account/desktop-codes",
                "{\"challenge\":\"" + asked.get("challenge") + "\",\"name\":\"" + asked.get("name") + "\"}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response, "$.code");
    }

    private void signIn(Desk desk, Person who) {
        var asked = fragment(desk.signIn().start("localhost", 18080));
        assertThat(desk.signIn().finish(approve(who, asked), asked.get("state"))).isTrue();
    }

    private String email(Person who) {
        return jdbc.sql("select email from cloud.account where id = ?").param(who.id()).query(String.class).single();
    }

    private int inCloud(Person who) {
        var response = api(who, "GET", "/api/prompts?size=100", null);
        assertThat(response.statusCode()).isEqualTo(200);
        return (int) java.util.regex.Pattern.compile("\"workspaceId\":").matcher(response.body()).results().count();
    }

    @Test
    void approvingInTheBrowserSignsInButUploadsNothingUntilConfirmed() throws Exception {
        Person me = person();
        Desk desk = desk(2);

        String open = desk.signIn().start("localhost", 18080);
        var asked = fragment(open);
        assertThat(open).startsWith(cloud() + "/connect.html#");
        assertThat(asked).containsEntry("host", "localhost").containsEntry("port", "18080")
                .containsKeys("challenge", "state", "name");
        String code = approve(me, asked);
        assertThat(desk.signIn().finish(code, "someone elses state")).isFalse();
        assertThat(desk.signIn().finish(code, asked.get("state"))).isTrue();

        var status = desk.sync().status();
        assertThat(status.email()).isEqualTo(email(me));
        assertThat(status.enabled()).isFalse();
        assertThat(status.chats()).isEqualTo(2);
        desk.sync().syncNow();
        assertThat(inCloud(me)).isZero();

        desk.sync().confirm(email(me));
        desk.sync().syncNow();

        assertThat(inCloud(me)).isEqualTo(2);
        assertThat(desk.signIn().finish(code, asked.get("state"))).as("a sign-in is used once").isFalse();
    }

    @Test
    void revokingTheComputerStopsItBeforeAnythingIsSent() throws Exception {
        Person me = person();
        Desk desk = desk(1);
        signIn(desk, me);
        desk.sync().confirm(email(me));
        desk.sync().syncNow();
        var account = browser(me, "GET", "/api/account", null);
        List<Integer> computers = json(account, "$.tokens[?(@.name =~ /Computer: .*/)].id");
        assertThat(computers).hasSize(1);
        assertThat(browser(me, "DELETE", "/api/account/tokens/" + computers.getFirst(), null).statusCode())
                .isEqualTo(204);
        write(desk.db(), "written after");

        desk.sync().syncNow();

        assertThat(inCloud(me)).isEqualTo(1);
        var status = desk.sync().status();
        assertThat(status.enabled()).isFalse();
        assertThat(status.hasToken()).isFalse();
        assertThat(status.lastError()).contains("signed out");
        assertThat(desk.db().sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void signingOutRevokesTheTokenAndKeepsBothCopies() throws Exception {
        Person me = person();
        Desk desk = desk(1);
        signIn(desk, me);
        desk.sync().confirm(email(me));
        desk.sync().syncNow();

        desk.sync().signOut();

        assertThat(desk.sync().status().hasToken()).isFalse();
        assertThat(jdbc.sql("""
                select count(*) from cloud.api_token where account_id = ? and name like 'Computer:%'
                and revoked_at is null""").param(me.id()).query(Long.class).single()).isZero();
        assertThat(inCloud(me)).isEqualTo(1);
        assertThat(desk.db().sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anotherAccountIsNamedAndAskedBeforeItGetsAnything() throws Exception {
        Person first = person();
        Person second = person();
        Desk desk = desk(2);
        signIn(desk, first);
        desk.sync().confirm(email(first));
        desk.sync().syncNow();

        signIn(desk, second);

        var status = desk.sync().status();
        assertThat(status.email()).isEqualTo(email(second));
        assertThat(status.syncedEmail()).isEqualTo(email(first));
        desk.sync().syncNow();
        assertThat(inCloud(second)).isZero();
        desk.sync().confirm(email(second));
        desk.sync().syncNow();
        assertThat(inCloud(second)).isEqualTo(2);
        assertThat(inCloud(first)).isEqualTo(2);
    }

    private static String challenge(String verifier) throws NoSuchAlgorithmException {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    }

    private int exchange(String code, String verifier) {
        return send(request("POST", "/api/desktop/token",
                "{\"code\":\"" + code + "\",\"verifier\":\"" + verifier + "\"}")).statusCode();
    }

    @Test
    void aCodeNeedsItsVerifierIsUsedOnceAndRunsOut() throws Exception {
        Person me = person();
        // looks like a key to the secret check: it must reach the server as sent
        String verifier = "ghp_a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8xx";
        var asked = Map.of("challenge", challenge(verifier), "name", "PC");

        assertThat(exchange(approve(me, asked), "x".repeat(43))).isEqualTo(400);
        String code = approve(me, asked);
        assertThat(exchange(code, verifier)).isEqualTo(200);
        assertThat(exchange(code, verifier)).isEqualTo(400);
        String late = approve(me, asked);
        jdbc.sql("update cloud.desktop_code set expires_at = now() - interval '1 second'").update();
        assertThat(exchange(late, verifier)).isEqualTo(400);
    }

    @Test
    void onlyASignedInBrowserCanApprove() throws Exception {
        Person me = person();
        String body = "{\"challenge\":\"" + challenge("v".repeat(43)) + "\",\"name\":\"PC\"}";

        assertThat(api(me, "POST", "/api/account/desktop-codes", body).statusCode()).isEqualTo(401);
        assertThat(send(request("POST", "/api/account/desktop-codes", body)).statusCode()).isEqualTo(401);
        assertThat(browser(me, "POST", "/api/account/desktop-codes", "{\"challenge\":\"short\",\"name\":\"PC\"}")
                .statusCode()).isEqualTo(400);
        assertThat(browser(me, "GET", "/connect.html", null).body()).contains("Content-Security-Policy");
    }

    @Test
    void aComputersTokenReachesSyncAndNothingElse() throws Exception {
        Person me = person();
        fill(me);
        var asked = Map.of("challenge", challenge("v".repeat(43)), "name", "PC");
        String token = json(send(request("POST", "/api/desktop/token", "{\"code\":\"" + approve(me, asked)
                + "\",\"verifier\":\"" + "v".repeat(43) + "\"}")), "$.token");
        var computer = new Person(me.id(), me.session(), token);

        assertThat(api(computer, "GET", "/api/sync/plan", null).statusCode()).isEqualTo(200);
        assertThat(api(computer, "POST", "/api/sync/bulk-delete", "[]").statusCode()).isEqualTo(200);
        for (String path : new String[] {"/api/prompts", "/api/notes", "/api/trash", "/api/account",
                "/api/sync/../prompts"}) {
            assertThat(api(computer, "GET", path, null).statusCode()).as(path).isIn(400, 401, 404);
        }
        assertThat(api(computer, "POST", "/mcp",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").statusCode()).isEqualTo(401);
        assertThat(api(me, "GET", "/api/prompts", null).statusCode()).as("a pasted token").isEqualTo(200);
    }

    @Test
    void confirmingAnotherAccountThanTheOneShownIsRefused() throws Exception {
        Person me = person();
        Desk desk = desk(1);
        signIn(desk, me);

        assertThatThrownBy(() -> desk.sync().confirm("someone@else.test")).hasMessageContaining(email(me));
        assertThat(desk.sync().status().enabled()).isFalse();
    }

    @Test
    void aSignOutTheCloudNeverHeardOfSaysWhereToRevoke() throws Exception {
        Person me = person();
        Desk desk = desk(1);
        signIn(desk, me);
        desk.db().sql("update sync_setting set url = 'http://127.0.0.1:9'").update();

        desk.sync().signOut();

        var status = desk.sync().status();
        assertThat(status.hasToken()).isFalse();
        assertThat(status.lastError()).contains("Revoke", "http://127.0.0.1:9/profile.html");
    }

    @Test
    void theAccountAPastedTokenSyncedToIsNamed() throws Exception {
        Person old = person();
        Person next = person();
        Desk desk = desk(1);
        desk.sync().configure(true, cloud(), old.token());
        desk.sync().syncNow();

        signIn(desk, next);

        assertThat(desk.sync().status().syncedEmail()).isEqualTo(email(old));
    }
}

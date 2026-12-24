package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.TestcontainersConfiguration;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Date;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;

/**
 * PBACKUP-33: "Download everything" and "Delete my account" when something else is going on. Each test holds one of
 * the account's tables from a second connection, standing in for a slow download, a busy database or a failure.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"promptstore.cloud.invited=cut@b.test,busy@b.test,late@b.test,slow@b.test,locks@b.test,"
                + "saving@b.test,stale@b.test",
                "promptstore.cloud.firebase-project=demo",
                // the app's statement limit, shortened so the test doesn't wait 20 s
                "spring.datasource.hikari.connection-init-sql=set statement_timeout = '3s'"})
@ActiveProfiles("cloud")
@Import({TestcontainersConfiguration.class, AccountSafetyTest.Keys.class})
@ExtendWith(OutputCaptureExtension.class)
class AccountSafetyTest {

    static final RSAKey KEY = newKey();

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).generate();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Keys {
        @Bean
        @Primary
        JwtDecoder safetyTestDecoder() throws Exception {
            var decoder = NimbusJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
            decoder.setJwtValidator(FirebaseSignIn.validator("demo"));
            return decoder;
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcConnectionDetails database;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountStore accounts;

    @Autowired
    SessionService sessions;

    @Autowired
    AccountSchemas schemas;

    private final HttpClient http = HttpClient.newHttpClient();

    private String cookie(String who) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject("uid-" + who)
                .issuer("https://securetoken.google.com/demo").audience("demo").issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .claim("email", who + "@b.test").claim("email_verified", true);
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        jwt.sign(new RSASSASigner(KEY));
        var response = send("POST", "/api/session", "{\"idToken\":\"" + jwt.serialize() + "\"}", null);
        return new String(response.body()).isEmpty()
                ? response.headers().firstValue("set-cookie").orElseThrow().split(";")[0]
                : null;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    private HttpResponse<byte[]> send(String method, String path, String body, String cookie) throws Exception {
        var request = request(path)
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /** A picture of random bytes (they don't pack), so a download has something to be slow about. */
    private void picture(String cookie, int bytes) throws Exception {
        byte[] content = new byte[bytes];
        new Random().nextBytes(content);
        System.arraycopy(new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10}, 0, content, 0, 8);
        var upload = request("/api/attachments?filename=p.png").header("Content-Type", "image/png")
                .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofByteArray(content)).build();
        assertThat(http.send(upload, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(201);
    }

    private long account(String who) {
        return jdbc.sql("select id from cloud.account where email = ?").param(who + "@b.test").query(Long.class)
                .single();
    }

    private long accountRows(long id) {
        return jdbc.sql("select count(*) from cloud.account where id = ?").param(id).query(Long.class).single();
    }

    private long schemaCount(long id) {
        return jdbc.sql("select count(*) from pg_namespace where nspname = ?").param("acct_" + id)
                .query(Long.class).single();
    }

    private Connection holding(String table) throws Exception {
        return holding(table, "access exclusive");
    }

    private Connection holding(String table, String mode) throws Exception {
        Connection other = DriverManager.getConnection(database.getJdbcUrl(), database.getUsername(),
                database.getPassword());
        other.setAutoCommit(false);
        lock(other, table, mode);
        return other;
    }

    private static void lock(Connection connection, String table, String mode) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("lock table " + table + " in " + mode + " mode");
        }
    }

    private void awaitSomethingWaitingFor(String table) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (jdbc.sql("select count(*) from pg_locks where relation = ?::regclass and not granted").param(table)
                    .query(Long.class).single() > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("nothing came to wait for " + table);
    }

    private CompletableFuture<Integer> later(String method, String path, String cookie) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return send(method, path, null, cookie).statusCode();
            } catch (Exception e) {
                return -1;
            }
        });
    }

    @Test
    void aDownloadThatFailsPartWayIsNotHandedOverAsAWholeFile() throws Exception {
        String cookie = cookie("cut");
        send("POST", "/api/notes", "{\"workspace\":\"w\",\"notebook\":\"General\",\"title\":\"t\",\"content\":\"c\"}",
                cookie);

        HttpResponse<byte[]> response = null;
        String transferFailure = null;
        try (Connection other = holding("acct_" + account("cut") + ".note")) {
            try {
                response = send("GET", "/api/account/export", null, cookie);
            } catch (java.io.IOException e) {
                transferFailure = e.toString(); // the connection was cut: the browser says the download failed
            }
            other.rollback();
        }

        if (transferFailure != null || response.statusCode() != 200) {
            return;
        }
        String unpacked;
        try (var in = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
            unpacked = new String(in.readAllBytes());
        } catch (java.io.IOException unreadable) {
            return;
        }
        assertThat(unpacked).as("a 200 with a readable file must hold everything, the note too")
                .contains("\"notes\":[{");
    }

    @Test
    void aDownloadThatBreaksAfterPartOfItWasSentIsCutOff() throws Exception {
        String cookie = cookie("late");
        picture(cookie, 2_000_000); // on its way before the saved searches are read

        try (Connection other = holding("acct_" + account("late") + ".saved_search")) {
            assertThatThrownBy(() -> send("GET", "/api/account/export", null, cookie))
                    .as("the browser must see the download break off").isInstanceOf(IOException.class);
            other.rollback();
        }
    }

    @Test
    void anAccountIsNeverGoneWhileItsChatsStay() throws Exception {
        String cookie = cookie("busy");
        send("POST", "/api/prompts", "{\"workspace\":\"w\",\"prompt\":\"q\",\"response\":\"a\"}", cookie);
        long id = account("busy");

        try (Connection other = holding("acct_" + id + ".prompt_entry")) {
            send("DELETE", "/api/account", null, cookie);
            other.rollback();
        }

        long accounts = jdbc.sql("select count(*) from cloud.account where id = ?").param(id).query(Long.class)
                .single();
        long schemas = jdbc.sql("select count(*) from pg_namespace where nspname = ?").param("acct_" + id)
                .query(Long.class).single();
        assertThat(schemas).as("account rows left: %s; the chats must not outlive the account", accounts)
                .isEqualTo(accounts);
    }

    @Test
    void anAccountIsNotDeletedUnderItsRunningDownload() throws Exception {
        String cookie = cookie("slow");
        for (int i = 0; i < 4; i++) {
            picture(cookie, 3_900_000);
        }
        long id = account("slow");
        // not read yet: the server is still sending it, as to a slow connection
        var download = http.send(request("/api/account/export").header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertThat(download.statusCode()).isEqualTo(200);

        var refused = send("DELETE", "/api/account", null, cookie);

        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(new String(refused.body())).contains("Nothing was deleted", "download");
        assertThat(accountRows(id)).isOne();
        assertThat(schemaCount(id)).isOne();
        try (var in = new GZIPInputStream(download.body())) {
            assertThat(new String(in.readAllBytes())).as("the download still arrives whole").endsWith("]}")
                    .contains("\"highlights\":[");
        }
        assertThat(send("DELETE", "/api/account", null, cookie).statusCode()).isEqualTo(204);
        assertThat(schemaCount(id)).isZero();
    }

    @Test
    void aDeadlockWithASaveIsTriedAgain() throws Exception {
        String cookie = cookie("locks");
        long id = account("locks");
        String schema = "acct_" + id;

        try (Connection save = holding(schema + ".workspace", "row exclusive")) {
            var deleting = later("DELETE", "/api/account", cookie);
            awaitSomethingWaitingFor(schema + ".workspace");
            // the other half: now wanting a table the delete holds already, so each waits for the other
            String held = jdbc.sql("""
                    select c.oid::regclass::text from pg_locks l join pg_class c on c.oid = l.relation
                    where c.relnamespace = ?::regnamespace and c.relkind = 'r' and l.granted
                        and l.mode = 'AccessExclusiveLock' limit 1""").param(schema).query(String.class).optional()
                    .orElseThrow(() -> new AssertionError("the delete holds no table while it waits"));
            lock(save, held, "row exclusive");
            save.commit();

            assertThat(deleting.join()).isEqualTo(204);
        }

        assertThat(accountRows(id)).isZero();
        assertThat(schemaCount(id)).isZero();
    }

    @Test
    void deletingWhileToolsAreSavingLeavesNothingBehind() throws Exception {
        String cookie = cookie("saving");
        long id = account("saving");
        var made = Pattern.compile("pbk_[A-Za-z0-9_-]+").matcher(
                new String(send("POST", "/api/account/tokens", "{\"name\":\"t\"}", cookie).body()));
        assertThat(made.find()).isTrue();
        String bearer = "Bearer " + made.group();
        var saves = IntStream.range(0, 60).mapToObj(i -> CompletableFuture.runAsync(() -> {
            var save = request("/api/prompts").header("Content-Type", "application/json")
                    .header("Authorization", bearer)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"workspace\":\"w\",\"prompt\":\"q" + i + "\"}"))
                    .build();
            http.sendAsync(save, HttpResponse.BodyHandlers.discarding()).join();
        }, CompletableFuture.delayedExecutor(i * 5L, TimeUnit.MILLISECONDS))).toList();
        Thread.sleep(100);

        var deleted = send("DELETE", "/api/account", null, cookie);
        CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new)).join();

        assertThat(deleted.statusCode()).isEqualTo(204);
        assertThat(accountRows(id)).isZero();
        assertThat(schemaCount(id)).isZero();
        assertThat(jdbc.sql("select count(*) from public.prompt_entry").query(Long.class).single())
                .as("saves that were still running must not be kept somewhere else").isZero();
    }

    @Test
    void aSaveStillOnItsWayWhenTheAccountIsDeletedIsKeptNowhere(CapturedOutput log) throws Exception {
        String cookie = cookie("locks");
        long id = account("locks");
        var made = Pattern.compile("pbk_[A-Za-z0-9_-]+").matcher(
                new String(send("POST", "/api/account/tokens", "{\"name\":\"t\"}", cookie).body()));
        assertThat(made.find()).isTrue();
        String body = "{\"workspace\":\"not-for-the-log\",\"prompt\":\"said while it was deleted\"}";
        String answer;
        // a plain socket: the headers go when told to, the rest of the request only after the delete
        try (Socket socket = new Socket("127.0.0.1", port)) {
            OutputStream out = socket.getOutputStream();
            out.write(("POST /api/prompts HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nAuthorization: Bearer "
                    + made.group() + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length()
                    + "\r\nConnection: close\r\n\r\n" + body.substring(0, 10)).getBytes());
            out.flush();
            for (int i = 0; jdbc.sql("""
                    select count(*) from cloud.api_token where account_id = ? and last_used_at is not null""")
                    .param(id).query(Long.class).single() == 0; i++) {
                assertThat(i).as("the save was never let in").isLessThan(200);
                Thread.sleep(20);
            }

            assertThat(send("DELETE", "/api/account", null, cookie).statusCode()).isEqualTo(204);
            out.write(body.substring(10).getBytes());
            out.flush();
            answer = new String(socket.getInputStream().readAllBytes());
        }

        assertThat(answer).startsWith("HTTP/1.1 ").doesNotStartWith("HTTP/1.1 2");
        assertThat(jdbc.sql("select count(*) from public.prompt_entry").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from public.workspace").query(Long.class).single()).isZero();
        assertThat(schemaCount(id)).isZero();
        // the refusal is logged, never with what was being saved (Postgres adds "Failing row contains (...)")
        assertThat(log).contains("cloud_keeps_no_chats")
                .doesNotContain("Failing row contains", "not-for-the-log", "said while it was deleted");
    }

    @Test
    void whatIsLeftOfADeletedAccountHasNowhereToWrite() {
        // its schema gone, the search_path falls back to public (where the shared functions live)
        assertThatThrownBy(() -> Tenant.run("acct_424242",
                () -> jdbc.sql("insert into workspace(name) values ('left over')").update()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRequestThatGotInBeforeTheDeleteDoesNotMakeTheSchemaAgain() throws Exception {
        // an account this server has not served since it started
        long id = accounts.signedIn("uid-stale", "stale@b.test").id();
        schemas.create(id);
        String cookie = SessionService.COOKIE + "=" + sessions.start(id);
        assertThat(send("DELETE", "/api/account", null, cookie).statusCode()).isEqualTo(204);

        schemas.prepare(id); // what a request already past the door does next

        assertThat(schemaCount(id)).isZero();
    }

    @Test
    void aSecondDownloadIsToldToWaitNotThatSomethingBroke() throws Exception {
        String first = cookie("cut");
        String second = cookie("busy");
        Connection other = holding("acct_" + account("cut") + ".note");
        var running = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return send("GET", "/api/account/export", null, first).statusCode();
            } catch (Exception e) {
                return -1;
            }
        });
        Thread.sleep(1000);
        var refused = send("GET", "/api/account/export", null, second);
        var ready = send("GET", "/api/account/export/ready", null, second); // what the page asks first
        other.rollback();
        other.close();
        running.join();

        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(new String(refused.body())).contains("try again in a minute");
        assertThat(refused.headers().firstValue("content-disposition")).as("not offered as a file").isEmpty();
        assertThat(ready.statusCode()).isEqualTo(429);
        assertThat(new String(ready.body())).contains("try again in a minute");
        assertThat(send("GET", "/api/account/export/ready", null, second).statusCode()).isEqualTo(204);
    }
}

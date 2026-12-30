package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import com.kvn.promptstore.TestcontainersConfiguration;
import com.kvn.promptstore.support.Text;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/** Anyone can sign up, up to the number of accounts the server takes, except a blocked address. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"promptstore.cloud.max-accounts=2", "promptstore.cloud.blocked=bad@b.test",
                "promptstore.cloud.firebase-project=demo"})
@ActiveProfiles("cloud")
@Import({TestcontainersConfiguration.class, SignInTest.Keys.class})
class OpenSignUpTest {

    @LocalServerPort
    int port;
    @Autowired
    AccountStore accounts;
    @Autowired
    JdbcClient jdbc;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> signIn(String who) throws Exception {
        return post("/api/session", "{\"idToken\":\"" + SignInTest.idToken(who) + "\"}");
    }

    private long count() {
        return jdbc.sql("select count(*) from cloud.account").query(Long.class).single();
    }

    @Test
    void newAccountsStopAtTheLimitWhilePeopleWithOneStillGetIn() throws Exception {
        jdbc.sql("delete from cloud.account").update();
        assertThat(signIn("one").statusCode()).isEqualTo(204);
        assertThat(signIn("two").statusCode()).isEqualTo(204);

        var full = signIn("three");

        assertThat(full.statusCode()).isEqualTo(403);
        assertThat(full.body()).contains("isn't taking new accounts right now");
        assertThat(count()).isEqualTo(2);
        assertThat(signIn("one").statusCode()).isEqualTo(204);
    }

    @Test
    void aBlockedAddressGetsNoAccount() throws Exception {
        long before = count();

        var refused = signIn("bad");

        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(refused.body()).contains("can't use PromptBackup Cloud", "promptbackups.com/contact");
        assertThat(count()).isEqualTo(before);
    }

    @Test
    void aBlockedAddressCannotFinishSigningInAComputer() throws Exception {
        long id = accounts.signedIn("uid-bad", "bad@b.test").id();
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest("verifier".getBytes(StandardCharsets.UTF_8)));
        jdbc.sql("""
                insert into cloud.desktop_code(code_hash, account_id, challenge, name, expires_at)
                values (?, ?, ?, 'pc', now() + interval '1 minute')""")
                .params(Text.sha256("code"), id, challenge).update();

        var refused = post(DesktopSignInController.TOKEN, "{\"code\":\"code\",\"verifier\":\"verifier\"}");

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("can't use PromptBackup Cloud").doesNotContain("pbk_");
        jdbc.sql("delete from cloud.account where id = ?").param(id).update();
    }
}

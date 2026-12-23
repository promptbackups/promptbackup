package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.kvn.promptstore.TestcontainersConfiguration;
import com.kvn.promptstore.secret.Secrets;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/** The findings of the security review, each held shut. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "promptstore.cloud.invited=hard@b.test,full@b.test", "promptstore.storage.max-bytes=100000"})
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
class CloudHardeningTest {

    private static final String KEY = "ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8";

    @LocalServerPort
    int port;
    @Autowired
    AccountStore accounts;
    @Autowired
    TokenService tokens;
    @Autowired
    JdbcClient jdbc;

    private final HttpClient http = HttpClient.newHttpClient();

    private String token(String who) {
        return tokens.issue(accounts.signedIn("sub-" + who, who + "@b.test").id(), "test");
    }

    private HttpResponse<String> send(String token, String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theKeyCheckStaysFastOnHostileText() {
        String headers = "-----BEGIN PRIVATE KEY-----\n".repeat(80_000) + "-----END X";
        StringBuilder keys = new StringBuilder();
        for (int i = 0; i < 40_000; i++) {
            keys.append("AKIA").append(String.format("%016d", i).replace('0', 'Q')).append(' ');
        }

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> Secrets.find(headers));
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> Secrets.find(keys.toString()));
    }

    @Test
    void anOversizedBodyIsRefusedBeforeItIsRead() throws Exception {
        assertThat(send(null, "POST", "/api/session", "{\"idToken\":\"" + "a".repeat(20_000) + "\"}").statusCode())
                .isEqualTo(413);
        assertThat(send(token("hard"), "POST", "/api/prompts",
                "{\"workspace\":\"w\",\"prompt\":\"" + "a".repeat(5_000_000) + "\"}").statusCode()).isEqualTo(413);
    }

    /** A prompt file is not a JSON body: the key check reads it too (quoted header, so it can't be taken for JSON). */
    @Test
    void aCsvPromptFileIsCheckedForKeysToo() throws Exception {
        String a = token("hard");
        String csv = "\"name\",\"prompt\",\"description\"\r\n\"from a file\",\"use " + KEY + " now\",\"" + KEY + "\"\r\n";

        assertThat(send(a, "POST", "/api/templates/import/preview", csv).body()).contains("from a file")
                .doesNotContain(KEY);
        assertThat(send(a, "POST", "/api/templates/import", csv).statusCode()).isEqualTo(200);

        assertThat(send(a, "GET", "/api/templates", null).body()).contains("from a file", "[GitHub token removed]")
                .doesNotContain(KEY);
    }

    @Test
    void everyWrittenFieldIsCheckedForKeys() throws Exception {
        String a = token("hard");
        send(a, "POST", "/api/templates", "{\"name\":\"t\",\"body\":\"use " + KEY + "\"}");
        send(a, "POST", "/api/workspaces", "{\"name\":\"keys\",\"description\":\"" + KEY + "\"}");
        send(a, "POST", "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":"
                + "\"search_prompts\",\"arguments\":{\"query\":\"" + KEY + "\"}}}");

        assertThat(send(a, "GET", "/api/templates", null).body()).contains("[GitHub token removed]")
                .doesNotContain(KEY);
        assertThat(send(a, "GET", "/api/workspaces", null).body()).doesNotContain(KEY);
        assertThat(send(a, "GET", "/api/ai-reads", null).body()).doesNotContain(KEY);
        String own = tokens.issue(accounts.signedIn("sub-hard", "hard@b.test").id(), "x");
        assertThat(Secrets.find("my " + own + " here")).hasSize(1);
    }

    @Test
    void aFullAccountTakesNoMoreWritesButCanStillDelete() throws Exception {
        String a = token("full");
        var first = send(a, "POST", "/api/prompts",
                "{\"workspace\":\"w\",\"prompt\":\"q\",\"response\":\"" + "word ".repeat(12_000) + "\"}");
        var id = Pattern.compile("\"id\":(\\d+)").matcher(first.body());
        assertThat(id.find()).as(first.body()).isTrue();

        var second = send(a, "POST", "/api/templates",
                "{\"name\":\"more\",\"body\":\"" + "word ".repeat(9_000) + "\"}");
        assertThat(second.statusCode()).isEqualTo(413);
        assertThat(second.body()).contains("storage is full");
        assertThat(send(a, "POST", "/api/prompts/bulk-delete", "{\"ids\":[" + id.group(1) + "]}").statusCode())
                .isBetween(200, 204);
    }

    @Test
    void aStrangerCannotStartTheJobs() throws Exception {
        assertThat(send(null, "POST", "/internal/jobs", null).statusCode()).isEqualTo(401);
    }

    @Test
    void anAddressTakenOffTheInviteListIsLockedOut() throws Exception {
        String removed = token("removed");

        assertThat(send(removed, "GET", "/api/workspaces", null).statusCode()).isEqualTo(401);
    }
}

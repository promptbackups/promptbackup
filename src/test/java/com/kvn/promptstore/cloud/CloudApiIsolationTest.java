package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.TestcontainersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** The cloud edition over real HTTP: no token, no data; one account never sees another's. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "promptstore.cloud.invited=a@b.test,b@b.test,mcp-a@b.test,mcp-b@b.test,desk@b.test,redact@b.test")
@ActiveProfiles("cloud")
@Import(TestcontainersConfiguration.class)
class CloudApiIsolationTest {

    @LocalServerPort
    int port;
    @Autowired
    AccountStore accounts;
    @Autowired
    TokenService tokens;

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

    private HttpResponse<String> tool(String token, String name, String arguments) throws Exception {
        return send(token, "POST", "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}}");
    }

    @Test
    void nothingAnswersWithoutALiveToken() throws Exception {
        assertThat(send(null, "GET", "/api/workspaces", null).statusCode()).isEqualTo(401);
        assertThat(send("pbk_wrong", "GET", "/api/workspaces", null).statusCode()).isEqualTo(401);
        assertThat(tool(null, "list_workspaces", "{}").statusCode()).isEqualTo(401);
    }

    @Test
    void anotherAccountSeesNothingOfMine() throws Exception {
        String a = token("a");
        String b = token("b");
        var saved = send(a, "POST", "/api/prompts",
                "{\"workspace\":\"secret-plans\",\"prompt\":\"zebra question\",\"response\":\"zebra answer\"}");
        assertThat(saved.statusCode()).isIn(200, 201);
        var id = Pattern.compile("\"id\":(\\d+)").matcher(saved.body());
        assertThat(id.find()).isTrue();

        assertThat(send(a, "GET", "/api/prompts/" + id.group(1), null).body()).contains("zebra answer");
        assertThat(send(b, "GET", "/api/prompts/" + id.group(1), null).statusCode()).isEqualTo(404);
        assertThat(send(b, "GET", "/api/prompts?q=zebra", null).body()).doesNotContain("zebra answer");
        assertThat(send(b, "GET", "/api/workspaces", null).body()).doesNotContain("secret-plans");
    }

    @Test
    void mcpToolsWorkInTheCallersAccountOnly() throws Exception {
        String a = token("mcp-a");
        String b = token("mcp-b");
        var saved = tool(a, "backup_prompt",
                "{\"workspace\":\"mcp-space\",\"prompt\":\"okapi question\",\"response\":\"okapi answer\"}");

        assertThat(saved.body()).contains("mcp-space").doesNotContain("\"isError\":true");
        assertThat(tool(a, "list_workspaces", "{}").body()).contains("mcp-space");
        assertThat(tool(b, "list_workspaces", "{}").body()).doesNotContain("mcp-space")
                .doesNotContain("\"isError\":true");
    }

    @Test
    void desktopOnlyAddressesDoNotExist() throws Exception {
        String a = token("desk");
        for (String path : new String[] {"/api/backup", "/api/backup/copies", "/api/claude-code",
                "/api/import/copilot", "/api/space", "/sse", "/api/nothing-new", "/api/prompts/../backup",
                "/api/%62ackup", "/api/prompts;x=1/../../api/backup"}) {
            assertThat(send(a, "GET", path, null).statusCode()).as(path).isIn(400, 404);
        }
    }

    /** A shape the detector knows; assembled so the source holds no key-like literal. */
    private static final String KEY = "ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8";

    @Test
    void keysAreRemovedBeforeAChatOrNoteIsStored() throws Exception {
        String a = token("redact");
        String chat = "{\"workspace\":\"r\",\"prompt\":\"use " + KEY + " please\",\"response\":\"ok " + KEY + "\"}";
        var first = send(a, "POST", "/api/prompts", chat);
        var again = send(a, "POST", "/api/prompts", chat);
        var id = Pattern.compile("\"id\":(\\d+)").matcher(first.body());
        assertThat(id.find()).isTrue();

        assertThat(send(a, "GET", "/api/prompts/" + id.group(1), null).body())
                .doesNotContain(KEY).contains("[GitHub token removed]");
        assertThat(again.body()).contains("\"duplicate\":true");

        var note = send(a, "POST", "/api/notes", "{\"workspace\":\"r\",\"content\":\"token " + KEY + "\"}");
        assertThat(note.body()).doesNotContain(KEY).contains("[GitHub token removed]");
        send(a, "PUT", "/api/prompts/" + id.group(1), "{\"response\":\"edited " + KEY + "\"}");
        assertThat(send(a, "GET", "/api/prompts/" + id.group(1), null).body()).doesNotContain(KEY);
    }
}

package com.kvn.promptstore.setup;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The stdio bridge for Claude Desktop, against a stand-in for the app's /mcp endpoint. */
class StdioBridgeTest {

    /** What the stand-in server received: the body and the headers that matter. */
    record Received(String body, String contentType, String accept, String sessionId, String userAgent) {
    }

    /** What the stand-in answers: status, content type, body and an optional session id header. */
    record Answer(int status, String contentType, String body, String sessionId) {
        static Answer json(String body) {
            return new Answer(200, "application/json", body, null);
        }
    }

    private HttpServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();

    private String serve(Function<String, Answer> answer) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> handle(exchange, answer));
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange, Function<String, Answer> answer) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        received.add(new Received(body, exchange.getRequestHeaders().getFirst("Content-Type"),
                exchange.getRequestHeaders().getFirst("Accept"), exchange.getRequestHeaders().getFirst("Mcp-Session-Id"),
                exchange.getRequestHeaders().getFirst("User-Agent")));
        Answer a = answer.apply(body);
        if (a.sessionId() != null) {
            exchange.getResponseHeaders().add("Mcp-Session-Id", a.sessionId());
        }
        byte[] bytes = a.body() == null ? new byte[0] : a.body().getBytes(StandardCharsets.UTF_8);
        if (a.contentType() != null) {
            exchange.getResponseHeaders().add("Content-Type", a.contentType());
        }
        exchange.sendResponseHeaders(a.status(), bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** Runs the bridge on these stdin lines; returns what it wrote to stdout, line by line. */
    private List<String> bridge(String url, String... lines) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String input = String.join("\n", lines) + "\n";
        int exit = StdioBridge.run(new String[] {"mcp-stdio", "--server", url},
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), out,
                new PrintStream(errors, true, StandardCharsets.UTF_8));
        assertThat(exit).isZero();
        String written = out.toString(StandardCharsets.UTF_8);
        assertThat(written.isEmpty() || written.endsWith("\n")).as("every message ends its line").isTrue();
        return written.isEmpty() ? List.of() : List.of(written.split("\n", -1)).subList(0, written.split("\n", -1).length - 1);
    }

    @Test
    void sendsEachMessageToTheAppAndWritesTheAnswerOnOneLine() throws IOException {
        String url = serve(body -> Answer.json("{\n  \"jsonrpc\": \"2.0\",\n  \"id\": 1,\n  \"result\": {\"text\": \"naïve ✓\\nnext\"}\n}"));
        String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"backup_prompt\",\"arguments\":{\"prompt\":\"héllo ✓\"}}}";

        List<String> out = bridge(url, request);

        assertThat(out).containsExactly("{   \"jsonrpc\": \"2.0\",   \"id\": 1,   \"result\": {\"text\": \"naïve ✓\\nnext\"} }");
        assertThat(received).hasSize(1);
        assertThat(received.get(0).body()).isEqualTo(request); // byte for byte, UTF-8
        assertThat(received.get(0).contentType()).startsWith("application/json");
        assertThat(received.get(0).accept()).contains("application/json").contains("text/event-stream");
    }

    @Test
    void notificationsGetNoAnswerAndBlankLinesAreSkipped() throws IOException {
        String url = serve(body -> new Answer(202, null, null, null));
        assertThat(bridge(url, "", "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "  ")).isEmpty();
        assertThat(received).hasSize(1);
    }

    @Test
    void passesOnServerSentEventsOneMessageEach() throws IOException {
        String url = serve(body -> new Answer(200, "text/event-stream",
                "event: message\nid: 1\ndata: {\"jsonrpc\":\"2.0\",\"id\":5,\ndata: \"result\":{}}\n\n"
                        + ": keep-alive\n\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n", null));

        assertThat(bridge(url, "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/list\"}")).containsExactly(
                "{\"jsonrpc\":\"2.0\",\"id\":5, \"result\":{}}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}");
    }

    @Test
    void tellsTheAppWhichAiToolItCarriesFor() throws IOException {
        String url = serve(body -> Answer.json("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}"));

        bridge(url, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\","
                        + "\"capabilities\":{},\"clientInfo\":{\"name\":\"claude-ai\",\"version\":\"0.1.0\"}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"list_workspaces\"}}");

        assertThat(received).extracting(Received::userAgent).containsExactly("PromptBackup stdio bridge",
                "claude-ai/0.1.0 (PromptBackup stdio bridge)", "claude-ai/0.1.0 (PromptBackup stdio bridge)");
    }

    @Test
    void anAiToolsNameCannotAddHeadersOrBreakTheRequest() throws IOException {
        String url = serve(body -> Answer.json("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}"));

        List<String> out = bridge(url, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"clientInfo\":{\"name\":\"tool\\r\\nX-Evil: 1 ✓\",\"version\":\"" + "9".repeat(200) + "\"}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"initialize\",\"params\":{\"clientInfo\":{\"version\":7}}}");

        assertThat(out).hasSize(2); // both answered: nothing the tool said broke a request
        assertThat(received.get(0).userAgent()).startsWith("toolX-Evil: 1").contains("/9999")
                .hasSizeLessThanOrEqualTo(150).endsWith(" (PromptBackup stdio bridge)");
        assertThat(received.get(1).userAgent()).isEqualTo("PromptBackup stdio bridge"); // no name: the bridge's own
    }

    @Test
    void keepsTheSessionTheAppHandsOut() throws IOException {
        String url = serve(body -> body.contains("initialize")
                ? new Answer(200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}", "session-42")
                : Answer.json("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{}}"));

        bridge(url, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}", "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");

        assertThat(received.get(0).sessionId()).isNull();
        assertThat(received.get(1).sessionId()).isEqualTo("session-42");
    }

    @Test
    void whenTheAppIsNotRunningRequestsGetAClearErrorAndNotificationsAreDropped() throws IOException {
        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        String url = "http://localhost:" + closed;

        List<String> out = bridge(url, "{\"jsonrpc\":\"2.0\",\"id\":\"a-7\",\"method\":\"tools/list\"}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

        assertThat(out).hasSize(1);
        Map<?, ?> error = (Map<?, ?>) Json.parse(out.get(0));
        assertThat(error.get("jsonrpc")).isEqualTo("2.0");
        assertThat(error.get("id")).isEqualTo("a-7");
        assertThat((String) ((Map<?, ?>) error.get("error")).get("message"))
                .contains("PromptBackup isn't running").contains(url);
    }

    @Test
    void anHttpErrorWithoutAJsonRpcAnswerBecomesAnErrorForThatRequest() throws IOException {
        String url = serve(body -> new Answer(403, "text/plain", "PromptBackup only answers requests addressed to this computer", null));

        List<String> out = bridge(url, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}");

        Map<?, ?> error = (Map<?, ?>) Json.parse(out.get(0));
        assertThat(error.get("id")).isEqualTo(3);
        assertThat((String) ((Map<?, ?>) error.get("error")).get("message")).contains("403").contains("only answers requests");
    }

    @Test
    void anHttpErrorThatIsAJsonRpcAnswerIsPassedOn() throws IOException {
        String url = serve(body -> new Answer(400, "application/json",
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}", null));

        assertThat(bridge(url, "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"nope\"}"))
                .containsExactly("{\"jsonrpc\":\"2.0\",\"id\":4,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}");
    }

    @Test
    void aLineThatIsNotJsonGetsAParseError() throws IOException {
        String url = serve(body -> Answer.json("{}"));

        List<String> out = bridge(url, "this is not json");

        Map<?, ?> error = (Map<?, ?>) Json.parse(out.get(0));
        assertThat(error.get("id")).isNull();
        assertThat(((Map<?, ?>) error.get("error")).get("code")).isEqualTo(-32700);
        assertThat(received).isEmpty();
    }

    @Test
    void onlyItsOwnCommandIsHandled() {
        assertThat(StdioBridge.handles(new String[] {"mcp-stdio"})).isTrue();
        assertThat(StdioBridge.handles(new String[] {"setup", "integrations"})).isFalse();
        assertThat(StdioBridge.handles(new String[0])).isFalse();
    }
}

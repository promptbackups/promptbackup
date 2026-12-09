package com.kvn.promptstore.setup;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code prompt-backup} MCP server over stdio, for clients that can only start a program (Claude Desktop):
 *
 * <pre>
 * java -jar prompt-store.war mcp-stdio [--server http://localhost:18080]
 * </pre>
 *
 * Each line on stdin is one JSON-RPC message; it goes to the running app's streamable HTTP endpoint ({@code /mcp}) as
 * it is, and each answer goes to stdout on one line (a JSON body, or each event of a server-sent-event stream).
 * Messages are handled one after the other, in order. When the app isn't running, a request gets a JSON-RPC error that
 * says so; a notification is dropped. Nothing but MCP messages is written to stdout; nothing leaves this computer
 * (the app only listens on localhost). Ends when stdin closes. The app hears which AI tool it carries for: the name
 * and version that tool gives when it starts (its {@code initialize}), so its list of what AI tools read can name it.
 */
public final class StdioBridge {

    static final String COMMAND = "mcp-stdio";
    /** How the bridge calls itself to the app, after the AI tool's own name when it gave one. */
    static final String NAME = "PromptBackup stdio bridge";
    /** The most characters of the AI tool's name and version passed on. */
    private static final int MAX_NAME = 100;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration CONNECT = Duration.ofSeconds(5);
    private static final Duration ANSWER = Duration.ofMinutes(5); // an export or a big search can take a while

    private final URI endpoint;
    private final String server;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT).build();
    private final OutputStream out;
    private final PrintStream err;
    private String sessionId;
    private String userAgent = NAME;

    private StdioBridge(String server, OutputStream out, PrintStream err) {
        this.server = server.replaceAll("/+$", "");
        this.endpoint = URI.create(this.server + "/mcp");
        this.out = out;
        this.err = err;
    }

    public static boolean handles(String[] args) {
        return args.length > 0 && COMMAND.equals(args[0]);
    }

    /** Runs until {@code in} ends; 0, or 2 for a bad command line. */
    public static int run(String[] args, InputStream in, OutputStream out, PrintStream err) {
        String server = "http://localhost:18080";
        for (int i = 1; i < args.length; i++) {
            if ("--server".equals(args[i]) && i + 1 < args.length) {
                server = args[++i];
            } else {
                err.println("Usage: " + COMMAND + " [--server http://localhost:18080]");
                return 2;
            }
        }
        StdioBridge bridge = new StdioBridge(server, out, err);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    bridge.relay(line);
                }
            }
        } catch (IOException e) {
            err.println("prompt-backup bridge: " + e.getMessage());
        }
        return 0;
    }

    /**
     * How the bridge calls itself to the app once an AI tool started with {@code params}: its name and version, as it
     * gave them but with only printable ASCII kept (nothing it says can add a header or break the request), then the
     * bridge's own name; without a name, the bridge's name alone.
     */
    static String userAgent(Object params) {
        if (!(params instanceof Map<?, ?> p && p.get("clientInfo") instanceof Map<?, ?> info
                && info.get("name") instanceof String given) || printable(given).isEmpty()) {
            return NAME;
        }
        Object version = info.get("version");
        String who = printable(given) + (version == null ? "" : "/" + printable(String.valueOf(version)));
        return (who.length() > MAX_NAME ? who.substring(0, MAX_NAME) : who).strip() + " (" + NAME + ")";
    }

    private static String printable(String text) {
        return text.replaceAll("[^\\x20-\\x7E]", "").strip();
    }

    private void relay(String message) {
        Object id;
        try {
            Object parsed = Json.parse(message);
            id = parsed instanceof Map<?, ?> m ? m.get("id") : null;
            if (parsed instanceof Map<?, ?> m && "initialize".equals(m.get("method"))) {
                userAgent = userAgent(m.get("params"));
            }
        } catch (IllegalArgumentException | Json.Unwritable e) {
            write(error(null, -32700, "Parse error: each line must be one JSON-RPC message"));
            return;
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(ANSWER)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("User-Agent", userAgent)
                .POST(HttpRequest.BodyPublishers.ofString(message, StandardCharsets.UTF_8));
        if (sessionId != null) {
            request.header("Mcp-Session-Id", sessionId);
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            err.println("prompt-backup bridge: " + endpoint + ": " + e);
            if (id != null) {
                write(error(id, -32000, "PromptBackup isn't running at " + server + ". Start it (the Windows service "
                        + "PromptBackup, or PromptBackup in the Start menu) and try again."));
            }
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        response.headers().firstValue("Mcp-Session-Id").ifPresent(s -> sessionId = s);
        String body = response.body() == null ? "" : response.body();
        boolean events = response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream");
        List<String> messages = events ? events(body) : body.isBlank() ? List.of() : List.of(body);
        if (response.statusCode() / 100 == 2 || messages.stream().anyMatch(StdioBridge::isJsonRpc)) {
            messages.forEach(m -> write(oneLine(m)));
        } else if (id != null) {
            String text = body.strip();
            write(error(id, -32000, "PromptBackup answered HTTP " + response.statusCode()
                    + (text.isEmpty() ? "" : ": " + oneLine(text.length() > 300 ? text.substring(0, 300) + "…" : text))));
        }
    }

    /** The data of each event in a server-sent-event stream (several data lines joined, comments skipped). */
    private static List<String> events(String stream) {
        List<String> found = new ArrayList<>();
        StringBuilder data = null;
        for (String line : (stream + "\n\n").split("\r?\n", -1)) {
            if (line.isEmpty()) {
                if (data != null && !data.isEmpty()) {
                    found.add(data.toString());
                }
                data = null;
            } else if (line.startsWith("data:")) {
                String value = line.substring(5).startsWith(" ") ? line.substring(6) : line.substring(5);
                data = data == null ? new StringBuilder(value) : data.append('\n').append(value);
            }
        }
        return found;
    }

    private static boolean isJsonRpc(String text) {
        try {
            return Json.parse(text) instanceof Map<?, ?> m && "2.0".equals(m.get("jsonrpc"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** JSON never has a raw line break inside a string, so the line breaks are layout: spaces keep it one message. */
    private static String oneLine(String text) {
        return text.strip().replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ');
    }

    private static String error(Object id, int code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("jsonrpc", "2.0");
        answer.put("id", id);
        answer.put("error", error);
        return JSON.writeValueAsString(answer);
    }

    private void write(String line) {
        try {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

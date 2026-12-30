package com.kvn.promptstore.setup;

import java.io.Serial;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Codex's {@code config.toml} as far as PromptBackup's server is concerned: its table {@code [mcp_servers.prompt-backup]}
 * is added at the end, pointed at another address or taken out, and every other byte of the file stays as it was. A file
 * with comments, or with the server written in another way, is not changed ({@link ByHand}).
 * {@code codex mcp add} is not used: it writes every server's table again and drops their comments and the settings it
 * doesn't know (docs/adr/0015-codex-and-gemini-settings.md).
 */
final class CodexConfig {

    private static final String SERVERS = "mcp_servers";
    private static final List<String> OURS = List.of(SERVERS, Integrations.SERVER);
    /** What Codex takes only for a server it starts itself: a server at a web address can't have them. */
    private static final List<String> STARTED_ONLY = List.of("env", "env_vars", "cwd");

    /** Only a person can change the file safely; the message says why, never with any of the file's text. */
    static final class ByHand extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        private ByHand(String why) {
            super(why, null, false, false);
        }

        private static ByHand writtenAnotherWay() {
            return new ByHand(Integrations.SERVER + " or " + SERVERS + " is written in it in a way the setup doesn't "
                    + "change");
        }
    }

    /** {@code text} from {@code start} to {@code end} becomes {@code with}. */
    private record Edit(int start, int end, String with) {
    }

    private final String text;
    private final Toml.Document toml;

    private CodexConfig(String text) {
        this.text = text;
        this.toml = Toml.read(text);
    }

    /**
     * @param text the file's text, null when there is no file
     * @throws IllegalArgumentException "not valid TOML"
     */
    static CodexConfig read(String text) {
        return new CodexConfig(text == null ? "" : text);
    }

    /** prompt-backup's settings as far as the file has them ({@code url}, {@code command}...); null when it has none. */
    Map<String, Object> server() {
        Map<String, Object> server = new LinkedHashMap<>();
        boolean found = false;
        for (Toml.Statement statement : toml.statements()) {
            found |= collect(statement.path(), statement.value(), server); // a header's value is null
        }
        return found ? server : null;
    }

    /** Whether the file has the table {@code [mcp_servers.prompt-backup]} itself. */
    boolean hasTable() {
        return toml.statements().stream().anyMatch(s -> s.header() && !s.array() && s.path().equals(OURS));
    }

    /**
     * Whether prompt-backup is written in the file, as its table or another way (dotted, inline, a list), so that a
     * table of ours must not be added. Tables below ours alone don't count: ours can still be added beside them.
     */
    boolean hasEntry() {
        return hasTable() || toml.statements().stream()
                .anyMatch(s -> s.array() && s.path().equals(OURS) || writtenOutsideItsTable(s));
    }

    /** Whether {@code mcp_servers} is one value (an inline table, say) or a list: no table can be added for it. */
    boolean serversInOneValue() {
        return toml.statements().stream()
                .anyMatch(s -> (!s.header() || s.array()) && s.path().equals(List.of(SERVERS)));
    }

    private static boolean writtenOutsideItsTable(Toml.Statement statement) {
        return !statement.header() && !isOurs(statement.table())
                && collect(statement.path(), statement.value(), new LinkedHashMap<>());
    }

    /**
     * Adds what {@code path} says about our server (a table below ours counts as its key); an inline table is read key
     * by key. True when it says anything about it.
     */
    private static boolean collect(List<String> path, Object value, Map<String, Object> server) {
        if (value instanceof Map<?, ?> table && path.size() <= OURS.size()
                && OURS.subList(0, path.size()).equals(path)) {
            boolean found = path.size() == OURS.size();
            for (Map.Entry<?, ?> e : table.entrySet()) {
                found |= collect(Stream.concat(path.stream(), Stream.of(String.valueOf(e.getKey()))).toList(),
                        e.getValue(), server);
            }
            return found;
        }
        if (!isOurs(path)) {
            return false;
        }
        if (path.size() > OURS.size()) {
            server.put(path.get(OURS.size()), value);
        }
        return true;
    }

    private static boolean isOurs(List<String> path) {
        return path.size() >= OURS.size() && path.subList(0, OURS.size()).equals(OURS);
    }

    /** The file with prompt-backup at {@code url}: the same text when it is there already. */
    String connected(String url) {
        Map<String, Object> server = server();
        if (server != null && url.equals(server.get("url")) && !server.containsKey("command")) {
            return text;
        }
        mustBeChangeable();
        Toml.Statement header = null;
        List<Toml.Statement> keys = new ArrayList<>(); // of our own table, not of those below it
        for (Toml.Statement statement : toml.statements()) {
            if (statement.header() && statement.path().equals(OURS)) {
                header = statement;
            } else if (!statement.header() && statement.table().equals(OURS)) {
                keys.add(statement);
            }
        }
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String value = "\"" + url.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        String line = "url = " + value + nl;
        if (header == null) {
            String before = text.isEmpty() ? "" : text + (text.endsWith("\n") ? "" : nl) + nl;
            return readable(before + "[" + String.join(".", OURS) + "]" + nl + line);
        }
        if (server.containsKey("command") && STARTED_ONLY.stream().anyMatch(server::containsKey)) {
            throw ByHand.writtenAnotherWay();
        }
        boolean hasUrl = server.containsKey("url");
        List<Edit> edits = new ArrayList<>();
        for (Toml.Statement key : keys) {
            switch (key.path().get(OURS.size())) {
                case "url" -> edits.add(new Edit(key.valueStart(), key.valueEnd(), value));
                case "command" -> edits.add(new Edit(key.start(), key.end(), hasUrl ? "" : line));
                case "args" -> edits.add(new Edit(key.start(), key.end(), ""));
                default -> {
                    // the person's own settings stay
                }
            }
        }
        if (!hasUrl && !server.containsKey("command")) {
            String start = text.substring(0, header.end());
            edits.add(new Edit(header.end(), header.end(), (start.endsWith("\n") ? "" : nl) + line));
        }
        return apply(edits);
    }

    /** The file without prompt-backup's table and the tables below it: the same text when it has none. */
    String removed() {
        if (server() == null) {
            return text;
        }
        mustBeChangeable();
        List<Edit> cuts = new ArrayList<>();
        int start = -1;
        int end = -1;
        for (Toml.Statement statement : toml.statements()) {
            if (statement.header()) {
                if (start >= 0) {
                    cuts.add(cut(start, end));
                    start = -1;
                }
                if (isOurs(statement.path())) {
                    start = statement.start();
                    end = statement.end();
                }
            } else if (start >= 0) {
                end = statement.end();
            }
        }
        if (start >= 0) {
            cuts.add(cut(start, end));
        }
        return apply(cuts);
    }

    /** Takes a table's lines out, with the empty line before it. */
    private Edit cut(int start, int end) {
        if (start > 0) {
            int previous = text.lastIndexOf('\n', start - 2) + 1;
            if (text.substring(previous, start).isBlank()) {
                return new Edit(previous, end, "");
            }
        }
        return new Edit(start, end, "");
    }

    /**
     * No comments (the person may have written what the lines around them mean), {@code mcp_servers} can take a table of
     * ours, and everything about ours stands in tables of its own.
     */
    private void mustBeChangeable() {
        if (toml.comments()) {
            throw new ByHand("it has comments");
        }
        for (Toml.Statement statement : toml.statements()) {
            boolean list = statement.array()
                    && (statement.path().equals(List.of(SERVERS)) || isOurs(statement.path()));
            boolean oneValue = !statement.header() && statement.path().equals(List.of(SERVERS));
            if (list || oneValue || writtenOutsideItsTable(statement)) {
                throw ByHand.writtenAnotherWay();
            }
        }
    }

    private String apply(List<Edit> edits) {
        StringBuilder out = new StringBuilder(text);
        edits.stream().sorted(Comparator.comparingInt(Edit::start).reversed())
                .forEach(e -> out.replace(e.start(), e.end(), e.with()));
        return readable(out.toString());
    }

    /** {@code edited} when it still reads as TOML: the setup never writes a file it couldn't read itself. */
    private static String readable(String edited) {
        try {
            Toml.read(edited);
        } catch (IllegalArgumentException e) {
            throw ByHand.writtenAnotherWay();
        }
        return edited;
    }
}

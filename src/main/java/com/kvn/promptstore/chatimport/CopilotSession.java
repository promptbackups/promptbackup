package com.kvn.promptstore.chatimport;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads one GitHub Copilot chat session that VS Code keeps on disk into the requests a person sent and Copilot's
 * answers, as VS Code last showed them. Two formats: {@code <sessionId>.json}, a snapshot (VS Code 1.99 to 1.108, still
 * there for chats not opened since), and {@code <sessionId>.jsonl}, a log (1.109 on) whose first line is a snapshot
 * (kind 0) and whose later lines set (1), push onto a list (2, cut to {@code i} first when given) or delete (3) one part
 * of it, replayed the way VS Code replays it ({@code objectMutationLog.ts}). A later snapshot starts again; a last
 * line VS Code was still writing is left out; a log that can't be replayed is damaged.
 *
 * <p>An answer is the text of its parts: Markdown, and inline references written the way VS Code copies them. Tool
 * calls, file edits, thinking and the like stay out (where one stood between two pieces of text, they are kept apart
 * by a blank line); parts of a kind PromptBackup doesn't know are counted and left out. Turns VS Code no longer shows
 * are left out: undone ones (an answer undone after one of its checkpoints keeps what comes before it, as VS Code
 * shows it), hidden ones and ones without a message; the unsent draft and queued requests aren't turns at all.
 *
 * <p>The file is read as a stream and what the import never uses (the draft, queued requests, attachments, tool
 * results, file edits, result metadata but the model) is skipped as it is read, so a session of many megabytes costs
 * little memory. A session in a format this doesn't know (a newer version, another shape) is reported, never guessed
 * at.
 */
final class CopilotSession {

    /** Why a session can't be imported. */
    enum Problem {
        /** Not a session as PromptBackup knows them: another shape, or a newer version or log record. */
        UNKNOWN_FORMAT,
        /** Not valid JSON, or a log that can't be replayed. */
        DAMAGED,
        /** No content at all. */
        EMPTY
    }

    /**
     * One request and Copilot's answer ({@code response} null when there is no text). {@code at}: when it was sent
     * (else the best time there is); {@code end}: when the answer was finished, if VS Code says; {@code inProgress}:
     * the answer hadn't finished when the file was written.
     */
    record Turn(String requestId, String prompt, String response, String model, Instant at, Instant end,
            boolean inProgress) {
    }

    /**
     * A session's turns in order, its id and title, the folder an Agents window chat worked in ({@code
     * workingDirectory}, a URI or path; null for others), how many answer parts were of a kind PromptBackup doesn't
     * know and whether the log's last line was cut short (VS Code was still writing it).
     */
    record Session(String id, String title, String workingDirectory, List<Turn> turns, int unknownParts,
            boolean cutShort) {
    }

    /** A session, or why there is none. */
    record Read(Session session, Problem problem) {

        static Read failed(Problem problem) {
            return new Read(null, problem);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final Instant LATEST = Instant.parse("3000-01-01T00:00:00Z");

    /** Parts without text: they sit inside text (a code block, a checkpoint) and don't part it. */
    private static final Set<String> IN_TEXT = Set.of("codeblockUri", "undoStop", "textEditGroup",
            "notebookEditGroup", "autoModeResolution", "progressMessage", "mcpServersStarting",
            "mcpServersStartingSlow", "mcpAuthenticationRequired", "disabledClaudeHooks", "voiceProgress");
    /** Parts VS Code draws apart from the text, left out of the answer. */
    private static final Set<String> APART = Set.of("toolInvocation", "toolInvocationSerialized", "thinking",
            "confirmation", "warning", "info", "command", "progressTask", "progressTaskSerialized", "systemNotification",
            "elicitation2", "elicitationSerialized", "multiDiffData", "pullRequest", "treeData", "extensions",
            "questionCarousel", "planReview", "workspaceEdit", "externalEdit", "hook");

    /** Skipped while reading: the session's draft, queued requests, its repository data and cost. */
    private static final Set<String> SESSION_UNUSED = Set.of("inputState", "pendingRequests", "repoData",
            "sessionCostInfo");
    /** Skipped while reading, of each request: attachments, references, tokens and other bookkeeping. */
    private static final Set<String> REQUEST_UNUSED = Set.of("variableData", "contentReferences", "codeCitations",
            "usedContext", "editedFileEvents", "followups", "responseMarkdownInfo", "promptTokenDetails",
            "latestModelCall", "contextUsage", "modelTotals", "artifactRequest", "modelConfiguration",
            "agentHostMetadata", "agent");
    /** Skipped while reading, of each answer part: tool input and output, file edits, diffs and file trees. */
    private static final Set<String> PART_UNUSED = Set.of("resultDetails", "toolSpecificData", "edits",
            "multiDiffData", "treeData");

    private CopilotSession() {
    }

    /** A session file (named {@code <sessionId>.json} or {@code .jsonl}) last changed {@code modified}. */
    static Read read(Path file, String name, Instant modified) throws IOException {
        long size = Files.size(file);
        boolean bom;
        long lastNewline;
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            byte[] head = new byte[(int) Math.min(3, size)];
            raf.readFully(head);
            bom = isBom(head, head.length);
            lastNewline = lastNewline(raf, size, bom ? 3 : 0);
        }
        int skip = bom ? 3 : 0;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 64 * 1024)) {
            in.skipNBytes(skip);
            return read(in, name, modified, size - skip, lastNewline < 0 ? -1 : lastNewline - skip);
        }
    }

    /** The same, from the file's bytes. */
    static Read read(byte[] bytes, String name, Instant modified) {
        int skip = isBom(bytes, bytes.length) ? 3 : 0;
        long lastNewline = -1;
        for (int i = bytes.length - 1; i >= skip; i--) {
            if (bytes[i] == '\n') {
                lastNewline = i - skip;
                break;
            }
        }
        try {
            return read(new ByteArrayInputStream(bytes, skip, bytes.length - skip), name, modified, bytes.length - skip,
                    lastNewline);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * {@code length}: the bytes after a byte-order mark; {@code lastNewline}: where among them the last line break is
     * (-1 for none).
     */
    private static Read read(InputStream in, String name, Instant modified, long length, long lastNewline)
            throws IOException {
        String lower = name.toLowerCase(Locale.ROOT);
        String id = name.substring(0, name.lastIndexOf('.') < 0 ? name.length() : name.lastIndexOf('.'));
        try {
            if (lower.endsWith(".jsonl")) {
                return replay(in, id, modified, length, lastNewline);
            }
            if (lower.endsWith(".json")) {
                return snapshot(in, id, modified);
            }
            return Read.failed(Problem.UNKNOWN_FORMAT);
        } catch (JacksonIOException e) {
            throw new IOException(e.getMessage(), e.getCause());
        }
    }

    // ---------------------------------------------------------------- the two formats

    private static Read snapshot(InputStream in, String id, Instant modified) {
        try (JsonParser p = JSON.createParser(in)) {
            JsonToken first = p.nextToken();
            if (first == null) {
                return Read.failed(Problem.EMPTY);
            }
            JsonNode root = first == JsonToken.START_OBJECT ? tree(p, new ArrayList<>()) : tree(p, null);
            if (p.nextToken() != null) {
                return Read.failed(Problem.DAMAGED); // more after the session: not what VS Code writes
            }
            return root instanceof ObjectNode session ? session(session, id, modified, false)
                    : Read.failed(Problem.UNKNOWN_FORMAT);
        } catch (JacksonIOException e) {
            throw e;
        } catch (JacksonException | Damaged e) {
            return Read.failed(Problem.DAMAGED);
        }
    }

    private static Read replay(InputStream in, String id, Instant modified, long length, long lastNewline) {
        ObjectNode state = null;
        boolean any = false;
        boolean cutShort = false;
        try (JsonParser p = JSON.createParser(in)) {
            while (true) {
                try {
                    JsonToken start = p.nextToken();
                    if (start == null) {
                        break;
                    }
                    any = true;
                    Entry entry = entry(p, start);
                    if (entry.kind > 3) {
                        return Read.failed(Problem.UNKNOWN_FORMAT); // a newer VS Code's record
                    }
                    if (entry.kind == 0) {
                        if (!entry.hasValue) {
                            state = null;
                        } else if (!(entry.value instanceof ObjectNode snapshot) || version(snapshot) == null) {
                            return Read.failed(Problem.UNKNOWN_FORMAT);
                        } else {
                            state = snapshot;
                        }
                        continue;
                    }
                    if (state == null) {
                        throw new Damaged(); // VS Code: "Log file is missing an initial entry"
                    }
                    if (entry.skipped) {
                        continue; // a change to something the import never reads
                    }
                    if (entry.kind == 2) {
                        push(state, entry.path, entry.hasValue ? entry.value : null, entry.index);
                    } else {
                        set(state, entry.path, entry.kind == 1 && entry.hasValue ? entry.value : null);
                    }
                } catch (JacksonIOException e) {
                    throw e;
                } catch (JacksonException e) {
                    // half a line at the very end: VS Code was writing it when the file was copied
                    boolean lastLine = length > 0 && lastNewline != length - 1 && offset(e) > lastNewline;
                    if (!lastLine) {
                        return Read.failed(Problem.DAMAGED);
                    }
                    cutShort = true;
                    break;
                }
            }
        } catch (JacksonIOException e) {
            throw e;
        } catch (Damaged e) {
            return Read.failed(Problem.DAMAGED);
        }
        if (!any) {
            return Read.failed(Problem.EMPTY);
        }
        if (state == null) {
            return Read.failed(Problem.DAMAGED);
        }
        return session(state, id, modified, cutShort);
    }

    private static long offset(JacksonException e) {
        TokenStreamLocation at = e.getLocation();
        return at == null ? -1 : Math.max(at.getByteOffset(), at.getCharOffset());
    }

    /** One line of a log: its kind, the path it changes ({@code k}), the value ({@code v}) and the cut ({@code i}). */
    private record Entry(int kind, List<Object> path, JsonNode value, boolean hasValue, Integer index,
            boolean skipped) {
    }

    private static Entry entry(JsonParser p, JsonToken start) {
        if (start != JsonToken.START_OBJECT) {
            throw new Damaged();
        }
        Long kind = null;
        boolean badKind = false;
        List<Object> path = null;
        boolean badPath = false;
        JsonNode value = null;
        boolean hasValue = false;
        boolean skipped = false;
        Long index = null;
        boolean badIndex = false;
        while (p.nextToken() == JsonToken.PROPERTY_NAME) {
            String name = p.currentName();
            JsonToken token = p.nextToken();
            switch (name) {
                case "kind" -> {
                    if (token == JsonToken.VALUE_NUMBER_INT && p.getNumberType() != JsonParser.NumberType.BIG_INTEGER) {
                        kind = p.getLongValue();
                    } else {
                        badKind = true;
                        p.skipChildren();
                    }
                }
                case "k" -> {
                    path = path(p, token);
                    badPath = path == null;
                }
                case "v" -> {
                    hasValue = true;
                    // where the value goes decides what of it is kept; VS Code writes kind and k before v
                    List<Object> at = kind == null ? null : kind == 0 ? new ArrayList<>()
                            : path == null ? null : new ArrayList<>(path);
                    if (at != null && kind != 0 && unused(at)) {
                        skipped = true;
                        p.skipChildren();
                    } else {
                        value = tree(p, at);
                    }
                }
                case "i" -> {
                    if (token == JsonToken.VALUE_NUMBER_INT && p.getNumberType() != JsonParser.NumberType.BIG_INTEGER) {
                        index = p.getLongValue();
                    } else {
                        badIndex = true;
                        p.skipChildren();
                    }
                }
                default -> p.skipChildren();
            }
        }
        if (kind == null || badKind || kind < 0) {
            throw new Damaged();
        }
        if (kind > 3) {
            return new Entry(4, null, null, false, null, true);
        }
        if (kind == 0) {
            return new Entry(0, List.of(), value, hasValue, null, false);
        }
        if (path == null || badPath || badIndex || index != null && (index < 0 || index > Integer.MAX_VALUE)) {
            throw new Damaged();
        }
        return new Entry(kind.intValue(), path, value, hasValue, index == null ? null : index.intValue(),
                skipped || unused(path));
    }

    /** A log line's path: names and list positions; null when it holds anything else. */
    private static List<Object> path(JsonParser p, JsonToken token) {
        if (token != JsonToken.START_ARRAY) {
            p.skipChildren();
            return null;
        }
        List<Object> path = new ArrayList<>();
        boolean bad = false;
        JsonToken part;
        while ((part = p.nextToken()) != JsonToken.END_ARRAY) {
            if (part == null) {
                throw new Damaged();
            }
            if (part == JsonToken.VALUE_STRING) {
                path.add(p.getString());
            } else if (part == JsonToken.VALUE_NUMBER_INT && p.getNumberType() == JsonParser.NumberType.INT
                    && p.getIntValue() >= 0) {
                path.add(p.getIntValue());
            } else {
                bad = true;
                p.skipChildren();
            }
        }
        return bad ? null : path;
    }

    /** Whether the path is, or lies inside, something the import never reads (see the sets above). */
    private static boolean unused(List<Object> path) {
        for (int n = 1; n <= path.size(); n++) {
            if (skipped(path.subList(0, n))) {
                return true;
            }
        }
        return false;
    }

    /** Whether this very path is skipped while reading (its parents aren't). */
    private static boolean skipped(List<Object> path) {
        int n = path.size();
        if (n == 1) {
            return SESSION_UNUSED.contains(path.get(0));
        }
        if (n < 3 || !"requests".equals(path.get(0)) || !(path.get(1) instanceof Integer)) {
            return false;
        }
        Object field = path.get(2);
        return switch (n) {
            case 3 -> REQUEST_UNUSED.contains(field);
            case 4 -> "message".equals(field) && "parts".equals(path.get(3));
            case 5 -> "result".equals(field) && "metadata".equals(path.get(3)) && !"resolvedModel".equals(path.get(4))
                    || "response".equals(field) && path.get(3) instanceof Integer && PART_UNUSED.contains(path.get(4));
            default -> false;
        };
    }

    /**
     * The value the parser is at, as a tree; {@code path}: where it sits in the session, so what the import never
     * reads is skipped unread (null: keep everything).
     */
    private static JsonNode tree(JsonParser p, List<Object> path) {
        JsonToken token = p.currentToken();
        if (token == null) {
            throw new Damaged();
        }
        switch (token) {
            case START_OBJECT -> {
                ObjectNode object = NODES.objectNode();
                JsonToken next;
                while ((next = p.nextToken()) == JsonToken.PROPERTY_NAME) {
                    String name = p.currentName();
                    p.nextToken();
                    if (path == null) {
                        object.set(name, tree(p, null));
                        continue;
                    }
                    path.add(name);
                    if (skipped(path)) {
                        p.skipChildren();
                    } else {
                        object.set(name, tree(p, path));
                    }
                    path.removeLast();
                }
                if (next != JsonToken.END_OBJECT) {
                    throw new Damaged();
                }
                return object;
            }
            case START_ARRAY -> {
                ArrayNode array = NODES.arrayNode();
                int index = 0;
                JsonToken next;
                while ((next = p.nextToken()) != JsonToken.END_ARRAY) {
                    if (next == null) {
                        throw new Damaged();
                    }
                    if (path == null) {
                        array.add(tree(p, null));
                        continue;
                    }
                    path.add(index++);
                    array.add(tree(p, path));
                    path.removeLast();
                }
                return array;
            }
            case VALUE_STRING -> {
                return NODES.stringNode(p.getString());
            }
            case VALUE_NUMBER_INT -> {
                return p.getNumberType() == JsonParser.NumberType.BIG_INTEGER
                        ? NODES.numberNode(p.getBigIntegerValue()) : NODES.numberNode(p.getLongValue());
            }
            case VALUE_NUMBER_FLOAT -> {
                return NODES.numberNode(p.getDoubleValue());
            }
            case VALUE_TRUE -> {
                return NODES.booleanNode(true);
            }
            case VALUE_FALSE -> {
                return NODES.booleanNode(false);
            }
            case VALUE_NULL -> {
                return NODES.nullNode();
            }
            default -> throw new Damaged();
        }
    }

    // ---------------------------------------------------------------- replaying a log, as VS Code does

    /** Sets (or, for null, deletes) what {@code path} names; an empty path changes nothing. */
    private static void set(ObjectNode state, List<Object> path, JsonNode value) {
        if (path.isEmpty()) {
            return;
        }
        JsonNode parent = parent(state, path);
        Object last = path.getLast();
        if (parent instanceof ObjectNode object) {
            if (value == null) {
                object.remove(last.toString());
            } else {
                object.set(last.toString(), value);
            }
            return;
        }
        ArrayNode array = (ArrayNode) parent;
        Integer at = position(last);
        if (at == null || at > array.size()) {
            throw new Damaged();
        }
        if (value == null) {
            if (at < array.size()) {
                array.set(at, NODES.nullNode());
            }
        } else if (at == array.size()) {
            array.add(value);
        } else {
            array.set(at, value);
        }
    }

    /** Cuts the list at {@code path} to {@code cut} items when given, then adds {@code values}' items. */
    private static void push(ObjectNode state, List<Object> path, JsonNode values, Integer cut) {
        if (path.isEmpty()) {
            throw new Damaged();
        }
        JsonNode parent = parent(state, path);
        Object last = path.getLast();
        JsonNode existing = child(parent, last);
        ArrayNode list;
        if (existing == null || existing.isNull()) {
            list = NODES.arrayNode();
        } else if (existing instanceof ArrayNode array) {
            list = array;
        } else {
            throw new Damaged();
        }
        if (cut != null) {
            if (cut > list.size()) {
                throw new Damaged();
            }
            while (list.size() > cut) {
                list.remove(list.size() - 1);
            }
        }
        if (values != null && !values.isNull()) {
            if (!(values instanceof ArrayNode added)) {
                throw new Damaged();
            }
            list.addAll(added);
        }
        if (existing != list) {
            set(state, path, list);
        }
    }

    /** What holds the last part of {@code path}: an object or a list, else the log is damaged. */
    private static JsonNode parent(ObjectNode state, List<Object> path) {
        JsonNode node = state;
        for (int i = 0; i < path.size() - 1; i++) {
            node = child(node, path.get(i));
            if (node == null || !node.isContainer()) {
                throw new Damaged();
            }
        }
        return node;
    }

    private static JsonNode child(JsonNode node, Object key) {
        if (node instanceof ObjectNode object) {
            return object.get(key.toString());
        }
        Integer at = position(key);
        return node instanceof ArrayNode array && at != null && at < array.size() ? array.get(at) : null;
    }

    private static Integer position(Object key) {
        if (key instanceof Integer n) {
            return n;
        }
        if (key instanceof String s && s.matches("0|[1-9]\\d{0,8}")) {
            return Integer.valueOf(s);
        }
        return null;
    }

    // ---------------------------------------------------------------- from the session to its turns

    /** 1, 2 or 3 (no version is 1); null for another, newer or not, which isn't guessed at. */
    private static Integer version(ObjectNode session) {
        JsonNode version = session.get("version");
        if (version == null) {
            return 1;
        }
        if (version.isIntegralNumber() && (version.asLong() == 2 || version.asLong() == 3)) {
            return (int) version.asLong();
        }
        return null;
    }

    private static Read session(ObjectNode state, String fileId, Instant modified, boolean cutShort) {
        Integer version = version(state);
        if (version == null || !(state.get("requests") instanceof ArrayNode requests)) {
            return Read.failed(Problem.UNKNOWN_FORMAT);
        }
        String id = text(state.get("sessionId"));
        String title = text(state.get(version == 3 ? "customTitle" : version == 2 ? "computedTitle" : "-"));
        Instant created = time(state.get("creationDate"));
        int[] unknownParts = {0};
        List<Turn> turns = new ArrayList<>();
        for (JsonNode request : requests) {
            Turn turn = turn(request, created != null ? created : modified, unknownParts);
            if (turn != null) {
                turns.add(turn);
            }
        }
        return new Read(new Session(id != null ? id : fileId, title, text(state.get("workingDirectory")),
                List.copyOf(turns), unknownParts[0], cutShort), null);
    }

    private static Turn turn(JsonNode node, Instant fallback, int[] unknownParts) {
        if (!(node instanceof ObjectNode request) || flag(request, "hiddenFromTranscript")
                || flag(request, "requestHiddenFromTranscript") || flag(request, "isHidden")) {
            return null;
        }
        String undoneAfter = null;
        JsonNode removed = request.get("shouldBeRemovedOnSend");
        if (removed != null && (removed.isObject() || removed.isBoolean() && removed.booleanValue())) {
            undoneAfter = text(removed.get("afterUndoStop"));
            if (undoneAfter == null) {
                return null; // undone: VS Code shows it greyed and drops it with the next request
            }
        }
        JsonNode message = request.get("message");
        String prompt = message == null ? null : message.isString() ? message.stringValue()
                : message.path("text").isString() ? message.get("text").stringValue() : null;
        if (prompt == null || prompt.isBlank()) {
            return null;
        }
        List<JsonNode> parts = new ArrayList<>();
        JsonNode response = request.get("response");
        if (response != null && response.isString()) {
            parts.add(response);
        } else if (response instanceof ArrayNode list) {
            list.forEach(parts::add);
        }
        if (undoneAfter != null) {
            parts = before(parts, undoneAfter);
        }
        Answer answer = new Answer();
        parts.forEach(answer::part);
        unknownParts[0] += answer.unknown;
        JsonNode result = request.path("result");
        String model = firstOf(text(result.path("metadata").get("resolvedModel")), modelId(text(request.get("modelId"))),
                displayName(text(result.get("details"))));
        JsonNode state = request.path("modelState");
        Instant end = time(state.get("completedAt"));
        Instant at = firstOf(time(request.get("timestamp")), time(request.get("responseTimestamp")), end, fallback);
        long value = state.path("value").isIntegralNumber() ? state.path("value").asLong() : -1;
        return new Turn(text(request.get("requestId")), prompt, answer.text(), model, at, end, value == 0 || value == 4);
    }

    /** The parts VS Code still shows of an answer undone after checkpoint {@code stop} ({@code ResponseView}). */
    private static List<JsonNode> before(List<JsonNode> parts, String stop) {
        int at = -1;
        for (int i = 0; i < parts.size(); i++) {
            if ("undoStop".equals(kind(parts.get(i))) && stop.equals(text(parts.get(i).get("id")))) {
                at = i;
                break;
            }
        }
        if (at < 0) {
            return parts;
        }
        // a checkpoint comes before a code block's file, which the fence in the text before it opens
        if (at + 1 < parts.size() && "codeblockUri".equals(kind(parts.get(at + 1)))
                && !flag(parts.get(at + 1), "isStandalone") && at > 0 && markdown(parts.get(at - 1)) != null) {
            at--;
        }
        return parts.subList(0, at);
    }

    /** An answer's text, part by part. */
    private static final class Answer {

        private final StringBuilder text = new StringBuilder();
        private boolean apart;
        int unknown;

        void part(JsonNode part) {
            String markdown = markdown(part);
            if (markdown != null) {
                add(markdown);
                return;
            }
            String kind = kind(part);
            if (kind == null) {
                if (part.isObject() && !part.has("kind")) {
                    apart = true; // a file tree, the only part without a kind that isn't text
                } else {
                    unknown++;
                    apart = true;
                }
            } else if ("inlineReference".equals(kind)) {
                add(reference(part.get("inlineReference")));
            } else if ("clearToPreviousToolInvocation".equals(kind)) {
                text.setLength(0); // what came before was taken back
                apart = false;
            } else if (APART.contains(kind)) {
                apart = true;
            } else if (!IN_TEXT.contains(kind)) {
                unknown++;
                apart = true;
            }
        }

        private void add(String piece) {
            if (piece == null || piece.isEmpty()) {
                return;
            }
            if (apart && !text.isEmpty()) {
                text.append(text.toString().endsWith("\n\n") ? "" : text.charAt(text.length() - 1) == '\n' ? "\n"
                        : "\n\n");
            }
            apart = false;
            text.append(piece);
        }

        String text() {
            return text.isEmpty() ? null : text.toString();
        }
    }

    /** The text of a Markdown part (an object with a string value and no kind, a string, or the older kinds). */
    private static String markdown(JsonNode part) {
        if (part.isString()) {
            return part.stringValue();
        }
        if (!part.isObject()) {
            return null;
        }
        String kind = kind(part);
        if (kind == null && !part.has("kind")) {
            return part.path("value").isString() ? part.get("value").stringValue() : null;
        }
        if ("markdownContent".equals(kind) || "markdownVuln".equals(kind)) {
            JsonNode content = part.path("content");
            return content.isString() ? content.stringValue()
                    : content.path("value").isString() ? content.get("value").stringValue() : "";
        }
        return null;
    }

    /**
     * An inline reference as VS Code copies it: a web address as it is, a file as {@code `auth.ts`} (with
     * {@code :12} or {@code :12-20} for lines), a symbol as {@code `AuthService`}.
     */
    private static String reference(JsonNode reference) {
        if (reference == null) {
            return null;
        }
        if (reference.isString()) {
            String uri = reference.stringValue();
            return uri.matches("(?i)https?://.*") ? uri : code(basename(uri));
        }
        if (reference.get("uri") instanceof ObjectNode uri) {
            return uri(uri, reference.get("range"));
        }
        if (reference.path("name").isString()) {
            return code(reference.get("name").stringValue());
        }
        return reference.isObject() ? uri(reference, null) : null;
    }

    private static String uri(JsonNode uri, JsonNode range) {
        String scheme = text(uri.get("scheme"));
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            String external = text(uri.get("external"));
            if (external != null) {
                return external;
            }
            String query = text(uri.get("query"));
            String fragment = text(uri.get("fragment"));
            return scheme + "://" + nonNull(text(uri.get("authority"))) + nonNull(text(uri.get("path")))
                    + (query == null ? "" : "?" + query) + (fragment == null ? "" : "#" + fragment);
        }
        String path = text(uri.get("path"));
        if (path == null) {
            return null;
        }
        String lines = "";
        if (range != null && range.path("startLineNumber").isIntegralNumber()) {
            long start = range.get("startLineNumber").asLong();
            long end = range.path("endLineNumber").isIntegralNumber() ? range.get("endLineNumber").asLong() : start;
            lines = start == end ? ":" + start : ":" + start + "-" + end;
        }
        return code(basename(path) + lines);
    }

    private static String basename(String path) {
        String trimmed = path.replaceAll("/+$", "");
        return trimmed.substring(trimmed.lastIndexOf('/') + 1);
    }

    /** Text as inline code: between more backticks than it holds in a row, spaced when it starts or ends with one. */
    private static String code(String text) {
        int longest = 0;
        int run = 0;
        for (int i = 0; i < text.length(); i++) {
            run = text.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(longest + 1);
        String pad = text.startsWith("`") || text.endsWith("`") ? " " : "";
        return fence + pad + text + pad + fence;
    }

    /** "copilot/gpt-4.1" is GitHub's gpt-4.1; another maker's id stays as it is. */
    private static String modelId(String id) {
        if (id == null || !id.toLowerCase(Locale.ROOT).startsWith("copilot/")) {
            return id;
        }
        String model = id.substring("copilot/".length());
        return model.isBlank() ? null : model;
    }

    /** "GPT-4.1 • 1x" (the model's name and its rate) is the model GPT-4.1. */
    private static String displayName(String details) {
        if (details == null) {
            return null;
        }
        int dot = details.indexOf(" \u2022 ");
        String name = (dot < 0 ? details : details.substring(0, dot)).strip();
        return name.isEmpty() ? null : name;
    }

    private static String kind(JsonNode part) {
        JsonNode kind = part.isObject() ? part.get("kind") : null;
        return kind != null && kind.isString() ? kind.stringValue() : null;
    }

    private static boolean flag(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value != null && value.isBoolean() && value.booleanValue();
    }

    /** A string that isn't blank, as it is; null for anything else. */
    private static String text(JsonNode node) {
        return node != null && node.isString() && !node.stringValue().isBlank() ? node.stringValue() : null;
    }

    /** A time in milliseconds since 1970 that can be one; null otherwise. */
    private static Instant time(JsonNode node) {
        if (node == null || !node.isNumber() || node.asLong() <= 0) {
            return null;
        }
        Instant at = Instant.ofEpochMilli(node.asLong());
        return at.isAfter(LATEST) ? null : at;
    }

    @SafeVarargs
    private static <T> T firstOf(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String nonNull(String text) {
        return text == null ? "" : text;
    }

    private static boolean isBom(byte[] bytes, int length) {
        return length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf;
    }

    /** Where the file's last line break is, from its start; -1 when there is none after {@code from}. */
    private static long lastNewline(RandomAccessFile file, long size, long from) throws IOException {
        byte[] chunk = new byte[64 * 1024];
        long end = size;
        while (end > from) {
            int n = (int) Math.min(chunk.length, end - from);
            file.seek(end - n);
            file.readFully(chunk, 0, n);
            for (int i = n - 1; i >= 0; i--) {
                if (chunk[i] == '\n') {
                    return end - n + i;
                }
            }
            end -= n;
        }
        return -1;
    }

    /** A session that can't be read as VS Code would read it. */
    private static final class Damaged extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Damaged() {
            super(null, null, false, false);
        }
    }
}

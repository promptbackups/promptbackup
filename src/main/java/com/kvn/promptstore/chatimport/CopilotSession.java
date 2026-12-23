package com.kvn.promptstore.chatimport;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.UnexpectedEndOfInputException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads one GitHub Copilot chat session that VS Code keeps on disk into the requests sent and Copilot's answers, as
 * VS Code last showed them. Two formats: {@code <sessionId>.json}, a snapshot (VS Code 1.99 to 1.108, still there for
 * chats not opened since), and {@code <sessionId>.jsonl}, a log (1.109 on) whose first line is a snapshot (kind 0) and
 * whose later lines set (1), push onto a list (2, cut to {@code i} first when given) or delete (3) one part of it,
 * replayed the way VS Code replays it ({@code objectMutationLog.ts}). A later snapshot starts again; a last line VS
 * Code was still writing is left out; a log that can't be replayed is damaged.
 *
 * <p>An answer is the text of its parts: Markdown, and inline references written the way VS Code copies them. Tool
 * calls, file edits, thinking and the like stay out (where one stood between two pieces of text, they are kept apart
 * by a blank line); parts of a kind PromptBackup doesn't know are counted and left out. Turns VS Code no longer shows
 * are left out: undone ones (an answer undone after one of its checkpoints keeps what comes before it, as VS Code
 * shows it), hidden ones and ones without a message; the unsent draft and queued requests aren't turns at all. A
 * request VS Code or an extension sent (not typed) is kept with its answer, and marked.
 *
 * <p>A file that ends partway through (VS Code was still writing it) keeps every request that is complete in it and
 * says it was cut short; a request whose answer was being written counts as still running. A snapshot cut short (a
 * .json file, or a log's first line) says it holds only part of the session ({@link Session#partial}), so that another
 * copy is read too and the two are {@link #merged}; with no whole request in it, it is damaged.
 *
 * <p>The file is read as a stream and only the fields the import uses are kept: everything else (the draft, queued
 * requests, attachments, tool input and output, file edits, result metadata but the model) is skipped as it is read,
 * so a session of many megabytes costs little memory. A session in a format this doesn't know (a newer version,
 * another shape) is reported, never guessed at; so is one with a single text, or one request and its answer together,
 * longer than {@link #MOST_CHARS}, or with more than {@link #MOST_KEPT} of what is kept in all (too large: the service
 * runs in 512 MB), or data nested deeper than PromptBackup reads (damaged).
 */
final class CopilotSession {

    /** Why a session can't be imported. */
    enum Problem {
        /** Not a session as PromptBackup knows them: another shape, or a newer version or log record. */
        UNKNOWN_FORMAT,
        /** Not valid JSON, a log that can't be replayed, or data nested too deeply to read. */
        DAMAGED,
        /** No content at all. */
        EMPTY,
        /** A text in it, or what is kept of it in all, is more than PromptBackup imports. */
        TOO_LARGE
    }

    /**
     * One request and Copilot's answer ({@code response} null when there is no text). {@code at}: when it was sent
     * (else the best time there is); {@code end}: when the answer was finished, if VS Code says. {@code running}: the
     * answer may still have been coming when the file was written (pending, or cancelled at about the time the file
     * was written, which is how VS Code before 1.109 wrote a request still running); {@code needsInput}: Copilot was
     * waiting for the person's answer; {@code typed}: false for a request VS Code or an extension sent; {@code
     * truncated}: VS Code shortened a text of it when it saved the file.
     */
    record Turn(String requestId, String prompt, String response, String model, Instant at, Instant end,
            boolean running, boolean needsInput, boolean typed, boolean truncated) {

        /** Neither still being answered nor waiting for the person. */
        boolean finished() {
            return !running && !needsInput;
        }
    }

    /**
     * A session's turns in order, its id and title, the folder an Agents window chat worked in ({@code
     * workingDirectory}, a URI or path; null for others), how many answer parts were of a kind PromptBackup doesn't
     * know and whether the file ends partway through (VS Code was still writing it); {@code partial}: it ends inside the
     * session's snapshot, so requests after the cut are unknown.
     */
    record Session(String id, String title, String workingDirectory, List<Turn> turns, int unknownParts,
            boolean cutShort, boolean partial) {
    }

    /** A session, or why there is none ({@code why}: in a few words, when there is more to say than the problem). */
    record Read(Session session, Problem problem, String why) {

        static Read failed(Problem problem) {
            return new Read(null, problem, null);
        }

        static Read failed(Problem problem, String why) {
            return new Read(null, problem, why);
        }
    }

    /**
     * The longest single text read, and the most one request and its answer (joined from its parts) hold together: a
     * chat is saved whole, so a longer one makes the session too large to import for now.
     */
    static final int MOST_CHARS = 50_000_000;
    /**
     * The most that is kept of a session, in characters (its requests and answers, and the little else read of it):
     * what the service's 512 MB can hold and save.
     */
    static final int MOST_KEPT = 100_000_000;
    /** What a kept object or list counts for towards {@link #MOST_KEPT}, besides its text. */
    private static final int NODE_COST = 64;
    /** How deeply data may nest anywhere in the file, skipped data included (skipping doesn't recurse). */
    static final int MOST_NESTING = 100_000;
    /** How deeply the data kept may nest (it is read recursively). */
    static final int KEPT_NESTING = 500;
    /** The longest title made from a first message. */
    static final int TITLE_MOST = 200;
    /** What VS Code puts in place of a text it had to shorten to save the session ({@code objectMutationLog.ts}). */
    static final String TRUNCATED = "[VS Code: value truncated for persistence";
    /** Marks, on a request kept while reading, that the file was cut while its answer was being written. */
    private static final String CUT = "promptbackupCut";
    /** A cancelled answer finished this close to the file's date may have been one still running. */
    static final Duration CANCELLED_NEAR = Duration.ofMinutes(5);

    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(MOST_CHARS)
                    .maxNestingDepth(MOST_NESTING).build())
            .build()).build();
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

    /** The only fields kept while reading, of the session, ... */
    private static final Set<String> SESSION_KEPT = Set.of("version", "sessionId", "creationDate", "customTitle",
            "computedTitle", "requests", "workingDirectory");
    /** ... of each request, ... */
    private static final Set<String> REQUEST_KEPT = Set.of("requestId", "message", "response", "result", "modelId",
            "modelState", "timestamp", "responseTimestamp", "hiddenFromTranscript", "requestHiddenFromTranscript",
            "isHidden", "shouldBeRemovedOnSend", "isSystemInitiated");
    /** ... of its message, its result and the result's metadata, ... */
    private static final Set<String> MESSAGE_KEPT = Set.of("text");
    private static final Set<String> RESULT_KEPT = Set.of("details", "metadata");
    private static final Set<String> METADATA_KEPT = Set.of("resolvedModel");
    /** ... and of each part of its answer. */
    private static final Set<String> PART_KEPT = Set.of("kind", "value", "content", "inlineReference", "id",
            "isStandalone", "resolved");
    /** The part fields that hold its text, when it is of a kind that has text of its own. */
    private static final Set<String> PART_TEXT = Set.of("value", "content");

    private CopilotSession() {
    }

    /** A session file (named {@code <sessionId>.json} or {@code .jsonl}) last changed {@code modified}. */
    static Read read(Path file, String name, Instant modified) throws IOException {
        return read(file, name, modified, MOST_KEPT);
    }

    /** The same, keeping at most {@code most} characters of it. */
    static Read read(Path file, String name, Instant modified, long most) throws IOException {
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
            return read(in, name, modified, size - skip, lastNewline < 0 ? -1 : lastNewline - skip, most);
        }
    }

    /** The same, from the file's bytes. */
    static Read read(byte[] bytes, String name, Instant modified) {
        return read(bytes, name, modified, MOST_KEPT);
    }

    static Read read(byte[] bytes, String name, Instant modified, long most) {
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
                    lastNewline, most);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * {@code length}: the bytes after a byte-order mark; {@code lastNewline}: where among them the last line break is
     * (-1 for none).
     */
    private static Read read(InputStream in, String name, Instant modified, long length, long lastNewline, long most)
            throws IOException {
        String lower = name.toLowerCase(Locale.ROOT);
        String id = name.substring(0, name.lastIndexOf('.') < 0 ? name.length() : name.lastIndexOf('.'));
        try {
            if (lower.endsWith(".jsonl")) {
                return replay(in, id, modified, length, lastNewline, most);
            }
            if (lower.endsWith(".json")) {
                return snapshot(in, id, modified, length, most);
            }
            return Read.failed(Problem.UNKNOWN_FORMAT);
        } catch (JacksonIOException e) {
            throw new IOException(e.getMessage(), e.getCause());
        } catch (TooMuch e) {
            return Read.failed(Problem.TOO_LARGE, e.why != null ? e.why
                    : "its requests and answers hold more than %,d characters in all".formatted(most));
        }
    }

    // ---------------------------------------------------------------- the two formats

    private static Read snapshot(InputStream in, String id, Instant modified, long length, long most) {
        Partial partial = new Partial(most);
        try (JsonParser p = JSON.createParser(in)) {
            JsonToken first = p.nextToken();
            if (first == null) {
                return Read.failed(Problem.EMPTY);
            }
            ObjectNode root = null;
            if (first == JsonToken.START_OBJECT) {
                root = (ObjectNode) tree(p, new ArrayList<>(), 0, partial);
                partial.closed = true;
            } else {
                p.skipChildren();
            }
            if (p.nextToken() != null) {
                return Read.failed(Problem.DAMAGED); // more after the session: not what VS Code writes
            }
            return root == null ? Read.failed(Problem.UNKNOWN_FORMAT) : session(root, id, modified, false);
        } catch (JacksonIOException e) {
            throw e;
        } catch (StreamConstraintsException e) {
            return beyond(e);
        } catch (JacksonException e) {
            boolean cut = !partial.closed && partial.top != null && endsEarly(e, length);
            return cut ? partial(session(salvage(null, partial), id, modified, true)) : Read.failed(Problem.DAMAGED);
        } catch (Damaged e) {
            return Read.failed(Problem.DAMAGED, e.why);
        }
    }

    private static Read replay(InputStream in, String id, Instant modified, long length, long lastNewline, long most) {
        ObjectNode state = null;
        boolean any = false;
        boolean cutShort = false;
        boolean cutInSnapshot = false;
        Partial partial = new Partial(most);
        // at least what the session holds as replayed so far: counted again when it passes recount
        long held = 0;
        long recount = most;
        try (JsonParser p = JSON.createParser(in)) {
            while (true) {
                try {
                    JsonToken start = p.nextToken();
                    if (start == null) {
                        break;
                    }
                    any = true;
                    partial.clear();
                    Entry entry = entry(p, start, partial);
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
                            held = partial.kept;
                        }
                        continue;
                    }
                    if (state == null) {
                        throw new Damaged(null); // VS Code: "Log file is missing an initial entry"
                    }
                    if (entry.skipped) {
                        continue; // a change to something the import never reads
                    }
                    if (entry.kind == 2) {
                        push(state, entry.path, entry.hasValue ? entry.value : null, entry.index);
                    } else {
                        set(state, entry.path, entry.kind == 1 && entry.hasValue ? entry.value : null);
                    }
                    held += partial.kept;
                    if (held > recount) { // lines replace as well as add
                        held = cost(state);
                        if (held > most) {
                            throw new TooMuch();
                        }
                        recount = Math.max(most, held + most / 8);
                    }
                } catch (JacksonIOException | StreamConstraintsException e) {
                    throw e;
                } catch (JacksonException e) {
                    // half a line at the very end: VS Code was writing it when the file was copied
                    boolean lastLine = length > 0 && lastNewline != length - 1 && offset(e) > lastNewline;
                    if (!lastLine) {
                        return Read.failed(Problem.DAMAGED);
                    }
                    cutShort = true;
                    cutInSnapshot = state == null; // the first line: nothing before it says what the session held
                    state = salvage(state, partial);
                    held += partial.kept;
                    break;
                }
            }
            if (!any) {
                return Read.failed(Problem.EMPTY);
            }
            if (state == null) {
                return Read.failed(Problem.DAMAGED);
            }
            if (held > most && cost(state) > most) {
                throw new TooMuch();
            }
            Read read = session(state, id, modified, cutShort);
            return cutInSnapshot ? partial(read) : read;
        } catch (JacksonIOException e) {
            throw e;
        } catch (StreamConstraintsException e) {
            return beyond(e);
        } catch (JacksonException e) {
            return Read.failed(Problem.DAMAGED);
        } catch (Damaged e) {
            return Read.failed(Problem.DAMAGED, e.why);
        }
    }

    /** A snapshot read only up to where the file ends: part of the session, or damaged with no request whole. */
    private static Read partial(Read read) {
        if (read.problem() != null) {
            return read;
        }
        Session s = read.session();
        return s.turns().isEmpty() ? Read.failed(Problem.DAMAGED, "cut short: VS Code was still writing it")
                : new Read(new Session(s.id(), s.title(), s.workingDirectory(), s.turns(), s.unknownParts(), true,
                        true), null, null);
    }

    /**
     * One session from the copies read of it, the one VS Code would show first, all but the last partial: every
     * request of any of them (by its id), the finished one where only one is, else the first copy's; in the order they
     * were sent. The id, title and folder are a whole copy's when there is one.
     */
    static Session merged(List<Session> copies) {
        if (copies.size() == 1) {
            return copies.getFirst();
        }
        Map<String, Turn> turns = new LinkedHashMap<>();
        int unknownParts = 0;
        for (Session copy : copies) {
            unknownParts = Math.max(unknownParts, copy.unknownParts());
            for (Turn turn : copy.turns()) {
                String key = turn.requestId() != null ? turn.requestId() : turn.at() + " " + turn.prompt();
                turns.merge(key, turn, (kept, other) -> !kept.finished() && other.finished() ? other : kept);
            }
        }
        Session best = copies.stream().filter(copy -> !copy.partial()).findFirst().orElse(copies.getFirst());
        return new Session(best.id(), firstOf(best.title(), copies.stream().map(Session::title)
                .filter(Objects::nonNull).findFirst().orElse(null)), best.workingDirectory(),
                turns.values().stream().sorted(Comparator.comparing(Turn::at)).toList(), unknownParts,
                copies.stream().anyMatch(Session::cutShort), best.partial());
    }

    /** A file past what is read: a text too long (too large for now) or data nested too deeply (damaged). */
    private static Read beyond(StreamConstraintsException e) {
        String message = String.valueOf(e.getMessage());
        if (message.contains("getMaxStringLength")) {
            return Read.failed(Problem.TOO_LARGE, "a text in it is longer than %,d characters".formatted(MOST_CHARS));
        }
        if (message.contains("getMaxNestingDepth")) {
            return Read.failed(Problem.DAMAGED, "its data is nested more than %,d levels deep".formatted(MOST_NESTING));
        }
        return Read.failed(Problem.DAMAGED);
    }

    /**
     * Whether a snapshot's error is the file ending partway: inside the structure or a string, or in the word or
     * number its last bytes started ({@code fals}, {@code 1.}).
     */
    private static boolean endsEarly(JacksonException e, long length) {
        return e instanceof UnexpectedEndOfInputException || offset(e) >= length - 5;
    }

    private static long offset(JacksonException e) {
        TokenStreamLocation at = e.getLocation();
        return at == null ? -1 : Math.max(at.getByteOffset(), at.getCharOffset());
    }

    /** One line of a log: its kind, the path it changes ({@code k}), the value ({@code v}) and the cut ({@code i}). */
    private record Entry(int kind, List<Object> path, JsonNode value, boolean hasValue, Integer index,
            boolean skipped) {
    }

    private static Entry entry(JsonParser p, JsonToken start, Partial partial) {
        if (start != JsonToken.START_OBJECT) {
            throw new Damaged(null);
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
                        partial.kind = kind;
                    } else {
                        badKind = true;
                        p.skipChildren();
                    }
                }
                case "k" -> {
                    path = path(p, token);
                    badPath = path == null;
                    partial.path = path;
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
                        value = tree(p, at, 0, partial);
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
            throw new Damaged(null);
        }
        if (kind > 3) {
            return new Entry(4, null, null, false, null, true);
        }
        if (kind == 0) {
            return new Entry(0, List.of(), value, hasValue, null, false);
        }
        if (path == null || badPath || badIndex || index != null && (index < 0 || index > Integer.MAX_VALUE)) {
            throw new Damaged(null);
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
                throw new Damaged(null);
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

    /** Whether this very path is skipped while reading (its parents aren't): a field not kept. */
    private static boolean skipped(List<Object> path) {
        int n = path.size();
        if (n == 1) {
            return !SESSION_KEPT.contains(path.get(0));
        }
        if (n < 3 || !"requests".equals(path.get(0)) || position(path.get(1)) == null) {
            return false;
        }
        Object field = path.get(2);
        return switch (n) {
            case 3 -> !REQUEST_KEPT.contains(field);
            case 4 -> "message".equals(field) && !MESSAGE_KEPT.contains(path.get(3))
                    || "result".equals(field) && !RESULT_KEPT.contains(path.get(3));
            case 5 -> "result".equals(field) && "metadata".equals(path.get(3)) && !METADATA_KEPT.contains(path.get(4))
                    || "response".equals(field) && position(path.get(3)) != null && !PART_KEPT.contains(path.get(4));
            default -> false;
        };
    }

    /**
     * The value the parser is at, as a tree; {@code path}: where it sits in the session, so what the import never
     * reads is skipped unread (null: keep everything); {@code depth}: how deep it is in what is kept.
     */
    private static JsonNode tree(JsonParser p, List<Object> path, int depth, Partial partial) {
        JsonToken token = p.currentToken();
        if (token == null) {
            throw new Damaged(null);
        }
        if (depth > KEPT_NESTING && (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY)) {
            throw new Damaged("its data is nested more than %,d levels deep".formatted(KEPT_NESTING));
        }
        switch (token) {
            case START_OBJECT -> {
                partial.count(NODE_COST);
                ObjectNode object = NODES.objectNode();
                if (depth == 0 && path != null && path.isEmpty()) {
                    partial.top = object;
                }
                JsonToken next;
                while ((next = p.nextToken()) == JsonToken.PROPERTY_NAME) {
                    String name = p.currentName();
                    p.nextToken();
                    if (path == null) {
                        object.set(name, tree(p, null, depth + 1, partial));
                        continue;
                    }
                    boolean unused = isPart(path) && PART_TEXT.contains(name) && !hasOwnText(object);
                    path.add(name);
                    if (unused || skipped(path)) {
                        p.skipChildren();
                    } else {
                        object.set(name, tree(p, path, depth + 1, partial));
                    }
                    path.removeLast();
                }
                if (next != JsonToken.END_OBJECT) {
                    throw new Damaged(null);
                }
                if (path != null && isPart(path) && !hasOwnText(object)) {
                    object.remove(PART_TEXT); // the kind came after them
                }
                return object;
            }
            case START_ARRAY -> {
                partial.count(NODE_COST);
                ArrayNode array = NODES.arrayNode();
                if (depth <= 1 && path != null && path.size() == 1 && "requests".equals(path.get(0))) {
                    partial.requests = array; // holds only the requests read whole, should the file end here
                }
                int index = 0;
                JsonToken next;
                while ((next = p.nextToken()) != JsonToken.END_ARRAY) {
                    if (next == null) {
                        throw new Damaged(null);
                    }
                    if (path == null) {
                        array.add(tree(p, null, depth + 1, partial));
                        continue;
                    }
                    path.add(index++);
                    array.add(tree(p, path, depth + 1, partial));
                    path.removeLast();
                }
                return array;
            }
            case VALUE_STRING -> {
                String text = p.getString();
                partial.count(text.length());
                return NODES.stringNode(text);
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
            default -> throw new Damaged(null);
        }
    }

    /** Whether the path is one part of an answer. */
    private static boolean isPart(List<Object> path) {
        return path.size() == 4 && "requests".equals(path.get(0)) && "response".equals(path.get(2));
    }

    /** Whether a part's value or content can be answer text: it can't with another kind (thinking, a tool call). */
    private static boolean hasOwnText(ObjectNode part) {
        String kind = kind(part);
        return kind == null || "markdownContent".equals(kind) || "markdownVuln".equals(kind);
    }

    /** What a kept tree counts for towards {@link #MOST_KEPT}, as it was counted while read. */
    private static long cost(JsonNode tree) {
        long cost = 0;
        Deque<JsonNode> left = new ArrayDeque<>(); // no recursion: a log can nest deeper than any one line
        left.push(tree);
        while (!left.isEmpty()) {
            JsonNode node = left.pop();
            if (node.isString()) {
                cost += node.stringValue().length();
            } else if (node.isContainer()) {
                cost += NODE_COST;
                node.forEach(left::push);
            }
        }
        return cost;
    }

    // ---------------------------------------------------------------- a file cut short

    /** What had been read of the snapshot or log line the file ends in the middle of. */
    private static final class Partial {

        Long kind;
        List<Object> path;
        ObjectNode top;
        ArrayNode requests;
        boolean closed;
        /** What is kept of the line (or the snapshot file) being read. */
        long kept;
        private final long most;

        Partial(long most) {
            this.most = most;
        }

        void count(long more) {
            kept += more;
            if (kept > most) {
                throw new TooMuch();
            }
        }

        void clear() {
            kept = 0;
            kind = null;
            path = null;
            top = null;
            requests = null;
        }
    }

    /**
     * The session with what the cut line adds that is complete: its whole requests (one already there is replaced).
     * A line that was writing into a request's answer adds nothing, and marks that request as not finished.
     */
    private static ObjectNode salvage(ObjectNode state, Partial cut) {
        ArrayNode complete = cut.requests != null ? cut.requests : NODES.arrayNode();
        if (state == null) {
            state = cut.top != null ? cut.top : NODES.objectNode();
            state.set("requests", complete);
            return state;
        }
        if (!(state.get("requests") instanceof ArrayNode requests)) {
            return state;
        }
        List<Object> path = cut.path;
        boolean snapshot = cut.kind != null && cut.kind == 0;
        if (snapshot || path != null && path.size() == 1 && "requests".equals(path.get(0))) {
            complete.forEach(request -> put(requests, request));
        } else if (path != null && path.size() >= 3 && "requests".equals(path.get(0))
                && "response".equals(path.get(2)) && child(requests, path.get(1)) instanceof ObjectNode writing) {
            writing.put(CUT, true);
        }
        return state;
    }

    /** Replaces the request with the same id, else adds it at the end. */
    private static void put(ArrayNode requests, JsonNode request) {
        String id = text(request.get("requestId"));
        for (int i = 0; id != null && i < requests.size(); i++) {
            if (id.equals(text(requests.get(i).get("requestId")))) {
                requests.set(i, request);
                return;
            }
        }
        requests.add(request);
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
            throw new Damaged(null);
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
            throw new Damaged(null);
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
            throw new Damaged(null);
        }
        if (cut != null) {
            if (cut > list.size()) {
                throw new Damaged(null);
            }
            while (list.size() > cut) {
                list.remove(list.size() - 1);
            }
        }
        if (values != null && !values.isNull()) {
            if (!(values instanceof ArrayNode added)) {
                throw new Damaged(null);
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
                throw new Damaged(null);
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
        Long number = version.isIntegralNumber() ? whole(version) : null;
        return number != null && (number == 2 || number == 3) ? number.intValue() : null;
    }

    private static Read session(ObjectNode state, String fileId, Instant modified, boolean cutShort) {
        Integer version = version(state);
        if (version == null || !(state.get("requests") instanceof ArrayNode requests)) {
            return Read.failed(Problem.UNKNOWN_FORMAT);
        }
        String id = saveable(text(state.get("sessionId"))); // else the file's name, which never holds one
        Instant created = time(state.get("creationDate"));
        int[] unknownParts = {0};
        List<Turn> turns = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            Turn turn = turn(requests.get(i), created != null ? created : modified, modified, unknownParts);
            requests.set(i, NODES.nullNode()); // the tree goes as the turns are made, so a text is held once
            if (turn != null) {
                turns.add(turn);
            }
        }
        // no title of its own (or one holding a null character, which can't be saved): the first line of the first
        // message the person typed (else of the first one), of a message that can be saved; a detail that can't be
        // saved is left out, so it never takes the session's chats with it
        String title = firstOf(saveable(text(state.get(version == 3 ? "customTitle"
                : version == 2 ? "computedTitle" : "-"))),
                Stream.concat(turns.stream().filter(Turn::typed), turns.stream().filter(turn -> !turn.typed()))
                        .map(turn -> firstLine(turn.prompt())).filter(line -> line != null && line.indexOf('\0') < 0)
                        .findFirst().orElse(null));
        return new Read(new Session(id != null ? id : fileId, title, saveable(text(state.get("workingDirectory"))),
                List.copyOf(turns), unknownParts[0], cutShort, false), null, null);
    }

    private static Turn turn(JsonNode node, Instant fallback, Instant modified, int[] unknownParts) {
        if (!(node instanceof ObjectNode request) || flag(request, "hiddenFromTranscript")
                || flag(request, "isHidden")) {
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
        if (prompt.length() + answer.length > MOST_CHARS) { // before the pieces are joined: the join needs the memory
            throw new TooMuch("a request and its answer hold more than %,d characters".formatted(MOST_CHARS));
        }
        JsonNode result = request.path("result");
        String model = firstOf(modelId(saveable(text(result.path("metadata").get("resolvedModel")))),
                modelId(saveable(text(request.get("modelId")))), displayName(saveable(text(result.get("details")))),
                saveable(answer.routedTo));
        JsonNode state = request.path("modelState");
        Instant end = time(state.get("completedAt"));
        Instant at = firstOf(time(request.get("timestamp")), time(request.get("responseTimestamp")), end, fallback);
        Long value = state.path("value").isIntegralNumber() ? whole(state.get("value")) : null;
        boolean running = flag(request, CUT) || value != null && (value == 0 || value == 2 && end != null
                && Duration.between(end, modified).abs().compareTo(CANCELLED_NEAR) <= 0);
        boolean needsInput = value != null && value == 4;
        // a request VS Code or an extension sent: VS Code shows its answer, the request itself is hidden or marked
        boolean typed = !flag(request, "requestHiddenFromTranscript") && !flag(request, "isSystemInitiated");
        String text = answer.text();
        boolean truncated = prompt.contains(TRUNCATED) || text != null && text.contains(TRUNCATED);
        return new Turn(text(request.get("requestId")), prompt, text, model, at, end, running, needsInput, typed,
                truncated);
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

    /** An answer's text, part by part, and the model Auto routed it to, if it says. */
    private static final class Answer {

        /** The text in pieces, joined once at the end: one piece is the file's own string, never copied. */
        private final List<String> pieces = new ArrayList<>();
        /** The characters in them. */
        long length;
        /** The last two characters so far. */
        private String end = "";
        private boolean apart;
        int unknown;
        String routedTo;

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
                pieces.clear(); // what came before was taken back
                length = 0;
                end = "";
                apart = false;
            } else if ("autoModeResolution".equals(kind)) {
                JsonNode resolved = part.path("resolved");
                String model = firstOf(CopilotSession.text(resolved.get("id")), CopilotSession.text(resolved.get("name")));
                routedTo = model != null ? model : routedTo; // Auto can route more than once: the last one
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
            if (apart && !pieces.isEmpty() && !end.equals("\n\n")) {
                append(end.endsWith("\n") ? "\n" : "\n\n");
            }
            apart = false;
            append(piece);
        }

        private void append(String piece) {
            pieces.add(piece);
            length += piece.length();
            String last = piece.length() > 1 ? piece.substring(piece.length() - 2) : end + piece;
            end = last.length() > 2 ? last.substring(last.length() - 2) : last;
        }

        String text() {
            return pieces.isEmpty() ? null : pieces.size() == 1 ? pieces.getFirst() : String.join("", pieces);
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
        Long start = range == null || !range.path("startLineNumber").isIntegralNumber() ? null
                : whole(range.get("startLineNumber"));
        if (start != null) {
            Long end = range.path("endLineNumber").isIntegralNumber() ? whole(range.get("endLineNumber")) : null;
            lines = end == null || end.equals(start) ? ":" + start : ":" + start + "-" + end;
        }
        return code(basename(path) + lines);
    }

    /** The last part of a path, without the slashes it may end with. */
    private static String basename(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(path.lastIndexOf('/', end - 1) + 1, end);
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

    /**
     * A model id VS Code wrote (chosen or resolved): "copilot/gpt-4.1" is GitHub's gpt-4.1; another maker's id stays as
     * it is; "auto" ("copilot/auto") names no model.
     */
    private static String modelId(String id) {
        if (id == null) {
            return null;
        }
        String model = id.toLowerCase(Locale.ROOT).startsWith("copilot/") ? id.substring("copilot/".length()) : id;
        return model.isBlank() || model.strip().equalsIgnoreCase("auto") ? null : model;
    }

    /** "GPT-4.1 • 1x" (the model's name and its rate) is the model GPT-4.1; "Auto" names none. */
    private static String displayName(String details) {
        if (details == null) {
            return null;
        }
        int dot = details.indexOf(" \u2022 ");
        String name = (dot < 0 ? details : details.substring(0, dot)).strip();
        return name.isEmpty() || name.equalsIgnoreCase("auto") ? null : name;
    }

    /** The first line of a message with something on it, as a title of at most {@link #TITLE_MOST} characters. */
    static String firstLine(String message) {
        int start = 0;
        while (start < message.length()) {
            int end = start;
            while (end < message.length() && message.charAt(end) != '\n' && message.charAt(end) != '\r') {
                end++;
            }
            String line = message.substring(start, Math.min(end, start + TITLE_MOST * 4)).strip();
            if (!line.isEmpty()) {
                if (line.length() <= TITLE_MOST) {
                    return line;
                }
                int cut = TITLE_MOST - 1;
                if (Character.isHighSurrogate(line.charAt(cut - 1))) {
                    cut--;
                }
                return line.substring(0, cut).stripTrailing() + "\u2026";
            }
            start = end + 1;
        }
        return null;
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

    /** A number as a whole number (a fraction cut off); null when it isn't one or is beyond what a long holds. */
    private static Long whole(JsonNode node) {
        if (node == null || !node.isNumber()) {
            return null;
        }
        try {
            if (node.isIntegralNumber()) {
                return node.canConvertToLong() ? node.asLong() : null;
            }
            double value = node.doubleValue();
            return Double.isFinite(value) && Math.abs(value) < 9.0e18 ? (long) value : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    /** A time in milliseconds since 1970 that can be one; null otherwise. */
    private static Instant time(JsonNode node) {
        Long millis = whole(node);
        if (millis == null || millis <= 0) {
            return null;
        }
        Instant at = Instant.ofEpochMilli(millis);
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

    /** The text, or null when it holds a null character (U+0000), which PostgreSQL can't keep in a text. */
    static String saveable(String text) {
        return text == null || text.indexOf('\0') >= 0 ? null : text;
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

    /** More of a session is kept than is taken ({@link #MOST_KEPT}, or {@code why}: what else is too long). */
    private static final class TooMuch extends RuntimeException {

        private static final long serialVersionUID = 1L;

        final String why;

        TooMuch() {
            this(null);
        }

        TooMuch(String why) {
            super(null, null, false, false);
            this.why = why;
        }
    }

    /** A session that can't be read as VS Code would read it ({@code why}: in a few words, when worth saying). */
    private static final class Damaged extends RuntimeException {

        private static final long serialVersionUID = 1L;

        final String why;

        Damaged(String why) {
            super(null, null, false, false);
            this.why = why;
        }
    }
}

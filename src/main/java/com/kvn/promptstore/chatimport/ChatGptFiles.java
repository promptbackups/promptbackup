package com.kvn.promptstore.chatimport;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import com.kvn.promptstore.web.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The files in a ChatGPT download besides its conversations: pictures, voice clips and documents, found only by the id
 * ChatGPT gives them (what a message's {@code asset_pointer} names after {@code sediment://} or
 * {@code file-service://}). Since 2026 each sits at the top of the .zip as {@code <id>.dat}; older downloads name it
 * {@code <id>-<original name>}, {@code <id>_<name>} or {@code <id>.<ext>}. Nothing else is matched: not the size, the
 * dimensions or the name, so a file without its id in its name (2025's {@code dalle-generations/<uuid>.webp}) is never
 * found. Two lists add names and the pictures ChatGPT made: {@code conversation_asset_file_names.json}
 * ({@code "<id>.dat": "<original name or path>"}) and {@code library_files.json}. Only the .zip's directory is read
 * here; a file's bytes are read when it is opened. Lists it can't read are left out, never fatal.
 */
final class ChatGptFiles {

    /**
     * A picture ChatGPT made, as {@code library_files.json} lists it: the conversation it was made in, the message
     * that made it when known (it may be missing from the download) and when it was made.
     */
    record Generated(String conversationId, String fileId, String type, String messageId, Instant createdAt) {
    }

    /**
     * How much of a .zip is read: at most {@code entries} entries (more and it's refused), names and pictures made, at
     * most {@code madePerChat} pictures ChatGPT made in one chat, and the names of the files looked at (folders
     * included) may come to at most {@code nameChars} characters together (more and it's refused).
     */
    record Limits(int entries, int madePerChat, long nameChars) {
    }

    /** The limits of a real import: 16 million characters of names is 160 for each of 100,000 files. */
    static final Limits LIMITS = new Limits(100_000, 2_000, 16_000_000);

    /** No download at hand (a conversations.json chosen on its own): nothing can be found. */
    static final ChatGptFiles NONE = new ChatGptFiles(Collections.emptyNavigableMap(), Map.of(), Map.of(),
            Map.of(), Map.of(), false, LIMITS, Collections.emptyNavigableSet(), null);

    /**
     * How many pictures ChatGPT made in a chat were left out: past the most in a chat ({@link Limits#madePerChat}),
     * or past the most in the download ({@link Limits#entries}).
     */
    record LeftOut(int pastChat, int pastDownload) {

        static final LeftOut NONE = new LeftOut(0, 0);

        int count() {
            return pastChat + pastDownload;
        }

        LeftOut plus(LeftOut other) {
            return new LeftOut(pastChat + other.pastChat, pastDownload + other.pastDownload);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(ChatGptFiles.class);
    private static final Pattern EXPORT_ROOT = Pattern.compile("(?:.*/)?(?:conversations(?:-\\d+)?|export_manifest)"
            + "\\.json", Pattern.CASE_INSENSITIVE);
    private static final String DAT = ".dat";
    /**
     * The longest name looked at, folders included: an older download's {@code file-<id>-<original name>} or a deep
     * {@code user-<id>/…/mnt/data/…} path may be long, but not this long.
     */
    static final int MAX_NAME = 1_024;
    private static final int MAX_LOGGED = 300;
    private static final Pattern NOT_PRINTABLE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    /** The longest name or path a list may give a file; a longer one is left out. */
    private static final int MAX_LISTED = 1_000;
    /** An id is looked for before the first few separators and within this many characters, never further. */
    private static final int MAX_ID = 100;
    private static final int MAX_SEPARATORS = 8;
    private static final char[] SEPARATORS = {'-', '.', '_'};
    /** The most files whose names start with an id that are looked at to find it (a real id has one or two). */
    private static final int MOST_LOOKED_AT = 64;
    /**
     * A name that tells people nothing: a UUID or a file id as ChatGPT writes them ({@code file-} and 20 or more
     * letters and digits, {@code file_} and 32 hex digits), with or without an extension. "file-report.png" is a name.
     */
    private static final Pattern NO_NAME = Pattern.compile("(?:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-"
            + "[0-9a-f]{12}|file-[A-Za-z0-9]{20,}|file_[0-9a-f]{32})(?:\\.\\w+)?");

    /** A file and its place among copies of the same name: outside the export's own folder or not, and how deep. */
    private record Placed(ZipArchive archive, ZipEntry entry, boolean elsewhere, int depth) {
    }

    /** The copy found: in the export's own folder first, then the shallowest, then the first by name. */
    private static final Comparator<Placed> PREFERRED = Comparator.comparing(Placed::elsewhere)
            .thenComparingInt(Placed::depth).thenComparing(placed -> placed.entry().getName());

    /** {@code a} or {@code b}, whichever is found first; {@code a} when they are as good (null is never). */
    private static Placed preferred(Placed a, Placed b) {
        return a == null || b != null && PREFERRED.compare(b, a) < 0 ? b : a;
    }

    /** The archive each file found is read from. */
    private final Map<ZipEntry, ZipArchive> archives = new IdentityHashMap<>();
    /** Names (without folders) the download's manifest lists that no chosen part holds. */
    private final NavigableSet<String> notChosen;
    /** What the parts chosen are called, when the download came in parts; null otherwise. */
    private final Parts parts;
    /** Each name (without its folder) once, with the first file of that name: the only key a file costs. */
    private final NavigableMap<String, Placed> byName;
    private final Map<String, String> indexNames;
    private final Map<String, String> libraryNames;
    private final Map<String, List<Generated>> generated;
    private final Map<String, LeftOut> leftOut;
    private final boolean listUnreadable;
    private final Limits limits;

    /**
     * A download that came in parts: the parts not chosen that are known by name, and what to say of the parts chosen
     * that were skipped.
     */
    record Parts(List<String> absent, List<String> notes) {
    }

    private ChatGptFiles(NavigableMap<String, Placed> byName, Map<String, String> indexNames,
            Map<String, String> libraryNames, Map<String, List<Generated>> generated, Map<String, LeftOut> leftOut,
            boolean listUnreadable, Limits limits, NavigableSet<String> notChosen, Parts parts) {
        this.byName = byName;
        this.notChosen = notChosen;
        this.parts = parts;
        this.indexNames = indexNames;
        this.libraryNames = libraryNames;
        this.generated = generated;
        this.leftOut = leftOut;
        this.listUnreadable = listUnreadable;
        this.limits = limits;
        byName.values().forEach(placed -> archives.put(placed.entry(), placed.archive()));
    }

    /** No .zip, only lists: for tests of where pictures go. */
    static ChatGptFiles of(Map<String, String> indexNames, Map<String, String> libraryNames, List<Generated> made) {
        Map<String, List<Generated>> byConversation = new HashMap<>();
        made.forEach(g -> byConversation.computeIfAbsent(g.conversationId(), c -> new ArrayList<>()).add(g));
        return new ChatGptFiles(Collections.emptyNavigableMap(), Map.copyOf(indexNames), Map.copyOf(libraryNames),
                byConversation, Map.of(), false, LIMITS, Collections.emptyNavigableSet(), null);
    }

    /** Reads the .zip's directory and its two lists (never its other files). */
    static ChatGptFiles of(ZipFile zip, JsonMapper json) {
        return of(zip, json, LIMITS);
    }

    /**
     * As {@link #of(ZipFile, JsonMapper)}, within {@code limits}: a .zip of more entries, or whose names come to more
     * characters, is refused, and the lists give at most that many names and pictures made. A name longer than
     * {@value #MAX_NAME} characters is left out (and not counted), and an id is looked for only in the first
     * {@value #MAX_SEPARATORS} places a name could end one, within {@value #MAX_ID} characters. The directory is walked
     * twice, an entry at a time, and only the copy found of each name is kept: the index stays within the budget of
     * names, and the walk holds no list of entries. The lists are read an entry at a time.
     */
    static ChatGptFiles of(ZipFile zip, JsonMapper json, Limits limits) {
        return of(List.of(ZipArchive.of(zip)), json, limits, null);
    }

    /**
     * The same of every part of a download, the one holding its conversations first; {@code parts} null unless it
     * came in parts. The limits count all the parts together.
     */
    static ChatGptFiles of(List<ZipArchive> zips, JsonMapper json, Limits limits, Parts parts) {
        if (zips.stream().mapToLong(ZipArchive::size).sum() > limits.entries()) {
            throw new BadRequestException(String.format(Locale.ROOT, "This .zip holds more than %,d files, more than a "
                    + "ChatGPT or Claude download has, so it wasn't read.", limits.entries()));
        }
        // then each name once, with the copy found: compared as they come, so only those found are kept
        NavigableMap<String, Placed> byName = new TreeMap<>();
        Placed index = null;
        Placed library = null;
        Placed manifest = null;
        long nameChars = 0;
        for (ZipArchive zip : zips) {
            // a first look: the export's own folder (where its conversations are, the shallowest such), and how long
            // the names are together; nothing is kept but those
            String root = "";
            int rootDepth = Integer.MAX_VALUE;
            for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
                ZipEntry entry = all.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || name.length() > MAX_NAME) {
                    continue;
                }
                nameChars += name.length();
                if (name.regionMatches(true, name.length() - 5, ".json", 0, 5) && EXPORT_ROOT.matcher(name).matches()
                        && depth(name) < rootDepth) {
                    rootDepth = depth(name);
                    root = folder(name);
                }
            }
            if (nameChars > limits.nameChars()) {
                throw new BadRequestException(String.format(Locale.ROOT, "The names of the files in this .zip come to "
                        + "more than %,d characters, more than a ChatGPT or Claude download has, so it wasn't read.",
                        limits.nameChars()));
            }
            for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
                ZipEntry entry = all.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || name.length() > MAX_NAME) {
                    continue;
                }
                int slash = name.lastIndexOf('/');
                boolean home = slash + 1 == root.length() && name.startsWith(root);
                Placed placed = new Placed(zip, entry, !home, depth(name));
                String base = name.substring(slash + 1);
                byName.merge(base, placed, ChatGptFiles::preferred);
                if (base.equalsIgnoreCase("conversation_asset_file_names.json")) {
                    index = preferred(index, placed);
                }
                if (base.equalsIgnoreCase("library_files.json") || base.equalsIgnoreCase("library-files.json")) {
                    library = preferred(library, placed);
                }
                if (base.equalsIgnoreCase("export_manifest.json")) {
                    manifest = preferred(manifest, placed);
                }
            }
        }
        NavigableSet<String> notChosen = new TreeSet<>();
        if (parts != null && manifest != null) {
            listed(manifest.archive(), manifest.entry(), json, base -> {
                if (!byName.containsKey(base) && notChosen.size() < limits.entries()) {
                    notChosen.add(base);
                }
            });
        }
        Map<String, String> indexNames = new HashMap<>();
        boolean unreadable = false;
        if (index != null) {
            unreadable = !readNames(index.archive(), index.entry(), json, (key, value) -> {
                if (key.endsWith(DAT) && key.length() <= MAX_NAME && value.length() <= MAX_LISTED
                        && indexNames.size() < limits.entries()) {
                    indexNames.put(key.substring(0, key.length() - DAT.length()), value);
                }
            });
        }
        Library lists = new Library(limits);
        if (library != null) {
            unreadable |= !readList(library.archive(), library.entry(), json, lists::add);
        }
        return new ChatGptFiles(byName, indexNames, lists.names, lists.made, lists.leftOut, unreadable, limits,
                notChosen, parts);
    }

    /** The file with this id: {@code <id>.dat}, else a name that is the id or starts with it and - _ or . */
    Optional<ZipEntry> find(String id) {
        if (id == null || id.isEmpty()) {
            return Optional.empty();
        }
        Placed found = byName.get(id + DAT);
        if (found == null) {
            found = loose(id);
        }
        return Optional.ofNullable(found == null ? null : found.entry());
    }

    /**
     * The first file (in the order files are preferred in) named {@code id}, or whose name starts with it and a - _
     * or . that is one of the first {@value #MAX_SEPARATORS} after its first character, within {@value #MAX_ID}
     * characters: an older download's {@code file-K1-kite.webp} for {@code file-K1}. Only names, sorted, are kept, so
     * these are the ones between {@code id-} and {@code id-\uFFFF} (and the same for . and _), at most
     * {@value #MOST_LOOKED_AT} of them.
     */
    private Placed loose(String id) {
        Placed best = byName.get(id);
        if (id.length() > MAX_ID || separators(id) >= MAX_SEPARATORS) {
            return best;
        }
        int looked = 0;
        for (char separator : SEPARATORS) {
            String from = id + separator;
            for (Placed placed : byName.subMap(from, true, from + Character.MAX_VALUE, true).values()) {
                best = preferred(best, placed);
                if (++looked >= MOST_LOOKED_AT) {
                    return best;
                }
            }
        }
        return best;
    }

    /** The - _ and . in an id after its first character. */
    private static int separators(String id) {
        int count = 0;
        for (int i = 1; i < id.length(); i++) {
            char c = id.charAt(i);
            count += c == '-' || c == '_' || c == '.' ? 1 : 0;
        }
        return count;
    }

    InputStream open(ZipEntry entry) throws IOException {
        return archives.get(entry).open(entry);
    }

    /** Whether the download's manifest lists a file with this id that is in no part chosen. */
    boolean notChosen(String id) {
        if (id == null || id.isEmpty() || notChosen.isEmpty()) {
            return false;
        }
        if (notChosen.contains(id + DAT) || notChosen.contains(id)) {
            return true;
        }
        for (char separator : SEPARATORS) {
            String from = id + separator;
            String next = notChosen.ceiling(from);
            if (next != null && next.startsWith(from)) {
                return true;
            }
        }
        return false;
    }

    /** Null unless the download came in parts. */
    Parts parts() {
        return parts;
    }

    /**
     * The file names (without folders) {@code export_manifest.json} lists under {@code export_files}, each an object
     * with a {@code path}; a manifest that lists them otherwise, or can't be read, gives none.
     */
    private static void listed(ZipArchive zip, ZipEntry entry, JsonMapper json, Consumer<String> each) {
        try (InputStream in = new SurrogatePairsInput(zip.open(entry)); JsonParser parser = json.createParser(in)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return;
            }
            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                String field = parser.currentName();
                if (parser.nextToken() == JsonToken.START_ARRAY && "export_files".equals(field)) {
                    elements(parser, file -> {
                        String path = ChatGptExport.text(file.get("path"));
                        if (path != null && path.length() <= MAX_NAME && !path.endsWith("/")) {
                            each.accept(baseName(path));
                        }
                    });
                    return;
                }
                parser.skipChildren();
            }
        } catch (IOException | JacksonException e) {
            log.warn("Left out {} of the ChatGPT download, which can't be read: {}", forLog(entry.getName()),
                    forLog(e.getMessage()));
        }
    }

    /**
     * The name people know the file by: the library's, else the list's, else what an older download's file name says
     * after the id ({@code file-K1-kite.webp}: kite.webp); never a UUID or an id, null if none.
     */
    String name(String id) {
        if (id == null) {
            return null;
        }
        String library = libraryNames.get(id);
        if (library != null) {
            return library;
        }
        String listed = indexNames.get(id);
        if (listed != null && named(baseName(listed))) {
            return baseName(listed);
        }
        Placed placed = byName.containsKey(id + DAT) ? null : loose(id);
        ZipEntry entry = placed == null ? null : placed.entry();
        String base = entry == null ? "" : baseName(entry.getName());
        String rest = base.length() > id.length() + 1 && base.charAt(id.length()) != '.'
                ? base.substring(id.length() + 1) : null;
        return named(rest) ? rest : null;
    }

    /** What {@code conversation_asset_file_names.json} says the file was called (a path, maybe a bare UUID). */
    String indexName(String id) {
        return id == null ? null : indexNames.get(id);
    }

    /** The pictures ChatGPT made in this conversation, in the library's order. */
    List<Generated> generated(String conversationId) {
        return conversationId == null ? List.of() : generated.getOrDefault(conversationId, List.of());
    }

    /**
     * A name or message from a download as a log can show it: control characters, line and paragraph separators and
     * marks that turn text around become "?", so a file name can't write a line of its own (or a forged one) in the
     * log; at most {@value #MAX_LOGGED} characters.
     */
    static String forLog(String text) {
        if (text == null) {
            return null;
        }
        String shown = NOT_PRINTABLE.matcher(text).replaceAll("?");
        return shown.length() > MAX_LOGGED ? shown.substring(0, MAX_LOGGED) + "\u2026" : shown;
    }

    /**
     * Whether a list of the download's files (their names, the pictures ChatGPT made) couldn't be read, or only in
     * part: some pictures may then be missing or nameless.
     */
    boolean listUnreadable() {
        return listUnreadable;
    }

    /** How many pictures ChatGPT made in this conversation were left out, past which limit. */
    LeftOut leftOut(String conversationId) {
        return conversationId == null ? LeftOut.NONE : leftOut.getOrDefault(conversationId, LeftOut.NONE);
    }

    /** The limits this download was read within. */
    Limits limits() {
        return limits;
    }

    /** True for a name that means something to people (not a UUID or a file id). */
    static boolean named(String name) {
        return name != null && !name.isBlank() && !NO_NAME.matcher(name).matches();
    }

    /** What {@code library_files.json} says, within the limits: names, and the pictures ChatGPT made by chat. */
    private static final class Library {

        final Limits limits;
        final Map<String, String> names = new HashMap<>();
        final Map<String, List<Generated>> made = new HashMap<>();
        final Map<String, LeftOut> leftOut = new HashMap<>();
        int madeCount;

        Library(Limits limits) {
            this.limits = limits;
        }

        void add(JsonNode entry) {
            String fileId = text(entry.get("file_id"));
            if (!entry.isObject() || fileId == null || fileId.isEmpty() || present(entry.get("deleted_at"))
                    || present(entry.get("trashed_at"))) {
                return;
            }
            String name = text(entry.get("file_name"));
            if (named(name) && names.size() < limits.entries()) {
                names.putIfAbsent(fileId, baseName(name));
            }
            String conversation = text(entry.get("origination_thread_id"));
            if (!present(entry.get("image_gen_generation_id")) || conversation == null || conversation.isEmpty()) {
                return;
            }
            List<Generated> chat = made.get(conversation);
            boolean chatFull = chat != null && chat.size() >= limits.madePerChat();
            if (chatFull || madeCount >= limits.entries()) {
                leftOut.merge(conversation, chatFull ? new LeftOut(1, 0) : new LeftOut(0, 1), LeftOut::plus);
                return;
            }
            String message = text(entry.get("origination_message_id"));
            Instant at = instant(entry.get("created_at"));
            at = at != null ? at : instant(entry.get("record_creation_time"));
            at = at != null ? at : instant(entry.get("version_created_at"));
            made.computeIfAbsent(conversation, c -> new ArrayList<>()).add(new Generated(conversation, fileId,
                    text(entry.get("mime_type")), message == null || message.isEmpty() ? null : message, at));
            madeCount++;
        }

        /** A list's text, if it is one of a sane length. */
        private static String text(JsonNode value) {
            String text = ChatGptExport.text(value);
            return text == null || text.length() > MAX_LISTED ? null : text;
        }
    }

    /** Reads {@code "<name>": "<value>"} pairs of a list that is one object, a pair at a time. */
    private static boolean readNames(ZipArchive zip, ZipEntry entry, JsonMapper json, BiConsumer<String, String> each) {
        try (InputStream in = new SurrogatePairsInput(zip.open(entry));
                JsonParser parser = json.createParser(in)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                log.warn("Left out {} of the ChatGPT download: not the list of names it should be",
                        forLog(entry.getName()));
                return false;
            }
            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                String key = parser.currentName();
                if (parser.nextToken() == JsonToken.VALUE_STRING) {
                    each.accept(key, parser.getString());
                } else {
                    parser.skipChildren();
                }
            }
        } catch (IOException | JacksonException e) {
            log.warn("Left out {} of the ChatGPT download, which can't be read: {}", forLog(entry.getName()),
                    forLog(e.getMessage()));
            return false;
        }
        return true;
    }

    /**
     * Reads a list from the .zip: an array, or an object holding one under "files" or "library_files", whose elements
     * are handed over one at a time.
     */
    private static boolean readList(ZipArchive zip, ZipEntry entry, JsonMapper json, Consumer<JsonNode> each) {
        try (InputStream in = new SurrogatePairsInput(zip.open(entry));
                JsonParser parser = json.createParser(in)) {
            JsonToken token = parser.nextToken();
            if (token == JsonToken.START_OBJECT) {
                while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                    String field = parser.currentName();
                    if (parser.nextToken() == JsonToken.START_ARRAY
                            && ("files".equals(field) || "library_files".equals(field))) {
                        elements(parser, each);
                        return true;
                    }
                    parser.skipChildren();
                }
            } else if (token == JsonToken.START_ARRAY) {
                elements(parser, each);
                return true;
            }
            log.warn("Left out {} of the ChatGPT download: not the list of files it should be", forLog(entry.getName()));
            return false;
        } catch (IOException | JacksonException e) {
            log.warn("Left out {} of the ChatGPT download, which can't be read: {}", forLog(entry.getName()),
                    forLog(e.getMessage()));
            return false;
        }
    }

    private static void elements(JsonParser parser, Consumer<JsonNode> each) {
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            JsonNode element = parser.readValueAsTree();
            if (element != null && element.isObject()) {
                each.accept(element);
            }
        }
    }

    private static boolean present(JsonNode value) {
        return value != null && !value.isNull() && !(value.isString() && value.stringValue().isEmpty());
    }

    private static Instant instant(JsonNode value) {
        String text = ChatGptExport.text(value);
        if (text == null) {
            return value != null && value.isNumber() ? ChatGptExport.time(value) : null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return Instant.parse(text);
            } catch (DateTimeParseException again) {
                return null;
            }
        }
    }

    private static String baseName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String folder(String path) {
        return path.substring(0, path.lastIndexOf('/') + 1);
    }

    private static int depth(String path) {
        int depth = 0;
        for (int i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1)) {
            depth++;
        }
        return depth;
    }
}

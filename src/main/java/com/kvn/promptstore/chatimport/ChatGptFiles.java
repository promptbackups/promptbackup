package com.kvn.promptstore.chatimport;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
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

    /** No download at hand (a conversations.json chosen on its own): nothing can be found. */
    static final ChatGptFiles NONE = new ChatGptFiles(null, Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

    /**
     * A picture ChatGPT made, as {@code library_files.json} lists it: the conversation it was made in, the message
     * that made it when known (it may be missing from the download) and when it was made.
     */
    record Generated(String conversationId, String fileId, String type, String messageId, Instant createdAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(ChatGptFiles.class);
    private static final Pattern EXPORT_ROOT = Pattern.compile("(?:.*/)?(?:conversations(?:-\\d+)?|export_manifest)"
            + "\\.json", Pattern.CASE_INSENSITIVE);
    private static final String DAT = ".dat";
    /** More files than any ChatGPT or Claude download holds: such a .zip isn't read. */
    static final int MAX_ENTRIES = 100_000;
    /** The longest name looked at; ChatGPT's are far shorter (an id, a dash, the original name). */
    static final int MAX_NAME = 255;
    /** An id is looked for before the first few separators and within this many characters, never further. */
    private static final int MAX_ID = 100;
    private static final int MAX_SEPARATORS = 8;
    /** A name that tells people nothing: a UUID or a file id, with or without an extension. */
    private static final Pattern NO_NAME = Pattern.compile("(?i)(?:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-"
            + "[0-9a-f]{12}|file[-_][A-Za-z0-9]+)(?:\\.\\w+)?");

    private final ZipFile zip;
    private final Map<String, ZipEntry> exact;
    private final Map<String, ZipEntry> loose;
    private final Map<String, String> indexNames;
    private final Map<String, String> libraryNames;
    private final Map<String, List<Generated>> generated;

    private ChatGptFiles(ZipFile zip, Map<String, ZipEntry> exact, Map<String, ZipEntry> loose,
            Map<String, String> indexNames, Map<String, String> libraryNames, Map<String, List<Generated>> generated) {
        this.zip = zip;
        this.exact = exact;
        this.loose = loose;
        this.indexNames = indexNames;
        this.libraryNames = libraryNames;
        this.generated = generated;
    }

    /** No .zip, only lists: for tests of where pictures go. */
    static ChatGptFiles of(Map<String, String> indexNames, Map<String, String> libraryNames, List<Generated> made) {
        Map<String, List<Generated>> byConversation = new HashMap<>();
        made.forEach(g -> byConversation.computeIfAbsent(g.conversationId(), c -> new ArrayList<>()).add(g));
        return new ChatGptFiles(null, Map.of(), Map.of(), Map.copyOf(indexNames), Map.copyOf(libraryNames),
                byConversation);
    }

    /** Reads the .zip's directory and its two lists (never its other files). */
    static ChatGptFiles of(ZipFile zip, JsonMapper json) {
        return of(zip, json, MAX_ENTRIES);
    }

    /**
     * As {@link #of(ZipFile, JsonMapper)}, refusing a .zip of more than {@code maxEntries} entries. A name longer than
     * {@value #MAX_NAME} characters is left out, and an id is looked for only in the first {@value #MAX_SEPARATORS}
     * places a name could end one, within {@value #MAX_ID} characters: the index stays small whatever the names.
     */
    static ChatGptFiles of(ZipFile zip, JsonMapper json, int maxEntries) {
        if (zip.size() > maxEntries) {
            throw new BadRequestException(String.format(Locale.ROOT, "This .zip holds more than %,d files, more than a "
                    + "ChatGPT or Claude download has, so it wasn't read.", maxEntries));
        }
        List<? extends ZipEntry> entries = zip.stream()
                .filter(e -> !e.isDirectory() && e.getName().length() <= MAX_NAME).toList();
        String root = entries.stream().map(ZipEntry::getName).filter(n -> EXPORT_ROOT.matcher(n).matches())
                .map(ChatGptFiles::folder).min(Comparator.comparingInt(ChatGptFiles::depth)).orElse("");
        // the export's own folder first, then the shallowest copy, then by name: the same file wins every time
        List<? extends ZipEntry> ordered = entries.stream()
                .sorted(Comparator.comparing((ZipEntry e) -> !folder(e.getName()).equals(root))
                        .thenComparingInt(e -> depth(e.getName())).thenComparing(ZipEntry::getName))
                .toList();
        Map<String, ZipEntry> exact = new HashMap<>();
        Map<String, ZipEntry> loose = new HashMap<>();
        ZipEntry index = null;
        ZipEntry library = null;
        for (ZipEntry entry : ordered) {
            String base = baseName(entry.getName());
            if (base.endsWith(DAT) && base.length() > DAT.length()) {
                exact.putIfAbsent(base.substring(0, base.length() - DAT.length()), entry);
            }
            loose.putIfAbsent(base, entry);
            int separators = 0;
            for (int i = 1; i < Math.min(base.length(), MAX_ID + 1) && separators < MAX_SEPARATORS; i++) {
                char c = base.charAt(i);
                if (c == '-' || c == '_' || c == '.') {
                    loose.putIfAbsent(base.substring(0, i), entry); // the id, then the name after - _ or .
                    separators++;
                }
            }
            if (index == null && base.equalsIgnoreCase("conversation_asset_file_names.json")) {
                index = entry;
            }
            if (library == null && (base.equalsIgnoreCase("library_files.json")
                    || base.equalsIgnoreCase("library-files.json"))) {
                library = entry;
            }
        }
        Map<String, String> indexNames = new HashMap<>();
        if (index != null) {
            readList(zip, index, json, node -> {
                for (Map.Entry<String, JsonNode> e : node.properties()) {
                    String value = ChatGptExport.text(e.getValue());
                    if (e.getKey().endsWith(DAT) && value != null) {
                        indexNames.put(e.getKey().substring(0, e.getKey().length() - DAT.length()), value);
                    }
                }
            }, false);
        }
        Map<String, String> libraryNames = new HashMap<>();
        Map<String, List<Generated>> made = new HashMap<>();
        if (library != null) {
            readList(zip, library, json, entry -> library(entry, libraryNames, made), true);
        }
        return new ChatGptFiles(zip, exact, loose, indexNames, libraryNames, made);
    }

    /** The file with this id: {@code <id>.dat}, else a name that is the id or starts with it and - _ or . */
    Optional<ZipEntry> find(String id) {
        if (id == null || id.isEmpty()) {
            return Optional.empty();
        }
        ZipEntry entry = exact.get(id);
        return Optional.ofNullable(entry != null ? entry : loose.get(id));
    }

    InputStream open(ZipEntry entry) throws IOException {
        return zip.getInputStream(entry);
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
        ZipEntry entry = exact.containsKey(id) ? null : loose.get(id);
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

    /** True for a name that means something to people (not a UUID or a file id). */
    static boolean named(String name) {
        return name != null && !name.isBlank() && !NO_NAME.matcher(name).matches();
    }

    private static void library(JsonNode entry, Map<String, String> names, Map<String, List<Generated>> made) {
        String fileId = ChatGptExport.text(entry.get("file_id"));
        if (!entry.isObject() || fileId == null || fileId.isEmpty() || present(entry.get("deleted_at"))
                || present(entry.get("trashed_at"))) {
            return;
        }
        String name = ChatGptExport.text(entry.get("file_name"));
        if (named(name)) {
            names.putIfAbsent(fileId, baseName(name));
        }
        String conversation = ChatGptExport.text(entry.get("origination_thread_id"));
        if (present(entry.get("image_gen_generation_id")) && conversation != null && !conversation.isEmpty()) {
            String message = ChatGptExport.text(entry.get("origination_message_id"));
            Instant at = instant(entry.get("created_at"));
            at = at != null ? at : instant(entry.get("record_creation_time"));
            at = at != null ? at : instant(entry.get("version_created_at"));
            made.computeIfAbsent(conversation, c -> new ArrayList<>()).add(new Generated(conversation, fileId,
                    ChatGptExport.text(entry.get("mime_type")), message == null || message.isEmpty() ? null : message,
                    at));
        }
    }

    /**
     * Reads a list from the .zip: an object handed over whole ({@code entries} false), or an array, or an object
     * holding one under "files" or "library_files", whose elements are handed over one at a time.
     */
    private static void readList(ZipFile zip, ZipEntry entry, JsonMapper json, Consumer<JsonNode> each,
            boolean entries) {
        try (InputStream in = new SurrogatePairsInput(zip.getInputStream(entry));
                JsonParser parser = json.createParser(in)) {
            JsonToken token = parser.nextToken();
            if (!entries) {
                if (token == JsonToken.START_OBJECT) {
                    each.accept(parser.readValueAsTree());
                }
                return;
            }
            if (token == JsonToken.START_OBJECT) {
                while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                    String field = parser.currentName();
                    if (parser.nextToken() == JsonToken.START_ARRAY
                            && ("files".equals(field) || "library_files".equals(field))) {
                        elements(parser, each);
                        return;
                    }
                    parser.skipChildren();
                }
                return;
            }
            if (token == JsonToken.START_ARRAY) {
                elements(parser, each);
            }
        } catch (IOException | JacksonException e) {
            log.warn("Left out {} of the ChatGPT download, which can't be read: {}", entry.getName(), e.getMessage());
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
        return (int) path.chars().filter(c -> c == '/').count();
    }
}

package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.web.BadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a ChatGPT or Claude.ai history download — the .zip as downloaded, or the conversations JSON inside it — and
 * hands its conversations over one at a time, so even a download of hundreds of megabytes is never in memory whole.
 * ChatGPT puts them in {@code conversations.json} or {@code conversations-000.json}, {@code -001}, …; Claude in
 * {@code conversations.json}; each is a JSON array of conversations. With each conversation come the download's other
 * files ({@link ChatGptFiles}: pictures, voice clips, documents), opened one at a time when asked for.
 */
@Component
class ChatExportReader {

    static final String WHICH_FILE = "Choose the .zip from ChatGPT (Settings → Data controls → Export data) or from "
            + "Claude (Settings → Privacy → Export data), as downloaded, or a Claude Code session (a .jsonl file from "
            + "the .claude/projects folder).";
    private static final String NOT_EXPORT = "This file isn't a ChatGPT or Claude history download. ";
    private static final String RESTORE_HINT = "To restore a PromptBackup backup, use Restore from a file above.";
    private static final Pattern CONVERSATIONS = Pattern.compile("(?:.*/)?conversations(?:-\\d+)?\\.json",
            Pattern.CASE_INSENSITIVE);

    /**
     * What a whole .zip over {@link #largeFrom} that can't be read is answered with: a new download would be written
     * the same way, so it never says to download it again. It doesn't say to unzip it: on a made-up download of the
     * reported kind, File Explorer, tar and .NET open nothing. The wording waits for the owner (PBACKUP-26).
     */
    static final String LARGE_UNREADABLE = "This download is over 4 GB and PromptBackup can't read it. Downloading it "
            + "again would most likely give the same file. You can save the chats you need from chatgpt.com with the "
            + "PromptBackup browser extension, and keep this .zip: a later version of PromptBackup may read it.";

    /**
     * The ChatGPT download inside what OpenAI's Privacy Portal sends, whole or in parts. Only these are ever opened:
     * the account, payment, contact, sign-in, ads and uploaded-files entries beside them never are.
     */
    private static final Pattern PORTAL_CHATGPT = Pattern.compile("(?:.*/)?conversations_[^/]*-chatgpt-[^/]*\\.zip",
            Pattern.CASE_INSENSITIVE);
    private static final int MOST_INSIDE = 500;
    private static final String CRAFTED = "This .zip isn't built the way a download from ChatGPT or OpenAI's Privacy "
            + "Portal is, so it wasn't read. Nothing was imported.";

    private final JsonMapper json;
    private final ImportSpool spool;
    /** From this size a .zip is large; tests lower it. */
    long largeFrom = 4L << 30;
    /** Where positions wrap in a .zip written without ZIP64; tests lower it. */
    long wrap = 1L << 32;

    /** Hears each conversation, where it came from and the files of its download. */
    @FunctionalInterface
    interface Each {
        void accept(ChatService service, JsonNode conversation, ChatGptFiles files);
    }

    /** Tests only. */
    ChatExportReader(JsonMapper json) {
        this(json, new ImportSpool());
    }

    @Autowired
    ChatExportReader(JsonMapper json, ImportSpool spool) {
        this.json = json;
        this.spool = spool;
    }

    /** Tests only: {@link #read(Path, Each)} without the download's files. */
    void read(Path file, BiConsumer<ChatService, JsonNode> each) {
        read(file, (service, conversation, files) -> each.accept(service, conversation));
    }

    void read(Path file, Each each) {
        read(List.of(new Part(file, null)), each);
    }

    /** One file chosen for an import; {@code name} what it is called on the user's computer, null when not said. */
    record Part(Path file, String name) {

        /** How messages name it. */
        String shown() {
            return name == null ? "A file chosen" : ChatGptFiles.forLog(name);
        }
    }

    /**
     * Reads one file, or the .zip parts of one download chosen together in any order: the conversations of the part
     * that holds them, with the files of all the parts that belong to it. A part of another download is skipped, and
     * said; the same part chosen twice is read once.
     */
    void read(List<Part> chosen, Each each) {
        if (chosen.size() == 1 && firstByte(chosen.getFirst().file()) != 'P') {
            readText(chosen.getFirst().file(), each);
            return;
        }
        List<Opened> open = new ArrayList<>();
        List<Path> unpacked = new ArrayList<>();
        try {
            for (Part part : chosen) {
                Opened opened = open(part, chosen.size() > 1, open);
                if (opened != null && !unpackPortal(opened, open, unpacked)) {
                    open.add(opened);
                }
            }
            readParts(open, each);
        } finally {
            for (Opened opened : open) {
                close(opened.zip());
            }
            unpacked.forEach(spool::delete);
        }
    }

    /**
     * For a Privacy Portal .zip (no conversations of its own, a ChatGPT download inside): that download's .zip files
     * are unpacked into temporary copies and opened in its place; false for any other. Only one level is opened, and
     * the entries' names never say where a copy goes.
     */
    private boolean unpackPortal(Opened outer, List<Opened> open, List<Path> unpacked) {
        if (!outer.conversations().isEmpty()) {
            return false;
        }
        boolean portal = true;
        try {
            List<ZipEntry> inside = inside(outer.zip());
            portal = !inside.isEmpty();
            for (ZipEntry entry : inside) {
                String name = entry.getName();
                long size = entry.getSize();
                // a .zip hardly packs further: one that does is no download
                if (name.startsWith("/") || name.contains("..") || name.contains("\\") || name.contains(":") || size < 0
                        || size > ChatGptMedia.RATIO_FLOOR && size / ChatGptMedia.RATIO > entry.getCompressedSize()) {
                    throw new BadRequestException(CRAFTED);
                }
                Path copy;
                // never more than a byte past the length it says, so one that unpacks to more is not written out
                try (InputStream in = new ImportSpool.Slice(outer.zip().open(entry), size + 1)) {
                    copy = spool.copy(in, size);
                }
                unpacked.add(copy);
                if (Files.size(copy) != size || firstByte(copy) != 'P') {
                    throw new BadRequestException(CRAFTED);
                }
                Opened opened = open(new Part(copy, name.substring(name.lastIndexOf('/') + 1)), true, open);
                if (opened == null) {
                    unpacked.remove(copy);
                    spool.delete(copy); // the same as one opened already
                } else {
                    open.add(opened);
                    if (opened.conversations().isEmpty() && !inside(opened.zip()).isEmpty()) {
                        throw new BadRequestException(CRAFTED);
                    }
                }
            }
        } catch (IOException | UncheckedIOException e) { // the copy of a damaged entry fails unchecked
            throw unreadable(outer.part().file());
        } finally {
            if (portal) {
                close(outer.zip());
            }
        }
        return portal;
    }

    private static List<ZipEntry> inside(ZipArchive zip) {
        List<ZipEntry> inside = new ArrayList<>();
        for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
            ZipEntry entry = all.nextElement();
            if (!entry.isDirectory() && PORTAL_CHATGPT.matcher(entry.getName()).matches()) {
                if (inside.size() >= MOST_INSIDE) {
                    throw new BadRequestException(CRAFTED);
                }
                inside.add(entry);
            }
        }
        return inside;
    }

    private static void close(ZipArchive zip) {
        try {
            zip.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void readText(Path file, Each each) {
        int first = firstByte(file);
        if (first < 0) {
            throw new BadRequestException("The file is empty. " + WHICH_FILE);
        }
        if (first == 0x1f) {
            throw new BadRequestException(NOT_EXPORT + "It is a compressed .gz file. " + RESTORE_HINT);
        } else if (first == '[' || first == '{') {
            try (InputStream in = Files.newInputStream(file)) {
                readJson(in, "The file", ChatGptFiles.NONE, each);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        } else {
            throw new BadRequestException(NOT_EXPORT + WHICH_FILE);
        }
    }

    /** An opened part and its conversation files. */
    private record Opened(Part part, ZipArchive zip, PartName name, List<ZipEntry> conversations) {
    }

    /** The opened file, not yet among {@code open}; null when it is the same as one that is. */
    private Opened open(Part part, boolean several, List<Opened> open) {
        if (several && firstByte(part.file()) != 'P') {
            throw new BadRequestException("Choose one file, or all the .zip parts of one ChatGPT download: "
                    + part.shown() + " is not a .zip. Nothing was imported.");
        }
        try {
            for (Opened before : open) {
                if (Files.mismatch(before.part().file(), part.file()) < 0) {
                    return null; // the same file twice
                }
            }
            ZipArchive zip = ZipArchive.of(part.file(), wrap);
            List<ZipEntry> conversations = new ArrayList<>();
            for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
                ZipEntry entry = all.nextElement();
                if (!entry.isDirectory() && CONVERSATIONS.matcher(entry.getName()).matches()) {
                    conversations.add(entry);
                }
            }
            conversations.sort(Comparator.comparing(ZipEntry::getName));
            return new Opened(part, zip, PartName.of(part.name()), conversations);
        } catch (IOException e) {
            throw unreadable(part.file());
        }
    }

    private void readParts(List<Opened> open, Each each) {
        List<Opened> with = open.stream().filter(o -> !o.conversations().isEmpty())
                .sorted(Comparator.comparingInt((Opened o) -> o.name() == null ? Integer.MAX_VALUE : o.name().number()))
                .toList();
        if (with.isEmpty()) {
            PartName later = open.stream().map(Opened::name).filter(n -> n != null && n.number() > 1).findFirst()
                    .orElse(null);
            if (later != null) {
                throw new BadRequestException("The conversations are in part 1 of this download, which wasn't chosen. "
                        + "Choose " + ChatGptFiles.forLog(later.part(1)) + " as well. Nothing was imported.");
            }
            throw new BadRequestException("This .zip has no conversations in it (no conversations.json). " + WHICH_FILE);
        }
        Opened first = with.getFirst();
        if (with.stream().anyMatch(o -> o != first && !(o.name() != null && o.name().sameDownload(first.name())))) {
            throw new BadRequestException("The files chosen hold two different downloads. Import one download at a "
                    + "time. Nothing was imported.");
        }
        List<ZipArchive> zips = new ArrayList<>(List.of(first.zip()));
        List<String> notes = new ArrayList<>();
        Set<Integer> numbers = new HashSet<>();
        for (Opened opened : open) {
            boolean belongs = first.name() != null && opened.name() != null ? opened.name().sameDownload(first.name())
                    : opened == first;
            if (!belongs) {
                notes.add(opened.part().shown() + " is from another download, so it was skipped.");
                continue;
            }
            if (opened.name() != null) {
                numbers.add(opened.name().number());
            }
            if (opened != first) {
                zips.add(opened.zip());
            }
        }
        ChatGptFiles.Parts parts = first.name() == null && notes.isEmpty() ? null
                : new ChatGptFiles.Parts(absent(first.name(), numbers), notes);
        ChatGptFiles files = ChatGptFiles.of(zips, json, ChatGptFiles.LIMITS, parts);
        try {
            for (Opened opened : with) {
                for (ZipEntry entry : opened.conversations()) {
                    try (InputStream in = opened.zip().open(entry)) {
                        String name = entry.getName().substring(entry.getName().lastIndexOf('/') + 1);
                        readJson(in, name + " in the .zip", files, each);
                    }
                }
            }
        } catch (IOException | JacksonIOException e) {
            throw unreadable(first.part().file());
        }
    }

    /** The parts not chosen that are known by name: those missing below the highest chosen, else the one after it. */
    private static List<String> absent(PartName name, Set<Integer> chosen) {
        if (name == null) {
            return List.of();
        }
        int highest = chosen.stream().mapToInt(Integer::intValue).max().orElse(0);
        List<String> absent = new ArrayList<>();
        for (int n = 1; n < highest && absent.size() < 20; n++) {
            if (!chosen.contains(n)) {
                absent.add(name.part(n));
            }
        }
        return absent.isEmpty() ? List.of(name.part(highest + 1)) : absent;
    }

    /** A large .zip that is whole (it has its end record) says so; one cut short is to be downloaded again. */
    private BadRequestException unreadable(Path file) {
        try {
            if (Files.size(file) > largeFrom && hasEndRecord(file)) {
                return new BadRequestException(LARGE_UNREADABLE);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new BadRequestException("This .zip file is damaged or incomplete, so it can't be read. Download it "
                + "again from ChatGPT or Claude and choose the new file.");
    }

    /** Whether the .zip's end record is in its last bytes (it is at most 64 KB of comment and 22 bytes from them). */
    private static boolean hasEndRecord(Path file) throws IOException {
        try (SeekableByteChannel channel = Files.newByteChannel(file)) {
            ByteBuffer tail = ByteBuffer.allocate((int) Math.min(channel.size(), 0xffff + 22));
            channel.position(channel.size() - tail.capacity());
            while (tail.hasRemaining() && channel.read(tail) >= 0) {
                // until full
            }
            for (int i = tail.position() - 22; i >= 0; i--) {
                if (tail.get(i) == 'P' && tail.get(i + 1) == 'K' && tail.get(i + 2) == 5 && tail.get(i + 3) == 6) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * A top-level array of conversations, or one conversation object. A character written as its two UTF-16 halves
     * (as some ChatGPT downloads write emoji) is read as the one character it is ({@link SurrogatePairsInput}).
     */
    private void readJson(InputStream in, String name, ChatGptFiles files, Each each) {
        try (JsonParser parser = json.createParser(new SurrogatePairsInput(in))) {
            JsonToken token = parser.nextToken();
            if (token == JsonToken.START_OBJECT) {
                JsonNode conversation = parser.readValueAsTree();
                ChatService service = kind(conversation);
                if (service == null) {
                    throw notExport(conversation);
                }
                each.accept(service, conversation, files);
                return;
            }
            if (token != JsonToken.START_ARRAY) {
                throw new BadRequestException(NOT_EXPORT + WHICH_FILE);
            }
            int seen = 0;
            int recognised = 0;
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                JsonNode conversation = parser.readValueAsTree();
                seen++;
                ChatService service = kind(conversation);
                if (service != null) {
                    recognised++;
                    each.accept(service, conversation, files);
                }
            }
            if (seen > 0 && recognised == 0) {
                throw new BadRequestException(NOT_EXPORT + WHICH_FILE);
            }
        } catch (StreamReadException e) {
            var at = e.getLocation();
            String where = at == null ? "" : " (line " + at.getLineNr() + ", column " + at.getColumnNr() + ")";
            throw new BadRequestException(name + " is not valid JSON" + where + ", so it can't be read; the download "
                    + "may be incomplete. Download your history again from ChatGPT or Claude and choose the new file.");
        }
    }

    private static ChatService kind(JsonNode conversation) {
        if (ChatGptExport.matches(conversation)) {
            return ChatService.CHATGPT;
        }
        if (ClaudeExport.matches(conversation)) {
            return ChatService.CLAUDE;
        }
        return null;
    }

    private static BadRequestException notExport(JsonNode object) {
        boolean backup = object.has("prompts") || object.has("workspaces") || object.has("format");
        return new BadRequestException(NOT_EXPORT + (backup ? "It looks like a PromptBackup backup. " + RESTORE_HINT
                : WHICH_FILE));
    }

    /** The first byte that matters: after a UTF-8 byte-order mark and whitespace; -1 for an empty file. */
    private static int firstByte(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(64 * 1024);
            for (int i = 0; i < head.length; i++) {
                int b = head[i] & 0xff;
                boolean bom = i < 3 && (b == 0xef || b == 0xbb || b == 0xbf);
                if (!bom && b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                    return b;
                }
            }
            return head.length == 0 ? -1 : ' ';
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

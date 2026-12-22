package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.web.BadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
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

    private final JsonMapper json;

    /** Hears each conversation, where it came from and the files of its download. */
    @FunctionalInterface
    interface Each {
        void accept(ChatService service, JsonNode conversation, ChatGptFiles files);
    }

    ChatExportReader(JsonMapper json) {
        this.json = json;
    }

    /** Tests only: {@link #read(Path, Each)} without the download's files. */
    void read(Path file, BiConsumer<ChatService, JsonNode> each) {
        read(file, (service, conversation, files) -> each.accept(service, conversation));
    }

    void read(Path file, Each each) {
        int first = firstByte(file);
        if (first < 0) {
            throw new BadRequestException("The file is empty. " + WHICH_FILE);
        }
        if (first == 'P') {
            readZip(file, each);
        } else if (first == 0x1f) {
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

    private void readZip(Path file, Each each) {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            List<? extends ZipEntry> entries = zip.stream()
                    .filter(e -> !e.isDirectory() && CONVERSATIONS.matcher(e.getName()).matches())
                    .sorted(Comparator.comparing(ZipEntry::getName))
                    .toList();
            if (entries.isEmpty()) {
                throw new BadRequestException("This .zip has no conversations in it (no conversations.json). "
                        + WHICH_FILE);
            }
            ChatGptFiles files = ChatGptFiles.of(zip, json);
            for (ZipEntry entry : entries) {
                try (InputStream in = zip.getInputStream(entry)) {
                    String name = entry.getName().substring(entry.getName().lastIndexOf('/') + 1);
                    readJson(in, name + " in the .zip", files, each);
                }
            }
        } catch (ZipException | JacksonIOException e) {
            throw damaged();
        } catch (IOException e) {
            throw damaged();
        }
    }

    private static BadRequestException damaged() {
        return new BadRequestException("This .zip file is damaged or incomplete, so it can't be read. Download it "
                + "again from ChatGPT or Claude and choose the new file.");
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

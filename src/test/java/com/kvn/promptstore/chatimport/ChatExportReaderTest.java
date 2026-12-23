package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.web.BadRequestException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class ChatExportReaderTest {

    private static final String GPT = "{\"id\": \"%s\", \"mapping\": {}}";
    private static final String CLAUDE = "{\"uuid\": \"%s\", \"chat_messages\": []}";

    @TempDir
    Path dir;

    private final ChatExportReader reader = new ChatExportReader(JsonMapper.builder().build());

    private Path zip(Map<String, String> entries) throws IOException {
        Path file = dir.resolve("export.zip");
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (var e : new TreeMap<>(entries).descendingMap().entrySet()) { // reversed: the reader must sort
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return file;
    }

    private Path file(String content) throws IOException {
        return Files.writeString(dir.resolve("conversations.json"), content);
    }

    private List<String> read(Path file) {
        List<String> seen = new ArrayList<>();
        reader.read(file, (service, conversation) -> seen.add(service.label() + ":"
                + (conversation.has("id") ? conversation.get("id").stringValue() : conversation.get("uuid").stringValue())));
        return seen;
    }

    @Test
    void readsChatGptShardsInOrderFromAnyFolder() throws IOException {
        Path file = zip(Map.of(
                "export/conversations-000.json", "[" + GPT.formatted("a") + "," + GPT.formatted("b") + "]",
                "export/conversations-001.json", "[" + GPT.formatted("c") + "]",
                "export/chat.html", "<html>",
                "__MACOSX/export/._conversations-000.json", "junk",
                "user.json", "{}"));
        assertThat(read(file)).containsExactly("ChatGPT:a", "ChatGPT:b", "ChatGPT:c");
    }

    @Test
    void readsAClaudeDownload() throws IOException {
        Path file = zip(Map.of("conversations.json", "[" + CLAUDE.formatted("x") + "]", "users.json", "[]",
                "projects.json", "[]"));
        assertThat(read(file)).containsExactly("Claude:x");
        assertThat(ChatService.CLAUDE.source()).isEqualTo("claude-export");
        assertThat(ChatService.CHATGPT.source()).isEqualTo("chatgpt-export");
    }

    @Test
    void readsABareJsonFileOrASingleConversation() throws IOException {
        assertThat(read(file("﻿ [" + GPT.formatted("a") + ", 42, " + CLAUDE.formatted("y") + "]")))
                .containsExactly("ChatGPT:a", "Claude:y");
        assertThat(read(file(CLAUDE.formatted("solo")))).containsExactly("Claude:solo");
        assertThat(read(file("[]"))).isEmpty();
    }

    @Test
    void explainsFilesItCannotRead() throws IOException {
        assertThatThrownBy(() -> read(file(""))).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("The file is empty");
        assertThatThrownBy(() -> read(Files.write(dir.resolve("bad.zip"), "PK\u0003\u0004garbage".getBytes())))
                .hasMessageContaining("damaged or incomplete");
        assertThatThrownBy(() -> read(zip(Map.of("chat.html", "<html>"))))
                .hasMessageContaining("no conversations in it");
        assertThatThrownBy(() -> read(file("[" + GPT.formatted("a") + ", {\"id\": ")))
                .hasMessageContaining("not valid JSON").hasMessageContaining("line 1");
        assertThatThrownBy(() -> read(file("{\"format\": \"promptbackup\", \"prompts\": []}")))
                .hasMessageContaining("isn't a ChatGPT or Claude history download")
                .hasMessageContaining("Restore from a file");
        assertThatThrownBy(() -> read(file("[{\"title\": \"x\"}]")))
                .hasMessageContaining("isn't a ChatGPT or Claude history download");
        assertThatThrownBy(() -> read(Files.write(dir.resolve("doc.pdf"), "%PDF-1.7".getBytes())))
                .hasMessageContaining("isn't a ChatGPT or Claude history download");
        assertThatThrownBy(() -> read(Files.write(dir.resolve("b.json.gz"), new byte[] {0x1f, (byte) 0x8b, 8, 0})))
                .hasMessageContaining("Restore from a file");
    }

    @Test
    void aDownloadCutShortIsStillToBeDownloadedAgainHoweverLargeItIs() throws IOException {
        Path whole = zip(Map.of("conversations.json", "[" + GPT.formatted("a") + "]"));
        byte[] bytes = Files.readAllBytes(whole);
        Path cut = Files.write(dir.resolve("cut.zip"), java.util.Arrays.copyOf(bytes, bytes.length - 40));

        assertThatThrownBy(() -> readAsLarge(cut)).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("damaged or incomplete").hasMessageContaining("Download it again");
    }

    @Test
    void aWholeDownloadOverFourGigabytesThatCannotBeReadSaysWhatToDoInsteadOfDownloadingItAgain() throws IOException {
        Path whole = zip(Map.of("conversations.json", "[" + GPT.formatted("a") + "]"));
        byte[] bytes = Files.readAllBytes(whole);
        bytes[bytes.length - 22 - 4]++; // nothing is where the end record says
        bytes[bytes.length - 22 + 12] = 0x7f;
        bytes[bytes.length - 22 + 13] = 0x7f;
        bytes[bytes.length - 22 + 14] = 0x7f;
        Path broken = Files.write(dir.resolve("broken.zip"), bytes);

        assertThatThrownBy(() -> readAsLarge(broken)).isInstanceOf(BadRequestException.class)
                .hasMessage(ChatExportReader.LARGE_UNREADABLE);
        assertThatThrownBy(() -> read(broken)).hasMessageContaining("Download it again");
    }

    @Test
    void aCopyUnpackedTwiceFromAPortalDownloadIsDeletedAtOnce() throws IOException {
        byte[] inner = Files.readAllBytes(zip(Map.of("conversations.json", "[" + GPT.formatted("a") + "]")));
        Path portal = dir.resolve("portal.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(portal))) {
            for (String name : List.of("Conversations_a-chatgpt-0001.zip", "Conversations_b-chatgpt-0001.zip")) {
                out.putNextEntry(new ZipEntry(name));
                out.write(inner);
                out.closeEntry();
            }
        }
        long before = copies();
        List<Long> whileReading = new ArrayList<>();

        reader.read(portal, (service, conversation) -> whileReading.add(copies() - before));

        assertThat(whileReading).containsExactly(1L);
        assertThat(copies()).isEqualTo(before);
    }

    private static long copies() {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(f -> f.getFileName().toString().startsWith("promptbackup-chats-")).count();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Reads it as a file over the size from which "large" counts. */
    private void readAsLarge(Path file) {
        ChatExportReader reader = new ChatExportReader(JsonMapper.builder().build());
        reader.largeFrom = 0;
        reader.read(file, (service, conversation) -> { });
    }
}

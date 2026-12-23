package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** An import needs room for its temporary copy of the file: with too little, it says how much and leaves nothing. */
class ChatImportDiskSpaceApiTest extends ApiTestSupport {

    private static final long MB = 1L << 20;

    @AfterEach
    void realDisk() {
        getBean(ImportSpool.class).free = ImportSpool.DISK;
    }

    @Test
    void aFileThereIsNoRoomForIsNotImportedAndTheMessageSaysHowMuchIsNeeded() throws IOException {
        getBean(ImportSpool.class).free = folder -> 100 * MB;
        List<Path> before = copies();

        MvcTestResult result = upload(download());

        assertThat(result).hasStatus(507);
        assertThat(ApiTestSupport.<String>read(result, "$.detail"))
                .startsWith("There isn't enough free space to import this file: PromptBackup needs 257 MB free on the "
                        + "drive of its temporary folder")
                .contains("only 100 MB is free", "Nothing was imported.");
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
        assertThat(copies()).isEqualTo(before);
    }

    @Test
    void aDriveThatFillsWhileTheCopyIsWrittenStopsTheImportAndTheCopyIsDeleted() throws IOException {
        AtomicInteger looked = new AtomicInteger();
        getBean(ImportSpool.class).free = folder -> looked.getAndIncrement() == 0 ? 10_000 * MB : 100 * MB;
        List<Path> before = copies();
        byte[] big = new byte[(int) (20 * MB)];
        big[0] = 'P';

        MvcTestResult result = upload(big);

        assertThat(result).hasStatus(507);
        assertThat(ApiTestSupport.<String>read(result, "$.detail")).contains("Nothing was imported.");
        assertThat(copies()).isEqualTo(before);
    }

    private MvcTestResult upload(byte[] body) {
        return mvc.post().uri("/api/import/chats").contentType(MediaType.APPLICATION_OCTET_STREAM).content(body)
                .exchange();
    }

    private static byte[] download() throws IOException {
        return ChatGptPicturesApiTest.zip(Map.of("conversations.json", ChatGptPicturesApiTest.utf8("[]")));
    }

    private static List<Path> copies() throws IOException {
        try (Stream<Path> files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(f -> f.getFileName().toString().startsWith("promptbackup-chats-")).sorted().toList();
        }
    }
}

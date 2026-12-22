package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.kvn.promptstore.web.BadRequestException;
import tools.jackson.databind.json.JsonMapper;

/** Finding a download's files by the id ChatGPT gives them, and what its lists say about them. */
class ChatGptFilesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path dir;

    private ZipFile zip(Map<String, String> entries) throws IOException {
        Path file = dir.resolve("export-" + entries.hashCode() + ".zip");
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (var e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return new ZipFile(file.toFile(), StandardCharsets.UTF_8);
    }

    private static String read(ChatGptFiles files, String id) throws IOException {
        ZipEntry entry = files.find(id).orElseThrow();
        try (InputStream in = files.open(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void findsTheFilesOfA2026DownloadByTheirIdOnly() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("conversations-000.json", "[]");
        entries.put("conversation_asset_file_names.json", """
                {"file_00000000aad871f49969859f2bccd6cb.dat": "IMG_7897.JPG",
                 "file-111aDjU1njXUJLNmUUSD4F.dat": "9f8a1380-40e1-457a-8d88-742adc20908b",
                 "file-0HDUFW2JaMMvCvhqOQsPCGxF.dat": "dalle-generations/bdd53f7d-8240-47c6-9a5d-091f78dbaf75.webp",
                 "file_0000000005987246b06f11c12c4e779f.dat":
                     "6a1c1a89-9b9c-83eb-81b2-46226805d7b3/audio/c8a38444-9b69-44f0-8c15-2be00dcd875e.wav"}""");
        entries.put("file_00000000aad871f49969859f2bccd6cb.dat", "upload");
        entries.put("file-111aDjU1njXUJLNmUUSD4F.dat", "unnamed");
        entries.put("file_0000000005987246b06f11c12c4e779f.dat", "voice");
        entries.put("not-listed/file-Extra1.dat", "in a folder");
        entries.put("file-Extra1.dat", "at the root");
        try (ZipFile zip = zip(entries)) {
            ChatGptFiles files = ChatGptFiles.of(zip, JSON);

            assertThat(read(files, "file_00000000aad871f49969859f2bccd6cb")).isEqualTo("upload");
            assertThat(files.name("file_00000000aad871f49969859f2bccd6cb")).isEqualTo("IMG_7897.JPG");
            assertThat(files.name("file-111aDjU1njXUJLNmUUSD4F")).isNull(); // a bare UUID is no name
            assertThat(files.name("file-0HDUFW2JaMMvCvhqOQsPCGxF")).isNull();
            assertThat(files.indexName("file_0000000005987246b06f11c12c4e779f")).endsWith(".wav");
            assertThat(read(files, "file-Extra1")).isEqualTo("at the root"); // not in the list: the .dat is the link
            assertThat(files.find("file-0HDUFW2JaMMvCvhqOQsPCGxF")).isEmpty(); // listed, but not in the download
            assertThat(files.find("FILE_00000000AAD871F49969859F2BCCD6CB")).isEmpty(); // ids keep their case
            assertThat(files.find("file_00000000aad871f4")).isEmpty(); // nor is a start of one enough
            assertThat(files.find(null)).isEmpty();
        }
    }

    @Test
    void findsTheFilesOfAnOlderDownloadByTheIdTheirNameStartsWith() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("export/conversations.json", "[]");
        entries.put("export/file-K1-kite.webp", "kite");
        entries.put("export/copies/file-K1-kite.webp", "copy");
        entries.put("export/file-K12-other.png", "other");
        entries.put("export/file_0123abcd_notes.txt", "notes");
        entries.put("export/file-Bare", "bare");
        entries.put("export/file-Dot.png", "dot");
        entries.put("export/dalle-generations/bdd53f7d-8240-47c6-9a5d-091f78dbaf75.webp", "no id");
        entries.put("export/file-Both.dat", "exact");
        entries.put("export/file-Both-old.png", "older");
        try (ZipFile zip = zip(entries)) {
            ChatGptFiles files = ChatGptFiles.of(zip, JSON);

            assertThat(read(files, "file-K1")).isEqualTo("kite"); // the export's own folder before a copy in another
            assertThat(read(files, "file-K12")).isEqualTo("other");
            assertThat(read(files, "file_0123abcd")).isEqualTo("notes");
            assertThat(read(files, "file-Bare")).isEqualTo("bare");
            assertThat(read(files, "file-Dot")).isEqualTo("dot");
            assertThat(read(files, "file-Both")).isEqualTo("exact"); // <id>.dat first
            assertThat(files.find("file-K")).isEmpty();
        }
    }

    @Test
    void readsThePicturesChatGptMadeFromTheLibraryList() throws IOException {
        String library = """
                [{"id": {"id": "libfile_1"}, "file_id": "file_gen1", "file_name": "Sample generated artwork.png",
                  "mime_type": "image/png", "library_artifact_type": "image", "origination_message_id": "m1",
                  "origination_thread_id": "conv-1", "image_gen_generation_id": "gen_1",
                  "created_at": "2026-08-01T10:15:30.000000+00:00"},
                 {"file_id": "file_gen2", "file_name": "9f8a1380-40e1-457a-8d88-742adc20908b.png",
                  "origination_thread_id": "conv-1", "image_gen_generation_id": "gen_2",
                  "record_creation_time": "2026-08-02T10:00:00Z"},
                 {"file_id": "file_deleted", "origination_thread_id": "conv-1", "image_gen_generation_id": "gen_3",
                  "deleted_at": "2026-08-03T00:00:00Z"},
                 {"file_id": "file_trashed", "origination_thread_id": "conv-1", "image_gen_generation_id": "gen_4",
                  "trashed_at": "2026-08-03T00:00:00Z"},
                 {"file_id": "file_upload", "file_name": "Holiday.jpg", "origination_thread_id": "conv-1"},
                 {"file_id": "file_elsewhere", "origination_thread_id": "conv-2", "image_gen_generation_id": "gen_5"},
                 42, {"no": "file id"}]""";
        try (ZipFile zip = zip(Map.of("conversations.json", "[]", "library_files.json", library))) {
            ChatGptFiles files = ChatGptFiles.of(zip, JSON);

            assertThat(files.generated("conv-1")).containsExactly(
                    new ChatGptFiles.Generated("conv-1", "file_gen1", "image/png", "m1",
                            Instant.parse("2026-08-01T10:15:30Z")),
                    new ChatGptFiles.Generated("conv-1", "file_gen2", null, null, Instant.parse("2026-08-02T10:00:00Z")));
            assertThat(files.generated("conv-3")).isEmpty();
            assertThat(files.name("file_gen1")).isEqualTo("Sample generated artwork.png");
            assertThat(files.name("file_gen2")).isNull();
            assertThat(files.name("file_upload")).isEqualTo("Holiday.jpg");
        }
        // spelt with a dash, and wrapped in an object
        try (ZipFile zip = zip(Map.of("conversations.json", "[]", "library-files.json",
                "{\"files\": [{\"file_id\": \"file_g\", \"origination_thread_id\": \"c\", "
                        + "\"image_gen_generation_id\": \"gen\"}]}"))) {
            assertThat(ChatGptFiles.of(zip, JSON).generated("c")).extracting(ChatGptFiles.Generated::fileId)
                    .containsExactly("file_g");
        }
    }

    @Test
    void listsItCannotReadAreLeftOutNotFatal() throws IOException {
        try (ZipFile zip = zip(Map.of("conversations.json", "[]", "library_files.json", "[{\"file_id\": ",
                "conversation_asset_file_names.json", "not json", "file-A1.dat", "a"))) {
            ChatGptFiles files = ChatGptFiles.of(zip, JSON);
            assertThat(files.generated("c")).isEmpty();
            assertThat(files.name("file-A1")).isNull();
            assertThat(read(files, "file-A1")).isEqualTo("a");
            assertThat(files.listUnreadable()).isTrue();
        }
        for (Map<String, String> lists : List.of(Map.of("library_files.json", "{\"something\": []}"),
                Map.of("conversation_asset_file_names.json", "[\"a\"]"), Map.of("library_files.json", "\"x\""))) {
            Map<String, String> entries = new LinkedHashMap<>(lists);
            entries.put("conversations.json", "[]");
            try (ZipFile zip = zip(entries)) {
                assertThat(ChatGptFiles.of(zip, JSON).listUnreadable()).as(lists.toString()).isTrue();
            }
        }
        try (ZipFile zip = zip(Map.of("conversations.json", "[]", "library_files.json", "{\"files\": []}",
                "conversation_asset_file_names.json", "{}"))) {
            assertThat(ChatGptFiles.of(zip, JSON).listUnreadable()).isFalse();
        }
        try (ZipFile zip = zip(Map.of("conversations.json", "[]"))) {
            assertThat(ChatGptFiles.of(zip, JSON).listUnreadable()).isFalse();
        }
    }

    // ---------------------------------------------------------------- crafted downloads

    @Test
    void aVeryLongNameIsLeftOutAndCostsAlmostNothing() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("conversations.json", "[]");
        entries.put("a" + "-".repeat(65_000), "long"); // 65,000 prefixes of 32,500 characters on average
        for (char c = 'b'; c <= 'k'; c++) {
            entries.put(c + "-".repeat(20_000), "long too");
        }
        entries.put("l" + "-".repeat(1_023), "1,024 characters");
        entries.put("m" + "-".repeat(1_024), "1,025 characters");
        entries.put("file-K1aB2-" + "x-".repeat(60) + "kite.png", "many dashes after the id");
        try (ZipFile zip = zip(entries)) {
            ChatGptFiles[] files = new ChatGptFiles[1];
            long allocated = allocated(() -> files[0] = ChatGptFiles.of(zip, JSON));
            assertThat(allocated).isLessThan(16L << 20); // the names themselves are 0.5 MB
            assertThat(files[0].find("a")).isEmpty(); // over 1,024 characters: no file of a download is named so
            assertThat(files[0].find("b")).isEmpty();
            ChatGptFiles found = files[0];
            assertThat(read(found, "l")).isEqualTo("1,024 characters");
            assertThat(found.find("m")).isEmpty();
            assertThat(read(found, "file-K1aB2")).isEqualTo("many dashes after the id");
            assertThat(found.find("file-K1aB2-x-x-x-x-x-x-x-x-x-x")).isEmpty(); // only the first few separators
        }
    }

    @Test
    void aLongOriginalNameOrADeepFolderIsStillFound() throws IOException {
        String id = "file-K1aB2C3dE4fG5hI6jK7lM8";
        String original = "Quarterly report for the board, final version with every chart ".repeat(5).strip() + ".png";
        String uploaded = "file_00000000aad871f49969859f2bccd6cb";
        String deep = "user-AbC123/" + "older chats/".repeat(30) + uploaded + "-photo.png";
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("conversations.json", "[]");
        entries.put(id + "-" + original, "legacy");
        entries.put(deep, "deep");
        try (ZipFile zip = zip(entries)) {
            ChatGptFiles files = ChatGptFiles.of(zip, JSON);
            assertThat((id + "-" + original).length()).isGreaterThan(255);
            assertThat(deep.length()).isGreaterThan(255);
            assertThat(read(files, id)).isEqualTo("legacy");
            assertThat(files.name(id)).isEqualTo(original);
            assertThat(read(files, uploaded)).isEqualTo("deep");
        }
    }

    /**
     * Every name the index looks at counts against the budget, and a .zip past it is refused: what the index holds stays
     * within the budget, and the walk keeps no list of the rest. Names too long to be looked at don't count.
     */
    @Test
    void aZipWhoseNamesRunPastTheBudgetIsRefused() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("conversations.json", "[]");
        for (int k = 10; k < 60; k++) {
            entries.put("file-K" + k + "-" + "n".repeat(390) + ".png", "file " + k); // 400 characters each
        }
        entries.put("x" + "-".repeat(20_000), "left out, not counted");
        try (ZipFile zip = zip(entries)) {
            assertThatThrownBy(() -> ChatGptFiles.of(zip, JSON, new ChatGptFiles.Limits(100, 2_000, 10_000)))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("The names of the files in this .zip come to more than 10,000 characters, more than "
                            + "a ChatGPT or Claude download has, so it wasn't read.");

            ChatGptFiles files = ChatGptFiles.of(zip, JSON, new ChatGptFiles.Limits(100, 2_000, 30_000));
            assertThat(read(files, "file-K10")).isEqualTo("file 10");
            assertThat(read(files, "file-K59")).isEqualTo("file 59");
        }
    }

    /** The copy of a file that is found: in the export's own folder, else the shallowest, else the first by name. */
    @Test
    void theExportsOwnCopyOfAFileIsFoundThenTheShallowest() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("other/deep/x/file-A.png", "deep");
        entries.put("file-A.png", "top");
        entries.put("export/file-A.png", "export's");
        entries.put("export/conversations.json", "[]");
        entries.put("b/c/file-B.png", "bc");
        entries.put("b/file-B.png", "b");
        entries.put("z/file-C.png", "z");
        entries.put("a/file-C.png", "a");
        entries.put("file-D.png", "top D");
        entries.put("export/file-D-kite.png", "export's kite");
        entries.put("export/library_files.json", "[]");
        entries.put("library_files.json", "[{\"file_id\": \"file-E\", \"file_name\": \"elsewhere.png\"}]");
        try (ZipFile zip = zip(entries)) {
            ChatGptFiles files = ChatGptFiles.of(zip, JSON);
            assertThat(read(files, "file-A")).isEqualTo("export's");
            assertThat(read(files, "file-A.png")).isEqualTo("export's");
            assertThat(read(files, "file-B")).isEqualTo("b");
            assertThat(read(files, "file-C")).isEqualTo("a");
            assertThat(read(files, "file-D")).isEqualTo("export's kite");
            assertThat(files.name("file-E")).isNull(); // the library list read is the export's own (empty)
        }
    }

    /**
     * The largest index the limits allow (the security review's index-worst-100k.zip, 20,000 of its entries): names of
     * 255 characters that take two bytes each, eight separators within the first 100, every start unique. Each used to
     * cost eight keys; now its name is the only key.
     */
    @Test
    void theIndexOfACraftedZipCostsLittleMoreThanItsNames() throws IOException {
        Path file = dir.resolve("index-worst.zip");
        int count = 20_000;
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("conversations.json"));
            zip.write("[]".getBytes(StandardCharsets.UTF_8));
            for (int k = 0; k < count; k++) {
                StringBuilder name = new StringBuilder();
                for (int shift : new int[] {0, 8, 16}) {
                    name.append((char) (0x4E00 + ((k >> shift) & 0xFF)));
                }
                name.append("\u4E00".repeat(81)).append("-a-b-c-d-e-f-g-h");
                name.append("\u4E01".repeat(255 - name.length()));
                zip.putNextEntry(new ZipEntry(name.toString()));
                zip.closeEntry();
            }
        }
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            long names = zip.stream().mapToLong(e -> 24 + 2L * e.getName().length()).sum(); // as Strings, about
            // what any reader of the .zip pays to walk it: its entries, their names decoded (the index walks it twice)
            long listing = allocated(() -> zip.stream().forEach(e -> e.isDirectory()));
            ChatGptFiles[] files = new ChatGptFiles[1];
            long allocated = allocated(() -> files[0] = ChatGptFiles.of(zip, JSON)) - 2 * listing;
            assertThat(allocated).as("bytes allocated to index %,d names of %,d bytes, past walking them twice (%,d)",
                    count, names, 2 * listing).isLessThan(names / 2); // 111.7 MB, then 12.9 MB before
            String first = zip.stream().map(ZipEntry::getName).filter(n -> n.endsWith("\u4E01")).findFirst()
                    .orElseThrow();
            assertThat(files[0].find(first.substring(0, first.indexOf('-')))).isPresent();
        }
    }

    @Test
    void aZipWithMoreFilesThanADownloadHasIsRefused() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("conversations.json", "[]");
        entries.put("a.png", "a");
        entries.put("b.png", "b");
        try (ZipFile zip = zip(entries)) {
            assertThatThrownBy(() -> ChatGptFiles.of(zip, JSON, new ChatGptFiles.Limits(2, 2_000, 1_000_000))).isInstanceOf(BadRequestException.class)
                    .hasMessage("This .zip holds more than 2 files, more than a ChatGPT or Claude download has, so it "
                            + "wasn't read.");
            assertThat(ChatGptFiles.of(zip, JSON, new ChatGptFiles.Limits(3, 2_000, 1_000_000)).find("a")).isPresent();
        }
    }

    @Test
    void theListsGiveNoMoreThanTheLimitsAndNoEndlessNames() throws IOException {
        StringBuilder made = new StringBuilder("[");
        for (int i = 1; i <= 5; i++) {
            made.append(i > 1 ? "," : "").append("""
                    {"file_id": "file_m%d", "origination_thread_id": "conv-1", "image_gen_generation_id": "g%d"}"""
                    .formatted(i, i));
        }
        made.append(", {\"file_id\": \"file_o\", \"origination_thread_id\": \"conv-2\", "
                + "\"image_gen_generation_id\": \"g\", \"file_name\": \"" + "n".repeat(2_000) + ".png\"}]");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("conversations.json", "[]");
        entries.put("library_files.json", made.toString());
        entries.put("conversation_asset_file_names.json", """
                {"file-a.dat": "a.png", "file-b.dat": {"not": "a name"}, "file-c.dat": "%s.png",
                 "file-d.dat": "d.png", "file-e.dat": "e.png", "file-f.dat": "f.png"}""".formatted("c".repeat(2_000)));
        try (ZipFile zip = zip(entries)) {
            ChatGptFiles files = ChatGptFiles.of(zip, JSON, new ChatGptFiles.Limits(10, 2, 1_000_000));

            assertThat(files.generated("conv-1")).extracting(ChatGptFiles.Generated::fileId)
                    .containsExactly("file_m1", "file_m2");
            assertThat(files.leftOut("conv-1")).isEqualTo(new ChatGptFiles.LeftOut(3, 0)); // past 2 in a chat
            assertThat(files.generated("conv-2")).extracting(ChatGptFiles.Generated::fileId).containsExactly("file_o");
            assertThat(files.leftOut("conv-2").count()).isZero();
            assertThat(files.leftOut(null).count()).isZero();
            assertThat(files.name("file_o")).isNull(); // a 2,000-character name is left out
            assertThat(files.indexName("file-a")).isEqualTo("a.png");
            assertThat(files.indexName("file-b")).isNull();
            assertThat(files.indexName("file-c")).isNull();
            assertThat(files.indexName("file-f")).isEqualTo("f.png");
        }
        try (ZipFile zip = zip(entries)) { // at most as many names and pictures made as entries
            ChatGptFiles files = ChatGptFiles.of(zip, JSON, new ChatGptFiles.Limits(3, 5, 1_000_000));
            assertThat(files.generated("conv-1")).hasSize(3);
            assertThat(files.leftOut("conv-1")).isEqualTo(new ChatGptFiles.LeftOut(0, 2)); // past 3 in the download
            assertThat(files.leftOut("conv-2")).isEqualTo(new ChatGptFiles.LeftOut(0, 1));
            assertThat(files.indexName("file-a")).isEqualTo("a.png");
            assertThat(files.indexName("file-e")).isEqualTo("e.png");
            assertThat(files.indexName("file-f")).isNull(); // the fourth name (a, d, e, f): past the limit of 3
        }
    }

    @Test
    void onlyTheShapesOfRealIdsAreNoName() {
        assertThat(ChatGptFiles.named("file-K1aB2cD3eF4gH5iJ6kL7mN.png")).isFalse();
        assertThat(ChatGptFiles.named("file_00000000ab12cd34ef56ab12cd34ef56")).isFalse();
        assertThat(ChatGptFiles.named("0f8fad5b-d9cb-469f-a165-70867728950e.webp")).isFalse();
        assertThat(ChatGptFiles.named("file-report.png")).isTrue(); // a person's name for a file
        assertThat(ChatGptFiles.named("File_Q3.pdf")).isTrue();
        assertThat(ChatGptFiles.named("FILE_00000000AB12CD34EF56AB12CD34EF56")).isTrue();
        assertThat(ChatGptFiles.named(" ")).isFalse();
    }

    @Test
    void aNameIsLoggedOnOneLineAsItCanBeShown() {
        assertThat(ChatGptFiles.forLog("a\r\nb\tc\u0000d\u0085e\u2028f\u2029g\u202Eh\u200Bi caf\u00e9 \uD83D\uDE02"))
                .isEqualTo("a??b?c?d?e?f?g?h?i caf\u00e9 \uD83D\uDE02");
        assertThat(ChatGptFiles.forLog("x".repeat(400))).hasSize(301).endsWith("x\u2026");
        assertThat(ChatGptFiles.forLog(null)).isNull();
    }

    /** Bytes this thread allocates while {@code work} runs: no garbage collection needed to tell. */
    private static long allocated(Runnable work) {
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        long before = threads.getThreadAllocatedBytes(thread);
        work.run();
        return threads.getThreadAllocatedBytes(thread) - before;
    }
}

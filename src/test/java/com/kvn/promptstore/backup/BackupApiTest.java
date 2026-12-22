package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

class BackupApiTest extends ApiTestSupport {

    /** promptstore.backup.dir in ApiTestSupport. */
    private static final Path DIR = Path.of("target/test-backups");

    private static final String CRLF_PROMPT = "naïve 🚀 retry?\r\n\tsecond line\r\n";

    private long promptId;
    private long promotedNoteId;

    @BeforeEach
    void cleanDirAndSeed() throws IOException {
        Files.createDirectories(DIR);
        try (Stream<Path> files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                Files.delete(f);
            }
        }
        postJson("/api/workspaces", Map.of("name", "alpha", "description", "Alpha project", "path", "C:/code/alpha"));
        Map<String, Object> p1 = new HashMap<>(Map.of("workspace", "alpha", "prompt", CRLF_PROMPT,
                "response", "## Use a DLT\r\n", "model", "gpt-5.1", "source", "copilot-mcp",
                "conversationId", "conv-1", "tags", List.of("kafka", "retry")));
        promptId = readLong(postJson("/api/prompts", p1), "$.id");
        postJson("/api/prompts", Map.of("workspace", "beta", "prompt", "second", "response", ""));
        postJson("/api/notes", Map.of("workspace", "alpha", "notebook", "Ideas", "title", "Idea", "content",
                "  keep *this*  ", "tags", List.of("idea")));
        promotedNoteId = readLong(postJson("/api/prompts/" + promptId + "/promote", Map.of()), "$.id");
    }

    private byte[] export() throws Exception {
        MvcTestResult result = mvc.get().uri("/api/backup/export").exchange();
        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getContentType()).isEqualTo("application/gzip");
        assertThat(result.getResponse().getHeader("Content-Disposition"))
                .matches("attachment; filename=\"promptbackup-\\d{8}-\\d{6}\\.json\\.gz\"");
        return result.getResponse().getContentAsByteArray();
    }

    private MvcTestResult importBytes(byte[] body, MediaType type) {
        return mvc.post().uri("/api/backup/import").contentType(type).content(body).exchange();
    }

    private static long count(MvcTestResult result, String field) {
        return readLong(result, "$." + field);
    }

    @Test
    void exportRestoredIntoAnEmptyDatabaseKeepsEverythingVerbatim() throws Exception {
        var originalPrompt = get("/api/prompts/{id}", promptId);
        var originalNote = get("/api/notes/{id}", promotedNoteId);
        byte[] gz = export();

        jdbc.sql("TRUNCATE workspace CASCADE").update(); // ids keep counting: restored rows get new ids
        var restored = importBytes(gz, MediaType.parseMediaType("application/gzip"));

        assertThat(restored).hasStatusOk();
        assertThat(count(restored, "workspacesCreated")).isEqualTo(2);
        assertThat(count(restored, "notebooksCreated")).isEqualTo(2);
        assertThat(count(restored, "promptsImported")).isEqualTo(2);
        assertThat(count(restored, "notesImported")).isEqualTo(2);

        long newPromptId = jdbc.sql("select id from prompt_entry where conversation_id = 'conv-1'").query(Long.class).single();
        assertThat(newPromptId).isNotEqualTo(promptId);
        var prompt = get("/api/prompts/{id}", newPromptId);
        for (String field : List.of("prompt", "response", "model", "source", "conversationId", "workspace", "createdAt",
                "updatedAt")) {
            assertThat(value(prompt, "$." + field)).as(field).isEqualTo(read(originalPrompt, "$." + field));
        }
        assertThat((String) read(prompt, "$.prompt")).isEqualTo(CRLF_PROMPT);
        assertThat(list(prompt, "$.tags")).containsExactly("kafka", "retry");

        long newNoteId = jdbc.sql("select id from note where source_prompt_id is not null").query(Long.class).single();
        var note = get("/api/notes/{id}", newNoteId);
        assertThat(readLong(note, "$.sourcePromptId")).isEqualTo(newPromptId);
        for (String field : List.of("title", "content", "notebook", "sourcePrompt", "source", "model", "createdAt")) {
            assertThat(value(note, "$." + field)).as(field).isEqualTo(read(originalNote, "$." + field));
        }
        var ideas = jdbc.sql("select n.content from note n join notebook b on b.id = n.notebook_id where b.name = 'Ideas'")
                .query(String.class).single();
        assertThat(ideas).isEqualTo("  keep *this*  ");
        var alpha = jdbc.sql("select description || '|' || path from workspace where name = 'alpha'").query(String.class).single();
        assertThat(alpha).isEqualTo("Alpha project|C:/code/alpha");
    }

    @Test
    void importingTheSameExportAgainAddsNothing() throws Exception {
        var again = importBytes(export(), MediaType.parseMediaType("application/gzip"));
        assertThat(again).hasStatusOk();
        assertThat(count(again, "workspacesCreated")).isZero();
        assertThat(count(again, "promptsImported")).isZero();
        assertThat(count(again, "promptsSkipped")).isEqualTo(2);
        assertThat(count(again, "notesImported")).isZero();
        assertThat(count(again, "notesSkipped")).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from note").query(Long.class).single()).isEqualTo(2L);
    }

    @Test
    void plainJsonIsAcceptedAndOtherFilesAreRejected() throws Exception {
        byte[] json;
        try (var in = new GZIPInputStream(new ByteArrayInputStream(export()))) {
            json = in.readAllBytes();
        }
        assertThat(new String(json, java.nio.charset.StandardCharsets.UTF_8)).contains("\"format\":\"promptbackup-export\"");
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        assertThat(importBytes(json, MediaType.APPLICATION_JSON)).hasStatusOk();
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(2L);

        var wrongFormat = importBytes("{\"format\":\"something-else\",\"version\":1}".getBytes(), MediaType.APPLICATION_JSON);
        assertThat(wrongFormat).hasStatus(400);
        assertThat((String) read(wrongFormat, "$.detail")).contains("PromptBackup export");
        assertThat(importBytes("not json at all".getBytes(), MediaType.APPLICATION_OCTET_STREAM)).hasStatus(400);

        // read as it streams in: damaged gzip data is still noticed, also past the end of the JSON
        byte[] gz = export();
        var cut = importBytes(java.util.Arrays.copyOf(gz, gz.length / 2), MediaType.APPLICATION_OCTET_STREAM);
        assertThat(cut).hasStatus(400);
        assertThat((String) read(cut, "$.detail")).startsWith("This file is not a PromptBackup export: its compressed "
                + "(gzip) data is damaged.");
        byte[] badCrc = gz.clone();
        badCrc[badCrc.length - 6] ^= 0x01; // the gzip trailer's checksum, read after the JSON
        var crc = importBytes(badCrc, MediaType.APPLICATION_OCTET_STREAM);
        assertThat(crc).hasStatus(400);
        assertThat((String) read(crc, "$.detail")).contains("is damaged");
    }

    @Test
    void attachmentsTravelWithTheExportAndNotesStillShowThem() throws Exception {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 42, 43, 44};
        var uploaded = mvc.post().uri("/api/attachments?filename=chart&sourceUrl=https://cdn.example/chart.png")
                .contentType("image/png").content(png).exchange();
        String url = read(uploaded, "$.url");
        String content = "Chart:\n\n![chart](" + url + ")\n";
        postJson("/api/notes", Map.of("workspace", "alpha", "title", "With chart", "content", content));
        jdbc.sql("update attachment set created_at = timestamptz '2026-01-02 03:04:05+00'").update();
        byte[] gz = export();

        jdbc.sql("TRUNCATE workspace, attachment CASCADE").update();
        var restored = importBytes(gz, MediaType.parseMediaType("application/gzip"));
        assertThat(restored).hasStatusOk();
        assertThat(count(restored, "attachmentsImported")).isEqualTo(1);
        assertThat(count(restored, "attachmentsSkipped")).isZero();

        assertThat(jdbc.sql("select content from note where title = 'With chart'").query(String.class).single())
                .isEqualTo(content);
        var served = get(url);
        assertThat(served).hasStatusOk();
        assertThat(served.getResponse().getContentAsByteArray()).isEqualTo(png);
        assertThat(jdbc.sql("select source_url || '|' || filename || '|' || (created_at = timestamptz '2026-01-02 03:04:05+00')"
                + " from attachment").query(String.class).single()).isEqualTo("https://cdn.example/chart.png|chart.png|true");

        var again = importBytes(gz, MediaType.parseMediaType("application/gzip"));
        assertThat(count(again, "attachmentsImported")).isZero();
        assertThat(count(again, "attachmentsSkipped")).isEqualTo(1);
    }

    /** A picture of {@code size} bytes: a PNG signature, then random bytes. */
    static byte[] picture(int size, long seed) {
        byte[] data = new byte[size];
        new java.util.Random(seed).nextBytes(data);
        System.arraycopy(new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10}, 0, data, 0, 8);
        return data;
    }

    private String upload(byte[] data, String name) {
        var stored = mvc.post().uri("/api/attachments?filename=" + name).contentType("image/png").content(data).exchange();
        assertThat(stored).hasStatus(201);
        return read(stored, "$.id");
    }

    private static String unzip(byte[] gz) throws IOException {
        try (var in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @Test
    void theExportReadsPicturesAPieceAtATimeAndIsTheFormatEarlierVersionsWriteAndRead() throws Exception {
        byte[] large = picture(3 * (1 << 20) + 7, 1); // more than three of the pieces a stored file is read in
        byte[] small = picture(40, 2);
        String largeId = upload(large, "large");
        String smallId = upload(small, "small");
        postJson("/api/notes", Map.of("workspace", "alpha", "title", "Pictures", "content",
                "![a](/api/attachments/" + largeId + "/large.png) ![b](/api/attachments/" + smallId + "/small.png)"));

        String text = unzip(export());
        // read the way 1.25.0 reads a backup: the whole document at once, pictures and all
        BackupDocument doc = json.readValue(text, BackupDocument.class);
        assertThat(doc.format()).isEqualTo(BackupDocument.FORMAT);
        assertThat(doc.version()).isEqualTo(2);
        Map<String, byte[]> bytes = new HashMap<>();
        doc.attachments().forEach(a -> bytes.put(a.id(), a.data()));
        assertThat(bytes).containsOnlyKeys(largeId, smallId);
        assertThat(bytes.get(largeId)).isEqualTo(large);
        assertThat(bytes.get(smallId)).isEqualTo(small);
        assertThat(doc.attachments()).extracting(BackupDocument.AttachmentRow::filename)
                .containsExactlyInAnyOrder("large.png", "small.png");
        // and written exactly as the whole document would be: same fields, order, nulls, dates and base64
        assertThat(text).isEqualTo(json.writeValueAsString(doc));
    }

    private static byte[] gzip(String text) throws IOException {
        var packed = new java.io.ByteArrayOutputStream();
        try (var gz = new java.util.zip.GZIPOutputStream(packed)) {
            gz.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return packed.toByteArray();
    }

    /** What a backup written by 1.25.0 holds, as that version wrote it: the whole document at once. */
    private String asWrittenBy1250() throws Exception {
        return json.writeValueAsString(json.readValue(unzip(export()), BackupDocument.class));
    }

    private List<String> leftInTheBackupsFolder() throws IOException {
        try (Stream<Path> files = Files.list(DIR)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".tmp")).toList();
        }
    }

    @Test
    void aBackupMadeBy1250IsRestoredWithEverythingInItWhateverOrderItsPartsComeIn() throws Exception {
        byte[] large = picture(2 * (1 << 20) + 3, 3);
        byte[] small = picture(64, 4);
        String largeId = upload(large, "large");
        String smallId = upload(small, "small");
        postJson("/api/notes", Map.of("workspace", "alpha", "title", "Pictures", "content",
                "![a](/api/attachments/" + largeId + "/large.png) ![b](/api/attachments/" + smallId + "/small.png)"));
        String text = asWrittenBy1250();
        // the same document with the pictures first, and each picture's data before its other fields
        var doc = (tools.jackson.databind.node.ObjectNode) json.readTree(text);
        var reordered = json.createObjectNode();
        var pictures = json.createArrayNode();
        for (var a : doc.get("attachments")) {
            var turned = json.createObjectNode();
            turned.set("data", a.get("data"));
            a.properties().forEach(e -> { if (!e.getKey().equals("data")) turned.set(e.getKey(), e.getValue()); });
            pictures.add(turned);
        }
        reordered.set("attachments", pictures);
        doc.properties().forEach(e -> { if (!e.getKey().equals("attachments")) reordered.set(e.getKey(), e.getValue()); });
        List<String> before = jdbc.sql("select prompt || '|' || response from prompt_entry order by prompt")
                .query(String.class).list();
        String pictureRows = "select sha256 || '|' || content_type || '|' || filename || '|' || size_bytes || '|' || "
                + "coalesce(source_url, '-') || '|' || extract(epoch from created_at) from attachment order by sha256";
        List<String> picturesBefore = jdbc.sql(pictureRows).query(String.class).list();

        for (String file : List.of(text, json.writeValueAsString(reordered))) {
            jdbc.sql("TRUNCATE workspace, attachment CASCADE").update();
            var restored = importBytes(gzip(file), MediaType.parseMediaType("application/gzip"));
            assertThat(restored).hasStatusOk();
            assertThat(count(restored, "attachmentsImported")).isEqualTo(2);
            assertThat(count(restored, "promptsImported")).isEqualTo(2);
            assertThat(count(restored, "notesImported")).isEqualTo(3);
            assertThat(jdbc.sql("select prompt || '|' || response from prompt_entry order by prompt").query(String.class)
                    .list()).isEqualTo(before);
            assertThat(jdbc.sql("select data from attachment where sha256 = :id").param("id", largeId)
                    .query(byte[].class).single()).isEqualTo(large);
            assertThat(jdbc.sql("select data from attachment where sha256 = :id").param("id", smallId)
                    .query(byte[].class).single()).isEqualTo(small);
            assertThat(jdbc.sql("select filename from attachment order by filename").query(String.class).list())
                    .containsExactly("large.png", "small.png");
            assertThat(jdbc.sql(pictureRows).query(String.class).list()).as("type, name, size, source and time too")
                    .isEqualTo(picturesBefore);
        }
        // pictures already here are skipped, not read again
        var again = importBytes(gzip(text), MediaType.parseMediaType("application/gzip"));
        assertThat(count(again, "attachmentsSkipped")).isEqualTo(2);
        assertThat(leftInTheBackupsFolder()).as("nothing read through the disk is left behind").isEmpty();
    }

    @Test
    void aDamagedPictureRestoresNothingAtAllAndAnEmptyFileSaysSo() throws Exception {
        String damaged = """
                {"format":"promptbackup-export","version":2,"workspaces":[{"id":7,"name":"restored-ws"}],
                 "prompts":[{"id":1,"workspaceId":7,"prompt":"restored prompt","response":"r"}],
                 "attachments":[{"id":"%s","contentType":"image/png","filename":"x.png","data":"iVBORw0KGgo="}]}"""
                .formatted("0".repeat(64));
        var bad = importBytes(gzip(damaged), MediaType.parseMediaType("application/gzip"));
        assertThat(bad).hasStatus(400);
        assertThat((String) read(bad, "$.detail")).contains("is damaged (its bytes hash to");
        assertThat(jdbc.sql("select count(*) from prompt_entry where prompt = 'restored prompt'").query(Long.class)
                .single()).as("all or nothing").isZero();
        assertThat(jdbc.sql("select count(*) from workspace where name = 'restored-ws'").query(Long.class).single())
                .isZero();
        String noData = damaged.replace("\"data\":\"iVBORw0KGgo=\"", "\"data\":null");
        var none = importBytes(noData.getBytes(), MediaType.APPLICATION_JSON);
        assertThat(none).hasStatus(400);
        assertThat((String) read(none, "$.detail")).isEqualTo("Attachment " + "0".repeat(64) + " in the export has no data");

        String notAList = damaged.replace("\"attachments\":[", "\"attachments\":").replace("}]}", "}}");
        var odd = importBytes(notAList.getBytes(), MediaType.APPLICATION_JSON);
        assertThat(odd).hasStatus(400);
        assertThat((String) read(odd, "$.detail")).isEqualTo("This file is not a PromptBackup export: its attachments "
                + "aren't in the form PromptBackup writes them");

        // a picture with its data twice: the last one counts, as when the whole file was read at once (1.25.0)
        String twice = damaged.replace("\"data\":\"iVBORw0KGgo=\"", "\"data\":\"AAAA\",\"data\":\"iVBORw0KGgo=\"");
        var doubled = importBytes(gzip(twice), MediaType.parseMediaType("application/gzip"));
        assertThat(doubled).hasStatus(400);
        assertThat((String) read(doubled, "$.detail")).as("the bytes of the last data")
                .contains("is damaged (its bytes hash to %s)".formatted("4c4b6a3be1314ab86138bef4314dde022e600960d8689a2c8f8631802d20dab6"));

        var empty = importBytes(new byte[0], MediaType.APPLICATION_OCTET_STREAM);
        assertThat(empty).hasStatus(400);
        assertThat((String) read(empty, "$.detail")).isEqualTo("The file is empty");
        assertThat(leftInTheBackupsFolder()).as("nothing read through the disk is left behind").isEmpty();
    }

    @Test
    void damagedAttachmentsAndUnknownVersionsAreRejectedButVersion1IsRead() {
        String v1 = """
                {"format":"promptbackup-export","version":1,"workspaces":[{"id":7,"name":"old"}],
                 "notes":[{"id":1,"workspaceId":7,"notebookId":99,"title":"T","content":"from v1"}]}""";
        var old = importBytes(v1.getBytes(), MediaType.APPLICATION_JSON);
        assertThat(old).hasStatusOk();
        assertThat(count(old, "notesImported")).isEqualTo(1);
        assertThat(count(old, "attachmentsImported")).isZero();

        var future = importBytes("{\"format\":\"promptbackup-export\",\"version\":3}".getBytes(), MediaType.APPLICATION_JSON);
        assertThat(future).hasStatus(400);
        assertThat((String) read(future, "$.detail")).contains("versions 1 to 2");

        String damaged = """
                {"format":"promptbackup-export","version":2,"attachments":[{"id":"%s","contentType":"image/png",
                 "filename":"x.png","data":"iVBORw0KGgo="}]}""".formatted("0".repeat(64));
        var bad = importBytes(damaged.getBytes(), MediaType.APPLICATION_JSON);
        assertThat(bad).hasStatus(400);
        assertThat((String) read(bad, "$.detail")).contains("damaged");
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();
    }

    @Test
    void backupNowWritesAGzipFileAndNeverDeletesOlderOnes() throws Exception {
        for (int i = 10; i < 30; i++) {
            Files.writeString(DIR.resolve("promptbackup-20200101-0000" + i + ".json.gz"), "old");
        }
        Files.writeString(DIR.resolve("my-notes.txt"), "not a backup");

        var run = mvc.post().uri("/api/backup/run").exchange();
        assertThat(run).hasStatus(201);
        String name = read(run, "$.name");
        assertThat(name).matches("promptbackup-\\d{8}-\\d{6}(-\\d+)?\\.json\\.gz");

        try (Stream<Path> files = Files.list(DIR)) {
            List<String> names = files.map(p -> p.getFileName().toString()).sorted().toList();
            assertThat(names).contains(name, "my-notes.txt", "promptbackup-20200101-000010.json.gz",
                    "promptbackup-20200101-000029.json.gz");
            assertThat(names.stream().filter(n -> n.startsWith("promptbackup-")).count()).isEqualTo(21);
        }
        try (var in = new GZIPInputStream(Files.newInputStream(DIR.resolve(name)))) {
            assertThat(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).contains("conv-1");
        }

        var list = get("/api/backup/files");
        assertThat(list).hasStatusOk();
        assertThat((String) read(list, "$.files[0].name")).isEqualTo(name);
        assertThat(readLong(list, "$.files.length()")).isEqualTo(21);
        assertThat(list.getResponse().getContentAsString()).doesNotContain("\"keep\"");
        assertThat((String) read(list, "$.directory")).endsWith("test-backups");
    }

    @Test
    void aBackupFileCanBeDeletedButNothingElseInTheFolder() throws Exception {
        String name = read(mvc.post().uri("/api/backup/run").exchange(), "$.name");
        Files.writeString(DIR.resolve("my-notes.txt"), "not a backup");

        assertThat(mvc.delete().uri("/api/backup/files/{name}", name).exchange()).hasStatus(204);
        assertThat(DIR.resolve(name)).doesNotExist();
        assertThat(readLong(get("/api/backup/files"), "$.files.length()")).isZero();

        var again = mvc.delete().uri("/api/backup/files/{name}", name).exchange();
        assertThat(again).hasStatus(404);
        assertThat((String) read(again, "$.detail")).contains(name);
        assertThat(mvc.delete().uri("/api/backup/files/{name}", "my-notes.txt").exchange()).hasStatus(404);
        assertThat(mvc.delete().uri("/api/backup/files/{name}", "..\\..\\pom.xml").exchange()).hasStatus(404);
        assertThat(DIR.resolve("my-notes.txt")).exists();
        assertThat(Path.of("pom.xml")).exists();
    }

    @Test
    void aBackupFileCanBeDownloadedAndRestored() throws Exception {
        String name = read(mvc.post().uri("/api/backup/run").exchange(), "$.name");

        var download = get("/api/backup/files/{name}", name);
        assertThat(download).hasStatusOk();
        assertThat(download.getResponse().getContentAsByteArray()).isEqualTo(Files.readAllBytes(DIR.resolve(name)));
        assertThat(download.getResponse().getContentType()).isEqualTo("application/gzip");
        assertThat(download.getResponse().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"" + name + "\"");
        assertThat(download.getResponse().getContentLengthLong()).isEqualTo(Files.size(DIR.resolve(name)));

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        var restored = mvc.post().uri("/api/backup/files/{name}/restore", name).exchange();
        assertThat(restored).hasStatusOk();
        assertThat(count(restored, "promptsImported")).isEqualTo(2);

        assertThat(get("/api/backup/files/{name}", "..\\..\\pom.xml")).hasStatus(404);
        assertThat(get("/api/backup/files/{name}", "my-notes.txt")).hasStatus(404);
    }
}

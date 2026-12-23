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

    private static final String HEAD = "{\"format\":\"promptbackup-export\",\"version\":2,"
            + "\"workspaces\":[{\"id\":1,\"name\":\"from-the-file\"}],";

    private static final String FIELD_TWICE = "This file is not a PromptBackup export: it has the same field twice in one"
            + " item (line ";

    /** Text {@code chunk} repeated until it is {@code total} bytes. */
    private record Repeat(String chunk, long total) {
    }

    /** A gzip file of these parts: text, or text {@link Repeat repeated}. */
    private static byte[] packed(Object... parts) throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        try (var gz = new java.util.zip.GZIPOutputStream(out, 1 << 16)) {
            for (Object part : parts) {
                if (part instanceof Repeat r) {
                    byte[] chunk = r.chunk().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    for (long left = r.total(); left > 0; left -= chunk.length) {
                        gz.write(chunk, 0, (int) Math.min(chunk.length, left));
                    }
                } else {
                    gz.write(((String) part).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        }
        return out.toByteArray();
    }

    /** What this thread has asked of the heap so far, garbage included: what a request takes, whatever the heap. */
    private static long allocated() {
        return ((com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean())
                .getCurrentThreadAllocatedBytes();
    }

    private long workspacesNamed(String name) {
        return jdbc.sql("select count(*) from workspace where name = ?").param(name).query(Long.class).single();
    }

    @Test
    void whatAnExportHasThatPromptBackupNeverWritesIsReadPastNeverKept() throws Exception {
        // 2,000,000 empty lists under a name of its own (security review r2: held as they were read, they filled the
        // service's memory from a 29 KB file)
        byte[] r2 = packed(HEAD + "\"x\":[", new Repeat("[],".repeat(10_000), 6_000_000), "[]]}");

        long before = allocated();
        MvcTestResult restored = importBytes(r2, MediaType.parseMediaType("application/gzip"));
        long made = allocated() - before;

        assertThat(restored).hasStatusOk();
        assertThat(workspacesNamed("from-the-file")).isEqualTo(1);
        assertThat(made).as("bytes asked of the heap while reading it").isLessThan(64L << 20);
    }

    @Test
    void aPictureWithAFieldLongerThanPromptBackupEverWritesIsRefusedBeforeItFillsTheMemory() throws Exception {
        // its type, name and address 8,000,000 characters each (security review r1b: held at once, four such fields
        // ran the service out of memory); stored ones have at most 2,000
        Repeat eight = new Repeat("abcdef0123456789", 8_000_000);
        byte[] r1b = packed(HEAD + "\"attachments\":[{\"id\":\"" + "0".repeat(64) + "\",\"contentType\":\"", eight,
                "\",\"filename\":\"", eight, "\",\"sourceUrl\":\"", eight, "\",\"data\":\"iVBORw0KGgo=\"}]}");

        long before = allocated();
        MvcTestResult refused = importBytes(r1b, MediaType.parseMediaType("application/gzip"));
        long made = allocated() - before;

        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).isEqualTo("This file is not a PromptBackup export: an "
                + "attachment in it has a field longer than 64 KB, which PromptBackup never writes");
        assertThat(made).as("bytes asked of the heap while reading it").isLessThan(64L << 20);
        assertThat(workspacesNamed("from-the-file")).as("nothing restored").isZero();
        assertThat(leftInTheBackupsFolder()).isEmpty();
    }

    @Test
    void aPictureWithThousandsOfLongFieldNamesIsRefusedAtTheFirstLongOne() throws Exception {
        // re-review M1: an attachment with 12,000 field names of 49,000 characters, read past whole, had every name
        // held (to tell a field twice): a 512 MB service ran out of memory. A picture as PromptBackup writes it has
        // a few fields with short names, each one value: each is read that way, in both reads of the file
        var out = new java.io.ByteArrayOutputStream();
        try (var gz = new java.util.zip.GZIPOutputStream(out, 1 << 16)) {
            gz.write((HEAD + "\"attachments\":[{").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] pad = "a".repeat(49_000).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            for (int i = 0; i < 12_000; i++) {
                gz.write((i == 0 ? "\"" : ",\"").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                gz.write(pad);
                gz.write((i + "\":0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            gz.write("}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] file = out.toByteArray();
        String said = "This file is not a PromptBackup export: an attachment in it has a field name longer than 100 "
                + "characters, which PromptBackup never writes";

        long before = allocated();
        MvcTestResult refused = importBytes(file, MediaType.parseMediaType("application/gzip"));
        long made = allocated() - before;

        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).isEqualTo(said);
        assertThat(made).as("bytes asked of the heap while reading it").isLessThan(64L << 20);
        assertThat(workspacesNamed("from-the-file")).as("nothing restored").isZero();
        // and as a copy from another PC (its own limits on the rest of the file)
        BackupFiles files = getBean(BackupFiles.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> getBean(BackupService.class).restore(
                () -> new ByteArrayInputStream(file), 128L << 20, files.scratch())).hasMessage(said);
        assertThat(leftInTheBackupsFolder()).isEmpty();
    }

    @Test
    void aPictureWithMoreFieldsThanPromptBackupWritesOrAListOrObjectInAFieldIsRefused() throws Exception {
        String id = "\"id\":\"" + "0".repeat(64) + "\"";
        StringBuilder many = new StringBuilder(id);
        for (int i = 1; i <= 20; i++) {
            many.append(",\"f").append(i).append("\":0");
        }
        Map<String, String> files = Map.of(
                "{" + many + "}", "an attachment in it has more than 20 fields",
                "{" + id + ",\"x\":{\"a\":1},\"data\":\"iVBORw0KGgo=\"}", "an attachment in it has a list or an "
                        + "object in a field",
                "{" + id + ",\"x\":[1],\"data\":\"iVBORw0KGgo=\"}", "an attachment in it has a list or an object in "
                        + "a field");
        for (var file : files.entrySet()) {
            MvcTestResult refused = importBytes(packed(HEAD + "\"attachments\":[" + file.getKey() + "]}"),
                    MediaType.parseMediaType("application/gzip"));
            assertThat(refused).as(file.getKey()).hasStatus(400);
            assertThat((String) read(refused, "$.detail")).isEqualTo("This file is not a PromptBackup export: "
                    + file.getValue() + ", which PromptBackup never writes");
        }
        assertThat(workspacesNamed("from-the-file")).as("nothing restored").isZero();
    }

    @Test
    void thePicturesAreCheckedAgainWhenTheyAreRead() throws Exception {
        // the second read of the file (its pictures) checks each as the first did, whatever it reads
        String id = "\"id\":\"" + "0".repeat(64) + "\"";
        byte[] first = packed(HEAD + "\"attachments\":[{" + id + ",\"data\":\"iVBORw0KGgo=\"}]}");
        byte[] second = packed(HEAD + "\"attachments\":[{" + id + ",\"x\":{\"a\":1},\"data\":\"iVBORw0KGgo=\"}]}");
        int[] opened = new int[1];
        BackupService.Source changing = () -> new ByteArrayInputStream(opened[0]++ == 0 ? first : second);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> getBean(BackupService.class).restore(changing,
                Long.MAX_VALUE, getBean(BackupFiles.class).scratch()))
                .hasMessage("This file is not a PromptBackup export: an attachment in it has a list or an object in a "
                        + "field, which PromptBackup never writes");
        assertThat(opened[0]).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();
    }

    /** {@code bytes}, then {@code failure} after {@code from} of them. */
    private static java.io.InputStream failingAfter(byte[] bytes, int from, IOException failure) {
        return new java.io.FilterInputStream(new ByteArrayInputStream(bytes)) {
            private int read;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (read >= from) {
                    throw failure;
                }
                int n = super.read(b, off, Math.min(len, from - read));
                read += Math.max(n, 0);
                return n;
            }
        };
    }

    @Test
    void aBackupThatCantBeReadIsNeverSaidToBeDamaged() throws Exception {
        // code review nit 12: a file that can't be opened, or a drive that fails part way, isn't a damaged backup
        postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "p", "response", "r"));
        upload(picture(200_000, 6), "one");
        byte[] gz = export();
        byte[] plain = unzip(gz).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        IOException unreadable = new IOException("The device is not ready");
        int[] opened = new int[1];
        Map<String, BackupService.Source> failing = new java.util.LinkedHashMap<>();
        failing.put("on opening it", () -> {
            throw unreadable;
        });
        failing.put("part way through the gzip file", () -> failingAfter(gz, gz.length / 2, unreadable));
        failing.put("part way through the JSON file", () -> failingAfter(plain, plain.length / 2, unreadable));
        failing.put("part way through its pictures", () -> opened[0]++ == 0 ? new ByteArrayInputStream(gz)
                : failingAfter(gz, gz.length / 2, unreadable));
        BackupService service = getBean(BackupService.class);
        for (var source : failing.entrySet()) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.restore(source.getValue(), Long.MAX_VALUE,
                    getBean(BackupFiles.class).scratch())).as(source.getKey())
                    .isInstanceOf(java.io.UncheckedIOException.class).hasRootCauseMessage("The device is not ready");
        }
        assertThat(opened[0]).as("the pictures are read on the second opening").isEqualTo(2);
    }

    @Test
    void anExportIsDownloadedFromPromptBackupsOwnPageNeverFromAnotherSite() {
        // security review hardening: a link on another site (no Origin header on a download) made this PC write out
        // every chat; the browser says where a request comes from in Sec-Fetch-Site
        MvcTestResult refused = mvc.get().uri("/api/backup/export").header("Sec-Fetch-Site", "cross-site").exchange();
        assertThat(refused).hasStatus(403);
        assertThat((String) read(refused, "$.detail")).isEqualTo("A backup is downloaded only from PromptBackup's own "
                + "page: open PromptBackup on this computer and choose Download export under Backup & restore.");
        assertThat(refused.getResponse().getContentType()).doesNotContain("gzip");

        // its own page (same-origin), the address typed in (none), and tools that send no such header
        for (String site : new String[] {"same-origin", "none", null}) {
            var request = mvc.get().uri("/api/backup/export");
            MvcTestResult ok = (site == null ? request : request.header("Sec-Fetch-Site", site)).exchange();
            assertThat(ok).as(String.valueOf(site)).hasStatusOk();
            assertThat(ok.getResponse().getContentType()).isEqualTo("application/gzip");
        }
    }

    @Test
    void aBackupOfTheFolderIsDownloadedFromPromptBackupsOwnPageNeverFromAnotherSite() {
        // re-review: the same as an export, for the backups Back up now wrote (their names are dates, easy to guess)
        String name = read(mvc.post().uri("/api/backup/run").exchange(), "$.name");
        MvcTestResult refused = mvc.get().uri("/api/backup/files/{name}", name).header("Sec-Fetch-Site", "cross-site")
                .exchange();
        assertThat(refused).hasStatus(403);
        assertThat((String) read(refused, "$.detail")).isEqualTo("A backup is downloaded only from PromptBackup's own "
                + "page: open PromptBackup on this computer and choose Download next to it under Backup & restore.");
        assertThat(refused.getResponse().getContentType()).doesNotContain("gzip");

        for (String site : new String[] {"same-origin", "none", null}) {
            var request = mvc.get().uri("/api/backup/files/{name}", name);
            MvcTestResult ok = (site == null ? request : request.header("Sec-Fetch-Site", site)).exchange();
            assertThat(ok).as(String.valueOf(site)).hasStatusOk();
            assertThat(ok.getResponse().getContentType()).isEqualTo("application/gzip");
        }
    }

    @Test
    void anUploadThatIsNeitherGzipNorJsonIsRefusedBeforeAnyOfItIsWritten() throws Exception {
        // security review LOW: Import wrote the whole upload to the backups folder before it looked at it
        BackupFiles files = getBean(BackupFiles.class);
        List<Path> written = new java.util.concurrent.CopyOnWriteArrayList<>();
        files.writeThrough((file, out) -> {
            written.add(file);
            return out;
        });
        try {
            for (byte[] notAnExport : List.of("not json at all".getBytes(), "x".repeat(1 << 20).getBytes(),
                    new byte[] {'P', 'K', 3, 4, 0, 0})) {
                MvcTestResult refused = importBytes(notAnExport, MediaType.APPLICATION_OCTET_STREAM);
                assertThat(refused).hasStatus(400);
                assertThat((String) read(refused, "$.detail")).isEqualTo("This file is not a PromptBackup export: it "
                        + "is neither a .json.gz nor a .json file. Choose a .json.gz or .json file that PromptBackup "
                        + "exported.");
            }
            assertThat(written).as("nothing written").isEmpty();
            byte[] spaced = ("\uFEFF \r\n\t" + "{\"format\":\"promptbackup-export\",\"version\":2}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(importBytes(spaced, MediaType.APPLICATION_JSON)).as("JSON after a BOM and spaces").hasStatusOk();
            assertThat(importBytes(new byte[0], MediaType.APPLICATION_JSON)).hasStatus(400);
        } finally {
            files.writeThrough(null);
        }
    }

    @Test
    void anUploadThatWouldLeaveTheDriveAlmostFullIsStoppedAndLeavesNothing() throws Exception {
        // security review LOW: the drive is checked before and while an upload is written, so a restore never takes
        // the last of the space the database and Windows need
        BackupFiles files = getBean(BackupFiles.class);
        byte[] export = export();
        String almostFull = "The drive of the backups folder (" + DIR.toAbsolutePath().normalize() + ") is almost "
                + "full: this backup would leave less than 256 MB on it, so it wasn't restored; nothing was changed. "
                + "Free some space on it, then try again.";
        try {
            files.freeSpace(folder -> (256L << 20) + export.length - 1); // known from its length: refused at once
            MvcTestResult before = importBytes(export, MediaType.parseMediaType("application/gzip"));
            assertThat(before).hasStatus(507);
            assertThat((String) read(before, "$.detail")).isEqualTo(almostFull);

            long[] asked = new long[1]; // the space runs out while it comes in
            files.freeSpace(folder -> asked[0]++ == 0 ? 1L << 40 : 255L << 20);
            byte[] long20 = new byte[20 << 20];
            long20[0] = 0x1f;
            long20[1] = (byte) 0x8b;
            MvcTestResult during = importBytes(long20, MediaType.parseMediaType("application/gzip"));
            assertThat(during).hasStatus(507);
            assertThat((String) read(during, "$.detail")).isEqualTo(almostFull);
            assertThat(asked[0]).as("checked as it came in").isGreaterThan(1);
            assertThat(leftInTheBackupsFolder()).isEmpty();
        } finally {
            files.freeSpace(null);
        }
        assertThat(importBytes(export, MediaType.parseMediaType("application/gzip"))).hasStatusOk();
    }

    @Test
    void everyTemporaryFileOfARestoreLeavesTheDriveItsReserve() throws Exception {
        // re-review: only an upload was checked; a picture, and a copy read into the backups folder, took what space
        // there was, the space the database and Windows need too
        BackupFiles files = getBean(BackupFiles.class);
        String almostFull = "The drive of the backups folder (" + DIR.toAbsolutePath().normalize() + ") is almost "
                + "full: this backup would leave less than 256 MB on it, so it wasn't restored; nothing was changed. "
                + "Free some space on it, then try again.";
        upload(picture(70_000, 6), "kept");
        String name = read(mvc.post().uri("/api/backup/run").exchange(), "$.name");
        jdbc.sql("TRUNCATE workspace, attachment CASCADE").update();
        try {
            files.freeSpace(folder -> 255L << 20);
            for (String kind : List.of("import", "picture", "restore")) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> files.scratch().create(kind)).as(kind)
                        .isInstanceOf(com.kvn.promptstore.web.InsufficientStorageException.class)
                        .hasMessage(almostFull);
            }
            // a backup of the folder, read where it is: its picture is the one temporary file
            MvcTestResult restored = mvc.post().uri("/api/backup/files/{name}/restore", name).exchange();
            assertThat(restored).hasStatus(507);
            assertThat((String) read(restored, "$.detail")).isEqualTo(almostFull);
            assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();

            long[] asked = new long[1]; // the space runs out while one is written
            files.freeSpace(folder -> asked[0]++ == 0 ? 1L << 40 : 255L << 20);
            TempFiles scratch = files.scratch();
            try (TempFile file = scratch.create("picture")) {
                byte[] mb = new byte[1 << 20];
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
                    for (int i = 0; i < 64; i++) {
                        file.writer().write(mb);
                    }
                }).isInstanceOfSatisfying(TempFiles.WriteFailed.class,
                        e -> assertThat(scratch.failed(e)).hasMessage(almostFull));
                assertThat(file.size()).as("stopped within 8 MB").isLessThanOrEqualTo(8L << 20);
            }
            assertThat(asked[0]).isEqualTo(2);
        } finally {
            files.freeSpace(null);
        }
        assertThat(leftInTheBackupsFolder()).isEmpty();
        assertThat(mvc.post().uri("/api/backup/files/{name}/restore", name).exchange()).hasStatusOk();
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isOne();
    }

    @Test
    void aPictureThatCantBeRestoredTakesBackThePicturesRestoredBeforeIt() throws Exception {
        // code review minor 8: the pictures are written one at a time as they are read, before the chats and notes,
        // all in one transaction; the first is written before the second is read, and is taken back when it fails
        byte[] first = picture(70_000, 4);
        byte[] second = picture(50_000, 5);
        String damaged = "0".repeat(64); // not what its bytes hash to
        String both = HEAD + "\"attachments\":[" + attachment(sha256(first), first) + ","
                + attachment(damaged, second) + "]}";

        MvcTestResult refused = importBytes(both.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                MediaType.APPLICATION_JSON);

        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).startsWith("Attachment " + damaged + " in the export is damaged");
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).as("none kept").isZero();
        assertThat(workspacesNamed("from-the-file")).isZero();
        assertThat(leftInTheBackupsFolder()).isEmpty();

        String alone = HEAD + "\"attachments\":[" + attachment(sha256(first), first) + "]}";
        assertThat(importBytes(alone.getBytes(java.nio.charset.StandardCharsets.UTF_8), MediaType.APPLICATION_JSON))
                .as("the first on its own").hasStatusOk();
        assertThat(jdbc.sql("select data from attachment").query(byte[].class).single()).isEqualTo(first);
    }

    private static String attachment(String id, byte[] data) {
        return "{\"id\":\"" + id + "\",\"contentType\":\"image/png\",\"filename\":\"p.png\",\"data\":\""
                + java.util.Base64.getEncoder().encodeToString(data) + "\"}";
    }

    private static String sha256(byte[] data) throws java.security.NoSuchAlgorithmException {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
    }

    @Test
    void longChatsAndBigPicturesAreRestoredWhateverTheLimitOnAPicturesOtherFields() throws Exception {
        String answer = "word ".repeat(40_000); // 200,000 characters, read past while the pictures are read
        postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "a long answer", "response", answer));
        byte[] large = picture((1 << 20) + 3, 9); // its data over 1,300,000 characters in the file
        String id = upload(large, "large");
        byte[] backup = export();
        jdbc.sql("TRUNCATE workspace, attachment CASCADE").update();

        MvcTestResult restored = importBytes(backup, MediaType.parseMediaType("application/gzip"));

        assertThat(restored).hasStatusOk();
        assertThat(jdbc.sql("select response from prompt_entry where prompt = 'a long answer'").query(String.class)
                .single()).isEqualTo(answer);
        assertThat(jdbc.sql("select data from attachment where sha256 = ?").param(id).query(byte[].class).single())
                .isEqualTo(large);
    }

    @Test
    void anExportWithAFieldTwiceInOneItemIsRefused() throws Exception {
        for (String twice : List.of(HEAD + "\"attachments\":[],\"attachments\":[]}",
                HEAD.replace("\"name\":\"from-the-file\"", "\"name\":\"from-the-file\",\"name\":\"other\"") + "\"x\":1}")) {
            MvcTestResult refused = importBytes(twice.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    MediaType.APPLICATION_JSON);
            assertThat(refused).as(twice).hasStatus(400);
            assertThat((String) read(refused, "$.detail")).as(twice).startsWith(FIELD_TWICE)
                    .endsWith("). Choose a .json.gz or .json file that PromptBackup exported.");
            assertThat(workspacesNamed("from-the-file") + workspacesNamed("other")).isZero();
        }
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

        // a picture with its data twice: no export PromptBackup writes has a field twice, so it is refused
        String twice = damaged.replace("\"data\":\"iVBORw0KGgo=\"", "\"data\":\"AAAA\",\"data\":\"iVBORw0KGgo=\"");
        var doubled = importBytes(gzip(twice), MediaType.parseMediaType("application/gzip"));
        assertThat(doubled).hasStatus(400);
        assertThat((String) read(doubled, "$.detail")).startsWith(FIELD_TWICE);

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

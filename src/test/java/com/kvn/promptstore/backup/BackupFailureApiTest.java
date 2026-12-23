package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.support.SmallFiles;
import tools.jackson.databind.JsonNode;

/** A backup that fails is said on Backup & restore, in plain words, until one is written again (PBACKUP-30). */
class BackupFailureApiTest extends ApiTestSupport {

    /** promptstore.backup.dir in ApiTestSupport. */
    private static final Path DIR = Path.of("target/test-backups");

    private BackupFiles files;

    @LocalServerPort
    int port;

    @BeforeEach
    void cleanDir() throws IOException {
        files = getBean(BackupFiles.class);
        Files.createDirectories(DIR);
        try (Stream<Path> all = Files.list(DIR)) {
            for (Path f : all.toList()) {
                Files.delete(f);
            }
        }
    }

    @AfterEach
    void writeAgain() throws IOException {
        files.writeThrough(null);
        files.contentFrom(null);
        files.run(); // a backup written clears what is said, for the tests after this one
    }

    private Map<String, Object> failure() {
        MvcTestResult listed = get("/api/backup/files");
        assertThat(listed).hasStatusOk();
        return read(listed, "$.failure");
    }

    private MvcTestResult backUpNow() {
        return mvc.post().uri("/api/backup/run").exchange();
    }

    private static List<String> leftovers() throws IOException {
        try (Stream<Path> all = Files.list(DIR)) {
            return all.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".tmp")).toList();
        }
    }

    /** Runs {@code step} while a query a backup makes late (the templates) fails: its table is gone meanwhile. */
    private <T> T withTemplatesGone(Callable<T> step) throws Exception {
        jdbc.sql("ALTER TABLE prompt_template RENAME TO prompt_template_gone").update();
        try {
            return step.call();
        } finally {
            jdbc.sql("ALTER TABLE prompt_template_gone RENAME TO prompt_template").update();
        }
    }

    /** A stored picture of {@code mb} MB of random bytes (they don't pack). */
    private void storePicture(int mb) {
        jdbc.sql("""
                insert into attachment(sha256, content_type, filename, size_bytes, data)
                select encode(sha256(d), 'hex'), 'image/png', 'big.png', length(d), d
                from (select decode(string_agg(md5(random()::text || g::text), ''), 'hex') d
                      from generate_series(1, ?) g) x""").param(mb * (1 << 20) / 16).update();
    }

    /** Whether these bytes are a whole backup: gzip to its end, and JSON with everything a backup has at its end. */
    private boolean aWholeBackup(byte[] body) {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            JsonNode doc = json.readTree(in.readAllBytes());
            return doc.has("templates") && doc.has("highlights");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private HttpRequest download() {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/backup/export")).GET().build();
    }

    @Test
    void aDownloadThatFailsPartWayIsCutOffNeverAWholeLookingBackup() throws Exception {
        storePicture(2); // part of the backup is on its way to the browser before the templates are read
        HttpClient http = HttpClient.newHttpClient();
        Object outcome = withTemplatesGone(() -> {
            try {
                return http.send(download(), HttpResponse.BodyHandlers.ofByteArray());
            } catch (IOException e) {
                return e; // read to its end while the table is gone: the browser's download fails
            }
        });
        assertThat(outcome).as("the download breaks off, so the browser marks it failed").isInstanceOf(IOException.class);
    }

    @Test
    void aDownloadThatFailsBeforeAnyOfItIsSentIsAnErrorNotABackup() throws Exception {
        HttpResponse<byte[]> answered = withTemplatesGone(() -> HttpClient.newHttpClient().send(download(),
                HttpResponse.BodyHandlers.ofByteArray()));
        assertThat(answered.statusCode()).isEqualTo(500);
        assertThat(answered.headers().firstValue("Content-Disposition")).as("not offered as a file").isEmpty();
        assertThat(aWholeBackup(answered.body())).isFalse();
        assertThat(json.readTree(answered.body()).get("detail").asString())
                .startsWith("PromptBackup's database could not complete this request.");
    }

    @Test
    void aBackupThatFailsPartWayIsNeverPutInPlace() throws Exception {
        storePicture(2);
        MvcTestResult answered = withTemplatesGone(this::backUpNow);
        assertThat(answered).hasStatus(500);
        assertThat(files.list()).as("no backup with data missing among the backups").isEmpty();
        assertThat(leftovers()).as("the half-written file is deleted").isEmpty();
        assertThat(failure().get("reason")).isEqualTo("failed");
    }

    /**
     * The drive of the backups folder "fills up" for a restore's temporary files of this kind (import, picture,
     * restore): after {@code room} bytes, or, with {@code room} below 0, when the file is closed (the last bytes
     * written then).
     */
    static TempFiles.Through fullFor(String kind, long room) {
        return (file, channel) -> !file.getFileName().toString().startsWith("promptbackup-" + kind + "-") ? channel
                : new FilterOutputStream(channel) {
                    private long written;

                    @Override
                    public void write(int b) throws IOException {
                        write(new byte[] {(byte) b}, 0, 1);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        if (room >= 0 && (written += len) > room) {
                            throw new IOException("There is not enough space on the disk");
                        }
                        out.write(b, off, len);
                    }

                    @Override
                    public void close() throws IOException {
                        if (room < 0) {
                            throw new IOException("There is not enough space on the disk");
                        }
                    }
                };
    }

    static String noSpaceToRestore() {
        return "The drive of the backups folder (" + DIR.toAbsolutePath().normalize() + ") is full, so this backup "
                + "couldn't be restored; nothing was changed. Free some space on it, then try again.";
    }

    /** A backup with a chat and a picture (60 KB: its bytes reach the file when it is closed), then emptied here. */
    private String backupThenEmpty() throws IOException {
        postJson("/api/prompts", Map.of("workspace", "w", "prompt", "a chat to restore", "response", "r"));
        jdbc.sql("""
                insert into attachment(sha256, content_type, filename, size_bytes, data)
                select encode(sha256(d), 'hex'), 'image/png', 'small.png', length(d), d
                from (select decode('89504e470d0a1a0a' || string_agg(md5(random()::text || g::text), ''), 'hex') d
                      from generate_series(1, 3750) g) x""").update();
        String name = files.run().name();
        jdbc.sql("TRUNCATE workspace, attachment CASCADE").update();
        return name;
    }

    private void nothingRestored(MvcTestResult answered, String what) throws IOException {
        assertThat(answered).as(what).hasStatus(507);
        assertThat((String) read(answered, "$.detail")).as(what).isEqualTo(noSpaceToRestore());
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).as(what).isZero();
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).as(what).isZero();
        assertThat(leftovers()).as(what + ": nothing left in the backups folder").isEmpty();
    }

    @Test
    void aDriveThatFillsUpDuringARestoreIsSaidAsSuchNeverAsADamagedBackup() throws IOException {
        String name = backupThenEmpty();
        byte[] backup = Files.readAllBytes(DIR.resolve(name));

        files.writeThrough(fullFor("import", 1000)); // the upload, written to the backups folder as it comes
        nothingRestored(mvc.post().uri("/api/backup/import").contentType("application/gzip").content(backup)
                .exchange(), "the upload");

        files.writeThrough(fullFor("picture", 1000)); // a picture, unpacked into the backups folder
        nothingRestored(mvc.post().uri("/api/backup/files/{name}/restore", name).exchange(), "a picture");
        nothingRestored(mvc.post().uri("/api/backup/import").contentType("application/gzip").content(backup)
                .exchange(), "a picture of an upload");

        files.writeThrough(fullFor("picture", -1)); // its last bytes, written when the file is closed
        nothingRestored(mvc.post().uri("/api/backup/files/{name}/restore", name).exchange(), "the last bytes");

        files.writeThrough(null);
        MvcTestResult restored = mvc.post().uri("/api/backup/files/{name}/restore", name).exchange();
        assertThat(restored).as("once there is room").hasStatusOk();
        assertThat(readLong(restored, "$.attachmentsImported")).isEqualTo(1);
        assertThat(readLong(restored, "$.promptsImported")).isEqualTo(1);
    }

    @Test
    void aRestoreHoldsNoLocksOnWorkspacesOrChatsWhileItReadsThePictures() throws IOException {
        // security review M3: 60,000 tiny pictures took 96 seconds, and a chat saved meanwhile into a workspace of the
        // backup waited 84 of them; the pictures need no locks, the chats and notes take them after. Only the lock
        // that keeps a second restore waiting is held (no save, move or edit takes it)
        String name = backupThenEmpty();
        List<Long> held = new java.util.ArrayList<>();
        files.writeThrough((file, channel) -> {
            if (file.getFileName().toString().startsWith("promptbackup-picture-")) {
                held.add(jdbc.sql("""
                        select count(*) from pg_locks,
                               (select hashtextextended(current_schema() || ':restore', 0) as k) restore
                        where locktype = 'advisory' and not (classid::bigint = (restore.k >> 32) & 4294967295
                                                             and objid::bigint = restore.k & 4294967295)""")
                        .query(Long.class).single());
            }
            return channel;
        });

        MvcTestResult restored = mvc.post().uri("/api/backup/files/{name}/restore", name).exchange();

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.promptsImported")).isEqualTo(1);
        assertThat(held).as("locks held while its picture was read").containsExactly(0L);
    }

    @Test
    void aBackupThatWouldLeaveTheDriveAlmostFullIsStoppedAndSaidAsSuch() throws IOException {
        // re-review: Back up now wrote its file until the drive was full, taking the space the database and Windows
        // need too; it stops while 256 MB are left, as a restore does
        String almostFull = "The drive of the backups folder (" + DIR.toAbsolutePath().normalize() + ") is almost "
                + "full: a backup would leave less than 256 MB on it, so it wasn't written. Free some space on it, "
                + "then choose Back up now.";
        try {
            files.freeSpace(folder -> 255L << 20);
            MvcTestResult before = backUpNow();
            assertThat(before).hasStatus(507);
            assertThat((String) read(before, "$.title")).isEqualTo("Not enough space");
            assertThat((String) read(before, "$.detail")).isEqualTo("The backup failed. " + almostFull);
            assertThat(failure().get("reason")).isEqualTo("disk_full");
            assertThat(failure().get("detail")).isEqualTo(almostFull);
            assertThat(leftovers()).as("nothing written").isEmpty();

            long[] asked = new long[1]; // the space runs out while it is written
            files.freeSpace(folder -> asked[0]++ == 0 ? 1L << 40 : 255L << 20);
            files.contentFrom(out -> {
                byte[] mb = new byte[1 << 20];
                for (int i = 0; i < 64; i++) {
                    out.write(mb);
                }
            });
            MvcTestResult during = backUpNow();
            assertThat(during).hasStatus(507);
            assertThat((String) read(during, "$.detail")).isEqualTo("The backup failed. " + almostFull);
            assertThat(asked[0]).as("checked as it was written").isEqualTo(2);
            assertThat(leftovers()).as("the half-written file is deleted").isEmpty();
        } finally {
            files.freeSpace(null);
        }
    }

    @Test
    void aFullDriveIsSaidWithWhatToDoUntilTheNextBackupIsWritten() throws IOException {
        assertThat(failure()).as("nothing failed yet").isNull();
        files.contentFrom(out -> {
            out.write(new byte[4096]);
            throw new IOException("There is not enough space on the disk");
        });
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        MvcTestResult answered = backUpNow();
        String full = "The drive of the backups folder (" + DIR.toAbsolutePath().normalize()
                + ") is full. Free some space on it, then choose Back up now.";
        assertThat(answered).hasStatus(507);
        assertThat((String) read(answered, "$.title")).isEqualTo("Not enough space");
        assertThat((String) read(answered, "$.detail")).as("said at once").isEqualTo("The backup failed. " + full);

        Map<String, Object> failure = failure();
        assertThat(failure.get("reason")).isEqualTo("disk_full");
        assertThat(failure.get("detail")).isEqualTo(full);
        assertThat(Instant.parse((String) failure.get("at"))).isAfterOrEqualTo(before);
        assertThat(leftovers()).as("the half-written file is deleted").isEmpty();

        // it is still said after a restart: written down in the backups folder
        BackupFiles restarted = new BackupFiles(getBean(BackupService.class),
                getBean(com.kvn.promptstore.database.DatabaseStatus.class), event -> { },
                DIR.toString(), "0 30 2 * * *");
        restarted.recover();
        assertThat(restarted.failure()).isEqualTo(files.failure());

        files.contentFrom(null);
        assertThat(backUpNow()).hasStatus(201);
        assertThat(failure()).as("a backup written clears it").isNull();
        restarted.recover();
        assertThat(restarted.failure()).as("also after a restart").isNull();
    }

    @Test
    void eachKindOfFailureIsSaidInPlainWords() {
        record Case(Throwable thrown, int status, String title, String reason, String detail) {
        }
        List<Case> cases = List.of(
                new Case(new OutOfMemoryError("Java heap space"), 503, "Out of memory", "memory", "PromptBackup ran out of memory while "
                        + "writing it. Choose Back up now to try again; if it keeps happening, the app's log has the "
                        + "details."),
                new Case(new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection",
                        new SQLException("Connection refused", "08001")), 503, "Database unavailable", "database",
                        "PromptBackup's database "
                                + "couldn't be reached. Once it runs again, choose Back up now."),
                // PostgreSQL's own memory (SQLSTATE 53200, e.g. its lock table full): not "couldn't be reached"
                new Case(new org.springframework.dao.DataAccessResourceFailureException("PreparedStatementCallback",
                        new SQLException("ERROR: out of shared memory", "53200")), 503, "Database out of memory",
                        "database_memory", "PromptBackup's database ran out of memory while writing it. Choose Back up "
                                + "now to try again; if it keeps happening, the app's log has the details."),
                new Case(new IOException("Access is denied"), 500, "Backup failed", "failed", "Something went wrong while writing it "
                        + "(Access is denied). Choose Back up now to try again; if it keeps happening, the app's log "
                        + "has the details."),
                new Case(new IllegalStateException("an internal detail"), 500, "Backup failed", "failed", "Something went wrong while "
                        + "writing it. Choose Back up now to try again; if it keeps happening, the app's log has the "
                        + "details."));
        for (Case c : cases) {
            files.contentFrom(out -> {
                if (c.thrown() instanceof IOException io) {
                    throw io;
                }
                if (c.thrown() instanceof Error error) {
                    throw error;
                }
                throw (RuntimeException) c.thrown();
            });
            MvcTestResult answered = backUpNow();
            assertThat(answered).as(c.reason()).hasStatus(c.status());
            assertThat((String) read(answered, "$.title")).as(c.reason()).isEqualTo(c.title());
            // code review minor 6: Back up now says at once what Backup & restore says after (it said "Something
            // unexpected went wrong" for anything but memory and the database)
            assertThat((String) read(answered, "$.detail")).as(c.reason()).isEqualTo("The backup failed. " + c.detail());
            Map<String, Object> failure = failure();
            assertThat(failure.get("reason")).isEqualTo(c.reason());
            assertThat(failure.get("detail")).as(c.reason()).isEqualTo(c.detail());
        }
    }

    @Test
    void aBackupLeftHalfWrittenWhenPromptBackupStoppedIsSaidAndItsLeftoversAreDeleted() throws IOException {
        // what a run that stopped (it ran out of memory and ended, or the PC went off) leaves in the backups folder
        Path half = Files.writeString(DIR.resolve("promptbackup-20261222-023000.json.gz.tmp"), "half");
        Instant when = Instant.parse("2026-12-22T02:30:05Z");
        Files.setLastModifiedTime(half, FileTime.from(when));
        for (String left : List.of("promptbackup-import-0b6f.tmp", "promptbackup-picture-81.tmp",
                "promptbackup-restore-9c.tmp")) { // from before this PromptBackup started
            Files.setLastModifiedTime(Files.writeString(DIR.resolve(left), "an upload, a picture, a copy"),
                    FileTime.from(when));
        }
        Path backup = Files.writeString(DIR.resolve("promptbackup-20261221-023000.json.gz"), "a backup");
        Files.setLastModifiedTime(backup, FileTime.from(Instant.parse("2026-12-21T02:30:40Z")));
        Path theirs = Files.writeString(DIR.resolve("notes.tmp"), "not PromptBackup's");

        files.recover();

        assertThat(leftovers()).containsExactly("notes.tmp");
        assertThat(backup).as("backups are never touched").exists();
        assertThat(theirs).exists();
        Map<String, Object> failure = failure();
        assertThat(failure.get("reason")).isEqualTo("stopped");
        assertThat(Instant.parse((String) failure.get("at"))).isEqualTo(when);
        assertThat(failure.get("detail")).isEqualTo("PromptBackup stopped while writing it: it may have run out of "
                + "memory, or the computer was turned off. Choose Back up now to try again.");

        files.recover();
        assertThat(failure()).as("said until a backup is written, also after another restart").isNotNull();
    }

    @Test
    void whyABackupFailedIsWrittenInOneStepAndReadOnlyFromASmallFile() throws IOException {
        // security review LOW: the record is written under a temporary name and moved into place, and read only when
        // it is a regular file of at most 4 KB (a link or a large file put in its place is never read)
        files.contentFrom(out -> {
            throw new IOException("the drive says " + "a great deal ".repeat(1_000));
        });
        assertThat(backUpNow()).hasStatus(500);
        Path record = DIR.resolve(BackupFiles.FAILURE_FILE);
        assertThat(Files.size(record)).as("fits in a small file").isLessThanOrEqualTo(SmallFiles.MAX_BYTES);
        assertThat(files.failure().detail()).startsWith("Something went wrong while writing it (the drive says a great")
                .as("what to do is still said").endsWith("…). Choose Back up now to try again; if it keeps happening, "
                        + "the app's log has the details.");
        BackupFiles restarted = new BackupFiles(getBean(BackupService.class),
                getBean(com.kvn.promptstore.database.DatabaseStatus.class), event -> { },
                DIR.toString(), "0 30 2 * * *");
        restarted.recover();
        assertThat(restarted.failure()).as("read back whole after a restart").isEqualTo(files.failure());
        assertThat(DIR.resolve(BackupFiles.FAILURE_FILE + ".tmp")).doesNotExist();

        Files.delete(record);
        Files.createDirectory(record);
        restarted.recover();
        assertThat(restarted.failure()).as("a folder in its place").isNull();
        Files.delete(record);
        Files.writeString(record, "2026-12-22T02:30:05Z\nfailed\n" + "y".repeat(SmallFiles.MAX_BYTES));
        restarted.recover();
        assertThat(restarted.failure()).as("a file larger than PromptBackup writes").isNull();
    }

    @Test
    void aBackupLeftHalfWrittenBeforeTheNewestBackupIsDeletedNotSaid() throws IOException {
        // code review nit 10: a backup was written since (by hand, or the leftover couldn't be deleted then): the
        // backups are fine
        Path half = Files.writeString(DIR.resolve("promptbackup-20261222-023000.json.gz.tmp"), "half");
        Files.setLastModifiedTime(half, FileTime.from(Instant.parse("2026-12-22T02:30:05Z")));
        Path backup = Files.writeString(DIR.resolve("promptbackup-20261222-100000.json.gz"), "a backup");
        Files.setLastModifiedTime(backup, FileTime.from(Instant.parse("2026-12-22T10:00:20Z")));

        files.recover();

        assertThat(half).doesNotExist();
        assertThat(failure()).isNull();
    }

    @Test
    void whatABackupOrRestoreUnderWayIsWritingIsLeftAlone() throws IOException {
        // code review nit 14: the page answers before the leftovers are looked for, so a restore or a backup may
        // already be under way: what was made since PromptBackup started is theirs
        List<Path> underWay = new ArrayList<>();
        for (String name : List.of("promptbackup-20261223-090000.json.gz.tmp", "promptbackup-import-1a.tmp",
                "promptbackup-picture-2b.tmp", "promptbackup-restore-3c.tmp")) {
            underWay.add(Files.writeString(DIR.resolve(name), "being written"));
        }

        files.recover();

        assertThat(underWay).allSatisfy(p -> assertThat(p).exists());
        assertThat(failure()).as("a backup being written hasn't failed").isNull();
    }
}

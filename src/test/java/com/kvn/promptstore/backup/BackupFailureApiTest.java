package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.web.ErrorText;

/** A backup that fails is said on Backup & restore, in plain words, until one is written again (PBACKUP-30). */
class BackupFailureApiTest extends ApiTestSupport {

    /** promptstore.backup.dir in ApiTestSupport. */
    private static final Path DIR = Path.of("target/test-backups");

    private BackupFiles files;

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

    @Test
    void aFullDriveIsSaidWithWhatToDoUntilTheNextBackupIsWritten() throws IOException {
        assertThat(failure()).as("nothing failed yet").isNull();
        files.contentFrom(out -> {
            out.write(new byte[4096]);
            throw new IOException("There is not enough space on the disk");
        });
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        assertThat(backUpNow()).hasStatus(500);

        Map<String, Object> failure = failure();
        assertThat(failure.get("reason")).isEqualTo("disk_full");
        assertThat(failure.get("detail")).isEqualTo("The drive of the backups folder (" + DIR.toAbsolutePath().normalize()
                + ") is full. Free some space on it, then choose Back up now.");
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
        record Case(Throwable thrown, int status, String reason, String detail) {
        }
        List<Case> cases = List.of(
                new Case(new OutOfMemoryError("Java heap space"), 503, "memory", "PromptBackup ran out of memory while "
                        + "writing it. Choose Back up now to try again; if it keeps happening, the app's log has the "
                        + "details."),
                new Case(new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection",
                        new SQLException("Connection refused", "08001")), 503, "database", "PromptBackup's database "
                                + "couldn't be reached. Once it runs again, choose Back up now."),
                new Case(new IOException("Access is denied"), 500, "failed", "Something went wrong while writing it "
                        + "(Access is denied). Choose Back up now to try again; if it keeps happening, the app's log "
                        + "has the details."),
                new Case(new IllegalStateException("an internal detail"), 500, "failed", "Something went wrong while "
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
            if (c.reason().equals("memory")) {
                assertThat((String) read(answered, "$.detail")).isEqualTo(ErrorText.OUT_OF_MEMORY);
            }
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
        Files.writeString(DIR.resolve("promptbackup-import-0b6f.tmp"), "an upload");
        Files.writeString(DIR.resolve("promptbackup-picture-81.tmp"), "a picture");
        Files.writeString(DIR.resolve("promptbackup-restore-9c.tmp"), "a copy");
        Path backup = Files.writeString(DIR.resolve("promptbackup-20261221-023000.json.gz"), "a backup");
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
}

package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Backup & restore › Also keep a copy in…: each backup is copied to a second folder and checked; a drive that isn't
 * there, a folder that isn't, and a folder PromptBackup may not see are told apart, and the copy waits and catches
 * up; nothing there is deleted unless "Keep only the newest N copies" is on, and then only older copies this PC made;
 * copies never hold up a backup; the folder belongs to this PC, so backups don't carry it; restore lists the backups
 * in that folder and asks before one this PC didn't make.
 */
class BackupCopiesApiTest extends ApiTestSupport {

    /** promptstore.backup.dir in ApiTestSupport. */
    private static final Path DIR = Path.of("target/test-backups");
    private static final boolean WINDOWS = FileSystems.getDefault().getSeparator().equals("\\");

    @TempDir
    Path tmp;

    private final List<Runnable> undo = new ArrayList<>();

    @BeforeEach
    void emptyTheBackupsFolder() throws IOException {
        tmp = tmp.toRealPath(); // the folder is remembered by its real path (a short name such as RUNNER~1 isn't)
        Files.createDirectories(DIR);
        try (Stream<Path> files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                Files.delete(f);
            }
        }
        postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "naïve 🚀 retry?\r\n", "response", "Yes."));
    }

    @AfterEach
    void putThingsBack() {
        for (int i = undo.size() - 1; i >= 0; i--) {
            undo.get(i).run();
        }
        BackupCopies copies = copies();
        copies.drain();
        copies.useCopier(new BackupCopier());
        copies.waitFor(Duration.ofSeconds(20));
        copies.retryEvery(Duration.ofDays(1));
        copies.refuseLinks(WINDOWS);
    }

    private MvcTestResult choose(Object folder, Integer keepNewest) {
        Map<String, Object> body = new HashMap<>();
        body.put("folder", folder);
        body.put("keepNewest", keepNewest);
        return putJson("/api/backup/copies", body);
    }

    private String backUpNow() {
        MvcTestResult run = mvc.post().uri("/api/backup/run").exchange();
        assertThat(run).hasStatus(201);
        return read(run, "$.name");
    }

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    /** The backups here, newest first, as Backup & restore lists them. */
    private List<String> newestFirst() {
        return list(get("/api/backup/files"), "$.files[*].name");
    }

    private BackupCopies copies() {
        return getBean(BackupCopies.class);
    }

    /** The background check, and its copy (made on the copies' own thread). */
    private void catchUp() {
        copies().catchUp();
        copies().drain();
    }

    private long temporaryRows() {
        return jdbc.sql("select count(*) from backup_copy_file where temporary").query(Long.class).single();
    }

    @Test
    void noFolderIsChosenAtFirstAndBackingUpWorksAsBefore() throws IOException {
        MvcTestResult status = get("/api/backup/copies");
        assertThat(status).hasStatusOk();
        assertThat(value(status, "$.folder")).isNull();
        assertThat(value(status, "$.lastCopyAt")).isNull();
        assertThat((Boolean) read(status, "$.waiting")).isFalse();
        assertThat((Boolean) read(status, "$.copying")).isFalse();

        MvcTestResult run = mvc.post().uri("/api/backup/run").exchange();
        assertThat(run).hasStatus(201);
        assertThat(value(run, "$.copies")).isNull();
        assertThat(names(DIR)).hasSize(1);
    }

    @Test
    void choosingAFolderCopiesTheNewestBackupAtOnceAndChecksIt() throws IOException {
        backUpNow();
        String newest = backUpNow();
        Path copiesDir = Files.createDirectories(tmp.resolve("E-drive").resolve("PromptBackup"));

        MvcTestResult chosen = choose(copiesDir.toString(), null);

        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.folder")).isEqualTo(copiesDir.toAbsolutePath().normalize().toString());
        assertThat((String) read(chosen, "$.lastCopyName")).isEqualTo(newest);
        assertThat(Instant.parse(read(chosen, "$.lastCopyAt"))).isCloseTo(Instant.now(), within(60));
        assertThat((Boolean) read(chosen, "$.waiting")).isFalse();
        assertThat((Boolean) read(chosen, "$.copying")).isFalse();
        assertThat(value(chosen, "$.problem")).isNull();
        assertThat(value(chosen, "$.keepNewest")).isNull();
        assertThat(names(copiesDir)).as("only the newest: each backup holds everything").containsExactly(newest);
        assertThat(Files.readAllBytes(copiesDir.resolve(newest))).isEqualTo(Files.readAllBytes(DIR.resolve(newest)));
        assertThat(Files.getLastModifiedTime(copiesDir.resolve(newest))).as("the backup's own time")
                .isEqualTo(Files.getLastModifiedTime(DIR.resolve(newest)));
        assertThat(jdbc.sql("select name, size, sha256 from backup_copy_file where folder = :f")
                .param("f", copiesDir.toString()).query().listOfRows())
                .as("this PC writes down the copy it made").singleElement().satisfies(row -> {
                    assertThat(row.get("name")).isEqualTo(newest);
                    assertThat(row.get("size")).isEqualTo(Files.size(DIR.resolve(newest)));
                    assertThat(row.get("sha256")).isEqualTo(BackupCopier.digest(DIR.resolve(newest)).sha256());
                });
        assertThat(temporaryRows()).isZero();
    }

    @Test
    void eachBackupNowAndEachNightlyBackupIsCopiedAndChecked() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        assertThat(names(copiesDir)).as("no backup yet, nothing to copy").isEmpty();

        MvcTestResult run = mvc.post().uri("/api/backup/run").exchange();
        assertThat(run).hasStatus(201);
        String first = read(run, "$.name");
        assertThat((String) read(run, "$.copies.lastCopyName")).isEqualTo(first);
        assertThat(value(run, "$.copies.problem")).isNull();
        assertThat(Files.readAllBytes(copiesDir.resolve(first))).isEqualTo(Files.readAllBytes(DIR.resolve(first)));

        getBean(BackupFiles.class).nightly();
        copies().drain();

        List<String> local = newestFirst();
        assertThat(local).hasSize(2);
        assertThat(names(copiesDir)).containsExactlyInAnyOrderElementsOf(local);
        for (String name : local) {
            assertThat(Files.readAllBytes(copiesDir.resolve(name))).isEqualTo(Files.readAllBytes(DIR.resolve(name)));
        }
        assertThat((String) read(get("/api/backup/copies"), "$.lastCopyName")).isEqualTo(local.get(0));
    }

    @Test
    void aFolderThatIsNotThereWaitsAndTheNewestBackupIsCopiedWhenItIsBack() throws IOException {
        Path parent = tmp.resolve("removed-folder");
        Path copiesDir = parent.resolve("PromptBackup");

        MvcTestResult chosen = choose(copiesDir.toString(), null);
        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.problem")).as("its drive is there, the folder isn't").isEqualTo("missing");
        assertThat(parent).as("a folder whose parent isn't there is never made up").doesNotExist();

        backUpNow();
        String newest = backUpNow();
        MvcTestResult waiting = get("/api/backup/copies");
        assertThat((String) read(waiting, "$.problem")).isEqualTo("missing");
        assertThat((Boolean) read(waiting, "$.waiting")).isTrue();
        assertThat(value(waiting, "$.lastCopyAt")).isNull();
        assertThat(read(waiting, "$.triedAt").toString()).isNotBlank();
        assertThat(read(waiting, "$.nextTryAt").toString()).isNotBlank();
        catchUp();
        assertThat(parent).as("still not there: the background check makes nothing").doesNotExist();

        Files.createDirectories(copiesDir); // made again
        catchUp();

        MvcTestResult caughtUp = get("/api/backup/copies");
        assertThat(value(caughtUp, "$.problem")).isNull();
        assertThat((Boolean) read(caughtUp, "$.waiting")).isFalse();
        assertThat((String) read(caughtUp, "$.lastCopyName")).isEqualTo(newest);
        assertThat(names(copiesDir)).containsExactly(newest);
        assertThat(Files.readAllBytes(copiesDir.resolve(newest))).isEqualTo(Files.readAllBytes(DIR.resolve(newest)));
    }

    @Test
    void aDriveThatIsNotPluggedInIsToldApartFromAFolderThatIsNotThere() {
        assumeThat(WINDOWS).as("drive letters").isTrue();
        char free = 0;
        for (char c = 'Z'; c >= 'G' && free == 0; c--) {
            if (!Files.exists(Path.of(c + ":\\"))) {
                free = c;
            }
        }
        assumeThat(free).as("a drive letter no drive uses").isNotEqualTo((char) 0);

        MvcTestResult chosen = choose(free + ":\\PromptBackup", null);

        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.problem")).isEqualTo("unplugged");
        assertThat((String) read(get("/api/backup/copies/files"), "$.problem")).isEqualTo("unplugged");
    }

    @Test
    void aNewFolderOnADriveThatIsThereIsMadeWhenItIsChosen() throws IOException {
        Path drive = Files.createDirectories(tmp.resolve("D-drive"));

        MvcTestResult chosen = choose("\"" + drive.resolve("PromptBackup copies") + "\"", null);

        assertThat(chosen).hasStatusOk();
        assertThat(value(chosen, "$.problem")).isNull();
        assertThat(drive.resolve("PromptBackup copies")).isDirectory();
        assertThat(names(drive.resolve("PromptBackup copies"))).as("the test file is gone again").isEmpty();
        assertThat((String) read(chosen, "$.folder")).as("the quotes of Copy as path are dropped")
                .isEqualTo(drive.resolve("PromptBackup copies").toAbsolutePath().toString());
    }

    @Test
    void keepOnlyTheNewestDeletesOnlyOlderCopiesThisPcMadeAndNothingElse() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        List<String> others = new ArrayList<>();
        for (int i = 10; i < 15; i++) {
            String name = "promptbackup-20200101-0000" + i + ".json.gz";
            Files.writeString(copiesDir.resolve(name), "another PC's backup");
            others.add(name);
        }
        others.add("my-notes.txt");
        others.add("promptbackup-20200101-000009.json.gz.tmp");
        others.add("promptbackup-copy-" + UUID.randomUUID() + ".tmp"); // another PC's copy under way
        Files.writeString(copiesDir.resolve(others.get(5)), "not a backup");
        Files.writeString(copiesDir.resolve(others.get(6)), "not a backup either");
        Files.writeString(copiesDir.resolve(others.get(7)), "another PC writing");
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        for (int i = 0; i < 3; i++) {
            backUpNow();
        }
        assertThat(names(copiesDir)).hasSize(others.size() + 3);

        MvcTestResult keepTwo = choose(copiesDir.toString(), 2);
        assertThat(keepTwo).hasStatusOk();
        assertThat(readLong(keepTwo, "$.keepNewest")).isEqualTo(2);
        assertThat(names(copiesDir)).as("turning it on deletes nothing by itself").hasSize(others.size() + 3);

        String newest = backUpNow();

        List<String> local = newestFirst();
        assertThat(local.get(0)).isEqualTo(newest);
        List<String> expected = new ArrayList<>(others);
        expected.add(newest);
        expected.add(local.get(1));
        assertThat(names(copiesDir)).as("the newest two this PC made, and everything else")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(local).as("the backups here are never touched").hasSize(4);
        assertThat(jdbc.sql("select count(*) from backup_copy_file where not temporary").query(Long.class).single())
                .as("the deleted copies are forgotten").isEqualTo(2);
    }

    @Test
    void keepOnlyTheNewestGoesByWhenThisPcMadeACopyNeverByItsName() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        // a copy this PC made while its clock was years ahead: its name sorts after every new copy
        byte[] earlier = "a copy made earlier".getBytes(StandardCharsets.UTF_8);
        String ahead = "promptbackup-20991231-235959.json.gz";
        Files.write(copiesDir.resolve(ahead), earlier);
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        jdbc.sql("""
                insert into backup_copy_file (folder, name, size, sha256, made_at)
                values (:folder, :name, :size, :sha, now() - interval '1 day')""")
                .param("folder", copiesDir.toString()).param("name", ahead).param("size", (long) earlier.length)
                .param("sha", BackupCopier.digest(copiesDir.resolve(ahead)).sha256()).update();
        // and another PC's backup whose name sorts after it too
        Files.writeString(copiesDir.resolve("promptbackup-20991231-235958.json.gz"), "another PC's");

        String newest = backUpNow();

        assertThat(names(copiesDir)).as("the new copy stays though it sorts older; the other PC's file stays")
                .containsExactlyInAnyOrder(newest, "promptbackup-20991231-235958.json.gz");
    }

    @Test
    void aCopyThatChangedSinceThisPcMadeItIsLeftAlone() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String first = backUpNow();
        // another PC put its own file of that name there, of the same size
        byte[] theirs = Files.readAllBytes(copiesDir.resolve(first));
        theirs[theirs.length / 2] ^= 0x01;
        Files.write(copiesDir.resolve(first), theirs);

        String second = backUpNow();

        assertThat(names(copiesDir)).containsExactlyInAnyOrder(first, second);
        assertThat(Files.readAllBytes(copiesDir.resolve(first))).isEqualTo(theirs);
    }

    @Test
    void aCopySwappedRightBeforeItsDeletionIsPutBackUnderItsOwnName() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String first = backUpNow();
        byte[] theirs = Files.readAllBytes(copiesDir.resolve(first));
        theirs[theirs.length / 3] ^= 0x01; // another PC's file of the same name and size, synced in at that moment
        BackupCopies copies = copies();
        undo.add(() -> copies.beforeDeleting(p -> { }));
        copies.beforeDeleting(p -> {
            try {
                Files.write(p, theirs);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });

        String second = backUpNow();

        assertThat(names(copiesDir)).containsExactlyInAnyOrder(first, second);
        assertThat(Files.readAllBytes(copiesDir.resolve(first))).isEqualTo(theirs);
        assertThat(temporaryRows()).isZero();
        assertThat(jdbc.sql("select name from backup_copy_file").query(String.class).list())
                .as("not this PC's copy any more").containsExactly(second);
    }

    @Test
    void aFolderTurnedIntoALinkToTheBackupsRightBeforeADeletionLosesNothing() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String first = backUpNow();
        BackupCopies copies = copies();
        undo.add(() -> copies.beforeDeleting(p -> { }));
        copies.beforeDeleting(p -> {
            try {
                Files.move(copiesDir, tmp.resolve("synced-away"));
                link(copiesDir, DIR.toAbsolutePath());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        String second = backUpNow();

        assertThat(names(DIR)).as("the backups themselves").containsExactlyInAnyOrder(first, second);
        assertThat(names(tmp.resolve("synced-away"))).containsExactlyInAnyOrder(first, second);
    }

    @Test
    void anOlderCopyThatIsTheBackupItselfIsLeftAlone() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String first = backUpNow();
        // the copy there replaced by a hard link to the backup itself: deleting it there would be no copy of ours
        Files.delete(copiesDir.resolve(first));
        Files.createLink(copiesDir.resolve(first), DIR.resolve(first).toAbsolutePath());

        String second = backUpNow();

        assertThat(names(copiesDir)).containsExactlyInAnyOrder(first, second);
        assertThat(names(DIR)).containsExactlyInAnyOrder(first, second);
    }

    @Test
    void anOlderCopyWhoseDeletionStoppedHalfWayIsPutBack() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String first = backUpNow();
        // the service stopped right after renaming it to be deleted
        String temp = "promptbackup-copy-" + UUID.randomUUID() + ".tmp";
        Files.move(copiesDir.resolve(first), copiesDir.resolve(temp));
        jdbc.sql("""
                insert into backup_copy_file (folder, name, size, sha256, temporary)
                select folder, :temp, size, sha256, true from backup_copy_file where name = :name""")
                .param("temp", temp).param("name", first).update();

        String second = backUpNow();

        assertThat(names(copiesDir)).containsExactlyInAnyOrder(first, second);
        assertThat(Files.readAllBytes(copiesDir.resolve(first))).isEqualTo(Files.readAllBytes(DIR.resolve(first)));
        assertThat(temporaryRows()).isZero();
    }

    @Test
    void anInterruptedCopyLeavesTheEarlierCopiesAndIsMadeAgainLater() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String first = backUpNow();
        byte[] firstCopy = Files.readAllBytes(copiesDir.resolve(first));
        BackupCopies copies = copies();
        copies.useCopier(new BackupCopier(path -> {
            throw new FileSystemException(path.toString(), null, "The device is not ready.");
        }));
        String second = backUpNow();

        MvcTestResult failed = get("/api/backup/copies");
        assertThat((String) read(failed, "$.problem")).isEqualTo("failed");
        assertThat((String) read(failed, "$.problemDetail")).isEqualTo("The device is not ready.");
        assertThat((Boolean) read(failed, "$.waiting")).isTrue();
        assertThat((String) read(failed, "$.lastCopyName")).isEqualTo(first);
        assertThat(names(copiesDir)).as("keep only the newest 1: nothing goes before a new copy is there")
                .containsExactly(first);
        assertThat(Files.readAllBytes(copiesDir.resolve(first))).isEqualTo(firstCopy);
        assertThat(temporaryRows()).as("the temporary file was removed, so it isn't written down").isZero();

        copies.useCopier(new BackupCopier());
        catchUp();

        assertThat(names(copiesDir)).containsExactly(second);
        assertThat(value(get("/api/backup/copies"), "$.problem")).isNull();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void somethingUnexpectedOnTheCopiesThreadIsLoggedAndShownButBackUpNowStillSaysTheBackupWasWritten(
            CapturedOutput output) throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        copies().useCopier(new BackupCopier(path -> {
            throw new IllegalStateException("a bug on the copies' thread");
        }));

        MvcTestResult run = mvc.post().uri("/api/backup/run").exchange();

        assertThat(run).as("the backup was written").hasStatus(201);
        assertThat(names(DIR)).hasSize(1);
        assertThat((String) read(run, "$.copies.problem")).isEqualTo("failed");
        assertThat((String) read(run, "$.copies.problemDetail")).isEqualTo("a bug on the copies' thread");
        assertThat((Boolean) read(run, "$.copies.waiting")).isTrue();
        assertThat(output).contains("Backup copies: something unexpected went wrong")
                .contains("java.lang.IllegalStateException: a bug on the copies' thread");
        assertThat(temporaryRows()).isZero();
    }

    @Test
    void backUpNowSaysHowItsOwnCopyWentNotAnotherTasks() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        BackupCopies copies = copies();
        CountDownLatch release = new CountDownLatch(1);
        copies.useCopier(new BackupCopier(path -> {
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Files.newInputStream(path);
        }));
        getBean(BackupFiles.class).nightly(); // its copy hangs on the drive
        BackupFiles.BackupFile mine = getBean(BackupFiles.class).run(); // Back up now: its copy waits behind it
        // then another tab chooses a folder that is refused when its turn comes
        Path link = tmp.resolve("looks-like-another-drive");
        link(link, DIR.toAbsolutePath());
        ExecutorService tab = Executors.newSingleThreadExecutor();
        try {
            Future<MvcTestResult> chosen = tab.submit(() -> choose(link.toString(), null));
            for (int i = 0; i < 100 && copies.queued() < 3; i++) {
                Thread.sleep(50);
            }
            assertThat(copies.queued()).isEqualTo(3);
            release.countDown();

            BackupCopies.Status after = copies.afterBackup(mine.name());

            assertThat(after.problem()).isNull();
            assertThat(after.lastCopyName()).isEqualTo(mine.name());
            assertThat(names(copiesDir)).contains(mine.name());
            chosen.get(60, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            tab.shutdownNow();
        }
    }

    @Test
    void afterCopiesThatFailedInARowTheBackgroundCheckWaitsLongerEachTime() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("full-disk"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        BackupCopies copies = copies();
        copies.retryEvery(Duration.ofMinutes(1));
        AtomicInteger tries = new AtomicInteger();
        copies.useCopier(new BackupCopier(path -> {
            tries.incrementAndGet();
            throw new FileSystemException(path.toString(), null, "There is not enough space on the disk.");
        }));

        backUpNow();
        assertThat(tries).hasValue(1);
        catchUp();
        assertThat(tries).as("after one failure: at the next check").hasValue(2);
        MvcTestResult twice = get("/api/backup/copies");
        Instant tried = Instant.parse(read(twice, "$.triedAt"));
        assertThat(Instant.parse(read(twice, "$.nextTryAt"))).isEqualTo(tried.plus(Duration.ofMinutes(2)));

        catchUp();
        assertThat(tries).as("two in a row: not before twice the time").hasValue(2);
        jdbc.sql("update backup_copies set tried_at = now() - interval '2 minutes'").update();
        catchUp();
        assertThat(tries).hasValue(3);
        MvcTestResult thrice = get("/api/backup/copies");
        assertThat(Instant.parse(read(thrice, "$.nextTryAt")))
                .isEqualTo(Instant.parse(read(thrice, "$.triedAt")).plus(Duration.ofMinutes(4)));

        jdbc.sql("update backup_copies set failures = 40").update();
        MvcTestResult many = get("/api/backup/copies");
        assertThat(Instant.parse(read(many, "$.nextTryAt"))).as("at most six hours")
                .isEqualTo(Instant.parse(read(many, "$.triedAt")).plus(Duration.ofHours(6)));

        backUpNow();
        assertThat(tries).as("a new backup is tried at once").hasValue(4);
        copies.useCopier(new BackupCopier());
        jdbc.sql("update backup_copies set tried_at = now() - interval '7 hours'").update();
        catchUp();
        assertThat(value(get("/api/backup/copies"), "$.problem")).isNull();
        assertThat(jdbc.sql("select failures from backup_copies").query(Integer.class).single()).isZero();
    }

    @Test
    void tryAgainNowNeverMakesTheBackgroundCheckWaitLonger() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("full-disk"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        BackupCopies copies = copies();
        copies.retryEvery(Duration.ofMinutes(1));
        copies.useCopier(new BackupCopier(path -> {
            throw new FileSystemException(path.toString(), null, "There is not enough space on the disk.");
        }));
        backUpNow();
        catchUp();
        assertThat(failures()).isEqualTo(2);

        for (int i = 0; i < 3; i++) {
            MvcTestResult again = mvc.post().uri("/api/backup/copies/sync").exchange();
            assertThat((String) read(again, "$.problem")).isEqualTo("failed");
        }

        assertThat(failures()).as("only the background tries count").isEqualTo(2);
        MvcTestResult status = get("/api/backup/copies");
        assertThat(Instant.parse(read(status, "$.nextTryAt")))
                .isEqualTo(Instant.parse(read(status, "$.triedAt")).plus(Duration.ofMinutes(2)));
    }

    private int failures() {
        return jdbc.sql("select failures from backup_copies").query(Integer.class).single();
    }

    @Test
    void aFolderPromptBackupMayNotSeeIsNotAllowedNotMissing() throws IOException {
        // what the service (LocalService) gets for a folder in a person's own folders: it can't see the folder or
        // the one it is in, so it can't even tell whether the folder is there
        Path parent = Files.createDirectories(tmp.resolve("Users-ana"));
        Path copiesDir = Files.createDirectories(parent.resolve("OneDrive").resolve("PromptBackup"));
        hide(copiesDir);
        hide(parent.resolve("OneDrive"));
        assertThat(Files.exists(copiesDir)).isFalse();
        assertThat(Files.notExists(copiesDir)).as("can't tell").isFalse();

        MvcTestResult chosen = choose(copiesDir.toString(), null);

        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.problem")).isEqualTo("denied");
        assertThat((String) read(chosen, "$.folder")).isEqualTo(copiesDir.toString());
        String waits = backUpNow();
        MvcTestResult waiting = get("/api/backup/copies");
        assertThat((String) read(waiting, "$.problem")).as("never \"is the drive plugged in?\"").isEqualTo("denied");
        assertThat((Boolean) read(waiting, "$.waiting")).isTrue();
        assertThat((String) read(get("/api/backup/copies/files"), "$.problem")).isEqualTo("denied");

        for (int i = undo.size() - 1; i >= 0; i--) { // the person allowed it (the Start-menu step)
            undo.remove(i).run();
        }
        MvcTestResult now = mvc.post().uri("/api/backup/copies/sync").exchange();

        assertThat(now).hasStatusOk();
        assertThat(value(now, "$.problem")).isNull();
        assertThat((String) read(now, "$.lastCopyName")).isEqualTo(waits);
        assertThat(names(copiesDir)).containsExactly(waits);
    }

    @Test
    void aFolderPromptBackupMayNotWriteToIsCheckedWithATestFileAndTriedLessOftenEachTime() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("read-only"));
        readOnly(copiesDir);
        BackupCopies copies = copies();
        copies.retryEvery(Duration.ofMinutes(1));
        AtomicInteger reads = new AtomicInteger();
        copies.useCopier(new BackupCopier(path -> {
            reads.incrementAndGet();
            return Files.newInputStream(path);
        }));

        assertThat((String) read(choose(copiesDir.toString(), null), "$.problem")).isEqualTo("denied");
        backUpNow();
        catchUp();
        MvcTestResult twice = get("/api/backup/copies");
        assertThat((String) read(twice, "$.problem")).isEqualTo("denied");
        assertThat(Instant.parse(read(twice, "$.nextTryAt"))).as("like copies that failed in a row: twice the time")
                .isEqualTo(Instant.parse(read(twice, "$.triedAt")).plus(Duration.ofMinutes(2)));
        String tried = read(twice, "$.triedAt");
        catchUp();
        assertThat((String) read(get("/api/backup/copies"), "$.triedAt")).as("not tried again yet").isEqualTo(tried);
        assertThat(reads).as("the backup is never read for a folder that can't be written to").hasValue(0);
        assertThat(names(copiesDir)).isEmpty();
        assertThat(temporaryRows()).isZero();
    }

    @Test
    void aPathThatIsAFileIsSaidTheSameWayWhenChosenAndWhenCopying() throws IOException {
        Path file = Files.writeString(tmp.resolve("not-a-folder"), "a file");

        MvcTestResult chosen = choose(file.toString(), null);
        assertThat((String) read(chosen, "$.problem")).isEqualTo("failed");
        assertThat((String) read(chosen, "$.problemDetail")).isEqualTo("it is a file, not a folder");

        backUpNow();
        MvcTestResult after = get("/api/backup/copies");
        assertThat((String) read(after, "$.problem")).isEqualTo("failed");
        assertThat((String) read(after, "$.problemDetail")).isEqualTo("it is a file, not a folder");
        assertThat(Files.readString(file)).isEqualTo("a file");
    }

    @Test
    void tryAgainNowClearsAProblemThatIsGoneEvenWithNothingWaiting() throws IOException {
        Path copiesDir = tmp.resolve("drive-later").resolve("PromptBackup");
        assertThat((String) read(choose(copiesDir.toString(), null), "$.problem")).isEqualTo("missing");
        Files.createDirectories(copiesDir);

        MvcTestResult now = mvc.post().uri("/api/backup/copies/sync").exchange();

        assertThat(now).hasStatusOk();
        assertThat(value(now, "$.problem")).isNull();
        assertThat((Boolean) read(now, "$.waiting")).isFalse();
        assertThat(value(now, "$.lastCopyAt")).isNull();
    }

    @Test
    void aTemporaryFileLeftByACopyThatStoppedHalfWayIsRemovedBeforeTheNextCopy() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String mine = "promptbackup-copy-" + UUID.randomUUID() + ".tmp";
        String theirs = "promptbackup-copy-" + UUID.randomUUID() + ".tmp";
        Files.writeString(copiesDir.resolve(mine), "half a copy: the service stopped");
        Files.writeString(copiesDir.resolve(theirs), "another PC's copy under way");
        jdbc.sql("insert into backup_copy_file (folder, name, temporary) values (:folder, :name, true)")
                .param("folder", copiesDir.toString()).param("name", mine).update();

        String copied = backUpNow();

        assertThat(names(copiesDir)).containsExactlyInAnyOrder(copied, theirs);
        assertThat(temporaryRows()).isZero();
    }

    @Test
    void aCopyThatTakesLongNeverHoldsUpABackupAndBackUpNowSaysItIsUnderWay() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("slow-usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        BackupCopies copies = copies();
        CountDownLatch release = new CountDownLatch(1);
        copies.useCopier(new BackupCopier(path -> {
            try {
                release.await(60, TimeUnit.SECONDS); // a USB drive that hangs
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Files.newInputStream(path);
        }));
        copies.waitFor(Duration.ofMillis(300));

        long start = System.nanoTime();
        MvcTestResult run = mvc.post().uri("/api/backup/run").exchange();
        assertThat(run).hasStatus(201);
        assertThat((Boolean) read(run, "$.copies.copying")).isTrue();
        assertThat((Boolean) read(run, "$.copies.waiting")).isTrue();
        getBean(BackupFiles.class).nightly();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("neither backup waited for the copy")
                .isLessThan(Duration.ofSeconds(10));
        assertThat(newestFirst()).hasSize(2);
        assertThat((Boolean) read(get("/api/backup/copies"), "$.copying")).isTrue();

        release.countDown();
        copies.drain();

        MvcTestResult done = get("/api/backup/copies");
        assertThat((Boolean) read(done, "$.copying")).isFalse();
        assertThat((Boolean) read(done, "$.waiting")).isFalse();
        assertThat((String) read(done, "$.lastCopyName")).isEqualTo(newestFirst().get(0));
    }

    @Test
    void aNightlyBackupAndBackUpNowAtTheSameTimeAreBothWrittenAndTheNewestIsCopied() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService two = Executors.newFixedThreadPool(2);
        try {
            Future<?> nightly = two.submit(() -> {
                start.await();
                getBean(BackupFiles.class).nightly();
                return null;
            });
            Future<MvcTestResult> now = two.submit(() -> {
                start.await();
                return mvc.post().uri("/api/backup/run").exchange();
            });
            start.countDown();
            nightly.get(60, TimeUnit.SECONDS);
            assertThat(now.get(60, TimeUnit.SECONDS)).hasStatus(201);
        } finally {
            two.shutdownNow();
        }
        copies().drain();

        List<String> local = newestFirst();
        assertThat(local).hasSize(2).doesNotHaveDuplicates();
        assertThat(names(copiesDir)).contains(local.get(0)).allMatch(n -> n.endsWith(".json.gz"));
        assertThat(Files.readAllBytes(copiesDir.resolve(local.get(0))))
                .isEqualTo(Files.readAllBytes(DIR.resolve(local.get(0))));
        MvcTestResult status = get("/api/backup/copies");
        assertThat(value(status, "$.problem")).isNull();
        assertThat((Boolean) read(status, "$.waiting")).isFalse();
        assertThat(temporaryRows()).isZero();
    }

    @Test
    void stoppingKeepsTheCopiesThereAndLaterBackupsAreNotCopied() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String copied = backUpNow();

        assertThat(mvc.delete().uri("/api/backup/copies").exchange()).hasStatus(204);
        backUpNow();
        backUpNow();

        assertThat(value(get("/api/backup/copies"), "$.folder")).isNull();
        assertThat(names(copiesDir)).containsExactly(copied);
    }

    @Test
    void theFolderIsRememberedByItsRealPathSoTypingItInAnotherCaseFindsThisPcsCopies() throws IOException {
        assumeThat(WINDOWS).as("names that differ in case only").isTrue();
        Path copiesDir = Files.createDirectories(tmp.resolve("Synced"));
        MvcTestResult typed = choose(tmp.resolve("SYNCED").toString(), null);
        assertThat((String) read(typed, "$.folder")).as("as it is spelled on the disk").isEqualTo(copiesDir.toString());
        String first = backUpNow();
        // remembered under another spelling by an earlier build: it takes the real one when the folder is chosen
        jdbc.sql("update backup_copy_file set folder = lower(folder)").update();
        jdbc.sql("update backup_copies set folder = lower(folder)").update();

        assertThat(choose(tmp.resolve("synced").toString(), 1)).hasStatusOk();
        assertThat(list(get("/api/backup/copies/files"), "$.files[*].madeHere")).containsExactly(true);
        String second = backUpNow();

        assertThat(names(copiesDir)).as("the older copy is still known as this PC's, so it goes")
                .containsExactly(second);
        assertThat(jdbc.sql("select distinct folder from backup_copy_file").query(String.class).list())
                .containsExactly(copiesDir.toString());
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void aBackupWrittenAfterTheClockWentBackIsCopiedAndNothingClaimsACopyThatWasNotMade() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String before = backUpNow();
        // the clock went back (summer time ended, or travel): the next backup's name and time sort before it
        postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "after the clock went back", "response", "Ok."));
        String after = "promptbackup-20000101-000000.json.gz";
        try (var out = Files.newOutputStream(DIR.resolve(after))) {
            getBean(BackupService.class).writeGzip(out);
        }
        Files.setLastModifiedTime(DIR.resolve(after), java.nio.file.attribute.FileTime.from(Instant.parse(
                "2000-01-01T00:00:00Z")));
        BackupCopies copies = copies();
        CountDownLatch release = new CountDownLatch(1);
        copies.useCopier(new BackupCopier(path -> {
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Files.newInputStream(path);
        }));
        copies.waitFor(Duration.ofMillis(300));
        try {
            copies.backupWritten(new BackupWritten(after, null));
            BackupCopies.Status meanwhile = copies.afterBackup(after);
            assertThat(meanwhile.waiting()).as("its copy isn't made yet, whatever the names say").isTrue();
        } finally {
            release.countDown();
        }
        copies.drain();

        MvcTestResult status = get("/api/backup/copies");
        assertThat((Boolean) read(status, "$.waiting")).isFalse();
        assertThat(names(copiesDir)).containsExactlyInAnyOrder(before, after);
        assertThat(Files.readAllBytes(copiesDir.resolve(after))).isEqualTo(Files.readAllBytes(DIR.resolve(after)));
    }

    /** The copies' next copy hangs, as on a USB drive that stops answering, until the latch is let go. */
    private CountDownLatch hangTheNextCopy() {
        CountDownLatch release = new CountDownLatch(1);
        undo.add(release::countDown);
        copies().useCopier(new BackupCopier(path -> {
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Files.newInputStream(path);
        }));
        copies().waitFor(Duration.ofMillis(300));
        return release;
    }

    private void waitUntilQueued(int tasks) throws InterruptedException {
        for (int i = 0; i < 200 && copies().queued() < tasks; i++) {
            Thread.sleep(25);
        }
        assertThat(copies().queued()).isEqualTo(tasks);
    }

    @Test
    void stopWhileACopyIsMadeTakesEffectAtOnceAndThatCopyDeletesNothing() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String first = backUpNow();
        CountDownLatch release = hangTheNextCopy();
        MvcTestResult run = mvc.post().uri("/api/backup/run").exchange();
        assertThat((Boolean) read(run, "$.copies.copying")).isTrue();

        long start = System.nanoTime();
        assertThat(mvc.delete().uri("/api/backup/copies").exchange()).hasStatus(204);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("Stop doesn't wait for the copy")
                .isLessThan(Duration.ofSeconds(5));
        assertThat(value(get("/api/backup/copies"), "$.folder")).isNull();
        release.countDown();
        copies().drain();

        assertThat(names(copiesDir)).as("the copy under way finished, but deleted no older copy after Stop")
                .contains(first).hasSize(2);
        assertThat(value(get("/api/backup/copies"), "$.folder")).isNull();
    }

    @Test
    void aFolderChosenWhileACopyIsMadeIsUsedOnceItEndsAndThePageIsToldSoAtOnce() throws Exception {
        Path first = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(first.toString(), null)).hasStatusOk();
        CountDownLatch release = hangTheNextCopy();
        copies().waitFor(Duration.ofSeconds(20)); // as installed: it isn't the 20 s a choice waits behind a copy
        mvc.post().uri("/api/backup/run").exchange();
        Path second = Files.createDirectories(tmp.resolve("synced"));

        long start = System.nanoTime();
        MvcTestResult chosen = choose(second.toString(), 2);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.folder")).as("still the folder in use").isEqualTo(first.toString());
        assertThat((String) read(chosen, "$.next.folder")).isEqualTo(second.toString());
        assertThat(readLong(chosen, "$.next.keepNewest")).isEqualTo(2);
        assertThat((Boolean) read(chosen, "$.copying")).isTrue();
        assertThat((String) read(get("/api/backup/copies"), "$.next.folder")).isEqualTo(second.toString());

        release.countDown();
        copies().drain();
        MvcTestResult after = get("/api/backup/copies");
        assertThat((String) read(after, "$.folder")).isEqualTo(second.toString());
        assertThat(readLong(after, "$.keepNewest")).isEqualTo(2);
        assertThat(value(after, "$.next")).isNull();
        assertThat(value(after, "$.refused")).isNull();
        assertThat(names(second)).containsExactly(newestFirst().get(0));
    }

    @Test
    void aFolderChosenWhileACopyIsMadeThatIsRefusedWhenItsTurnComesIsShownNeverLost() throws Exception {
        Path first = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(first.toString(), null)).hasStatusOk();
        CountDownLatch release = hangTheNextCopy();
        mvc.post().uri("/api/backup/run").exchange();
        Path link = tmp.resolve("looks-like-another-drive"); // the backups folder: refused by its real path
        link(link, DIR.toAbsolutePath());

        MvcTestResult chosen = choose(link.toString(), null);
        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.next.folder")).isEqualTo(link.toString());
        release.countDown();
        copies().drain();

        MvcTestResult after = get("/api/backup/copies");
        assertThat((String) read(after, "$.folder")).isEqualTo(first.toString());
        assertThat(value(after, "$.next")).isNull();
        assertThat((String) read(after, "$.refused.folder")).isEqualTo(link.toString());
        assertThat((String) read(after, "$.refused.reason")).startsWith("The backups are written to that folder already");
        assertThat((String) read(get("/api/backup/copies"), "$.refused.folder")).as("until the next choice or Stop")
                .isEqualTo(link.toString());

        assertThat(value(choose(first.toString(), null), "$.refused")).isNull();
        assertThat(choose(link.toString(), null)).as("not queued: the request says it").hasStatus(400);
        assertThat(value(get("/api/backup/copies"), "$.refused")).as("said once").isNull();
        assertThat(mvc.delete().uri("/api/backup/copies").exchange()).hasStatus(204);
        assertThat(value(get("/api/backup/copies"), "$.next")).isNull();
    }

    @Test
    void theServiceStoppingWhileACopyIsMadeBreaksItOffAndWaitsForItLeavingNoHalfCopy() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String first = backUpNow();
        String second = backUpNow();
        Files.delete(copiesDir.resolve(second)); // its copy lost: the newest backup waits for one
        jdbc.sql("delete from backup_copy_file where name = :name").param("name", second).update();
        // a second instance, as the service has, on the same database: stopped here instead of the test's own
        BackupCopies stopping = new BackupCopies(jdbc, getBean(BackupFiles.class),
                getBean(com.kvn.promptstore.database.DatabaseStatus.class), 300_000, 200);
        CountDownLatch reading = new CountDownLatch(1);
        stopping.useCopier(new BackupCopier(path -> {
            reading.countDown();
            try {
                new CountDownLatch(1).await(60, TimeUnit.SECONDS); // a drive that hangs, until the service stops
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Files.newInputStream(path);
        }));
        assertThat(stopping.sync().copying()).isTrue();
        assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();

        long start = System.nanoTime();
        stopping.destroy();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(BackupCopies.SHUTDOWN_WAIT);
        assertThat(stopping.queued()).as("the copy broke off before destroy returned").isZero();
        assertThat(names(copiesDir)).as("no half copy left").containsExactly(first);
    }

    @Test
    void aFolderChosenBeforeStopThatWaitsItsTurnIsSkipped() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        CountDownLatch release = hangTheNextCopy();
        backUpNow();
        Path other = tmp.resolve("other-drive").resolve("PromptBackup");
        Files.createDirectories(other.getParent());
        ExecutorService tab = Executors.newSingleThreadExecutor();
        try {
            Future<MvcTestResult> chosen = tab.submit(() -> choose(other.toString(), null));
            waitUntilQueued(2);
            assertThat(mvc.delete().uri("/api/backup/copies").exchange()).hasStatus(204);
            release.countDown();
            assertThat(chosen.get(60, TimeUnit.SECONDS)).hasStatusOk();
        } finally {
            tab.shutdownNow();
        }
        copies().drain();

        assertThat(value(get("/api/backup/copies"), "$.folder")).as("Stop came last: it counts").isNull();
        assertThat(other).as("the folder chosen before Stop was never made").doesNotExist();
    }

    @Test
    void anotherFolderStartsAgainWithTheNewestBackup() throws IOException {
        Path first = Files.createDirectories(tmp.resolve("first"));
        Path second = Files.createDirectories(tmp.resolve("second"));
        assertThat(choose(first.toString(), null)).hasStatusOk();
        String newest = backUpNow();

        MvcTestResult moved = choose(second.toString(), null);

        assertThat((String) read(moved, "$.folder")).isEqualTo(second.toString());
        assertThat((String) read(moved, "$.lastCopyName")).isEqualTo(newest);
        assertThat(names(second)).containsExactly(newest);
        assertThat(names(first)).as("the copies in the folder before stay").containsExactly(newest);
    }

    @Test
    void aFolderChosenAgainThatHasTheNewestBackupSaysItsLastCopyIsThere() throws IOException {
        Path a = Files.createDirectories(tmp.resolve("a"));
        Path b = Files.createDirectories(tmp.resolve("b"));
        assertThat(choose(a.toString(), null)).hasStatusOk();
        String newest = backUpNow();
        assertThat(choose(b.toString(), null)).hasStatusOk();

        MvcTestResult again = choose(a.toString(), null);

        assertThat((String) read(again, "$.folder")).isEqualTo(a.toString());
        assertThat((Boolean) read(again, "$.waiting")).isFalse();
        assertThat((String) read(again, "$.lastCopyName")).as("its checked copy of the newest backup is there")
                .isEqualTo(newest);
        assertThat(value(again, "$.lastCopyAt")).isNotNull();
        assertThat(names(a)).as("not copied again").containsExactly(newest);
        assertThat((String) read(get("/api/backup/copies"), "$.lastCopyName")).isEqualTo(newest);

        // a copy changed there since is no checked copy: the newest backup is copied again
        assertThat(choose(b.toString(), null)).hasStatusOk();
        Files.writeString(a.resolve(newest), "changed by someone");
        jdbc.sql("update backup_copy_file set size = size + 1 where folder = :a").param("a", a.toString()).update();
        MvcTestResult changed = choose(a.toString(), null);
        String copiedAs = read(changed, "$.lastCopyName");
        assertThat(copiedAs).as("copied again, beside the changed file, which is left alone").isNotEqualTo(newest);
        assertThat(Files.readAllBytes(a.resolve(copiedAs))).isEqualTo(Files.readAllBytes(DIR.resolve(newest)));
        assertThat(Files.readString(a.resolve(newest))).isEqualTo("changed by someone");
    }

    @Test
    void restoreListsTheBackupsInThatFolderSoAFreshInstallCanRestoreFromIt() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("from-the-old-pc"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String copied = backUpNow();
        Files.writeString(copiesDir.resolve("my-notes.txt"), "not a backup");
        // a fresh install: empty database, no backups of its own, not even the folder for them yet
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        Files.delete(DIR.resolve(copied));
        Files.delete(DIR);

        MvcTestResult list = get("/api/backup/copies/files");
        assertThat(list).hasStatusOk();
        assertThat((String) read(list, "$.folder")).isEqualTo(copiesDir.toString());
        assertThat(value(list, "$.problem")).isNull();
        assertThat(list(list, "$.files[*].name")).containsExactly(copied);
        assertThat(readLong(list, "$.files[0].size")).isEqualTo(Files.size(copiesDir.resolve(copied)));
        assertThat((Boolean) read(list, "$.files[0].madeHere")).isTrue();

        MvcTestResult restored = mvc.post().uri("/api/backup/copies/files/{name}/restore", copied).exchange();
        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.promptsImported")).isEqualTo(1);
        assertThat(jdbc.sql("select prompt from prompt_entry").query(String.class).single())
                .isEqualTo("naïve 🚀 retry?\r\n");

        assertThat(mvc.post().uri("/api/backup/copies/files/{name}/restore", "my-notes.txt").exchange())
                .hasStatus(404);
        assertThat(mvc.post().uri("/api/backup/copies/files/{name}/restore", "..\\..\\pom.xml").exchange())
                .hasStatus(404);
    }

    @Test
    void aBackupThisPcDidNotMakeIsRestoredOnlyOnceThePersonConfirms() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("shared"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String mine = backUpNow();
        // the previous PC's backup (or anyone's) synced into the same folder
        String theirs = "promptbackup-20200101-000000.json.gz";
        Files.write(copiesDir.resolve(theirs), Files.readAllBytes(DIR.resolve(mine)));
        Files.setLastModifiedTime(copiesDir.resolve(theirs), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        jdbc.sql("TRUNCATE workspace CASCADE").update();

        MvcTestResult list = get("/api/backup/copies/files");
        assertThat(list(list, "$.files[*].name")).containsExactly(mine, theirs);
        assertThat(list(list, "$.files[*].madeHere")).containsExactly(true, false);
        // another PC whose clock was ahead, or a file restored with a later time: listed by the time shown
        Files.setLastModifiedTime(copiesDir.resolve(theirs), FileTime.from(Instant.now().plusSeconds(3600)));
        assertThat(list(get("/api/backup/copies/files"), "$.files[*].name")).containsExactly(theirs, mine);

        MvcTestResult asked = mvc.post().uri("/api/backup/copies/files/{name}/restore", theirs).exchange();
        assertThat(asked).hasStatus(409);
        assertThat((String) read(asked, "$.detail")).isEqualTo("This backup wasn't made by this PC: restore it only if "
                + "you know where it came from, such as your previous PC, or this PC before Windows was reinstalled");
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();

        MvcTestResult confirmed = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true", theirs)
                .exchange();
        assertThat(confirmed).hasStatusOk();
        assertThat(readLong(confirmed, "$.promptsImported")).isEqualTo(1);

        // this PC's own copy, changed there since (same size): not this PC's any more
        byte[] changed = Files.readAllBytes(copiesDir.resolve(mine));
        changed[changed.length - 9] ^= 0x01;
        Files.write(copiesDir.resolve(mine), changed);
        assertThat(mvc.post().uri("/api/backup/copies/files/{name}/restore", mine).exchange()).hasStatus(409);
    }

    @Test
    void aBackupTooBigToUnpackIsRefusedBeforeItFillsTheMemory() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("shared"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        BackupCopies copies = copies();
        long limit = copies.restoreLimit();
        undo.add(() -> copies.restoreLimit(limit));
        copies.restoreLimit(1 << 20);
        // 8 MB of spaces packed into a few KB
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(packed)) {
            gz.write("{\"format\":\"promptbackup\",\"x\":\"".getBytes(StandardCharsets.UTF_8));
            gz.write(" ".repeat(8 << 20).getBytes(StandardCharsets.UTF_8));
        }
        Files.write(copiesDir.resolve("promptbackup-20200101-000000.json.gz"), packed.toByteArray());
        byte[] big = new byte[2 << 20];
        new Random(1).nextBytes(big);
        Files.write(copiesDir.resolve("promptbackup-20200101-000001.json.gz"), big);

        MvcTestResult bomb = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true",
                "promptbackup-20200101-000000.json.gz").exchange();
        assertThat(bomb).hasStatus(400);
        assertThat((String) read(bomb, "$.detail")).isEqualTo("The chats and notes in this backup are larger than "
                + "1 MB once unpacked, too large to restore from here. To restore it, choose the file under Restore "
                + "from a file, then Import");
        // its size alone is no reason: what it is says why it can't be restored
        MvcTestResult large = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true",
                "promptbackup-20200101-000001.json.gz").exchange();
        assertThat(large).hasStatus(400);
        assertThat((String) read(large, "$.detail")).startsWith("This file is not a PromptBackup export");
        assertThat(get("/api/backup/copies/files").getResponse().getContentAsString())
                .as("every backup there can be restored from here: nothing is marked too large").doesNotContain("tooLarge");
        try (var left = Files.list(DIR)) {
            assertThat(left.map(p -> p.getFileName().toString())).as("the service's own copy is gone")
                    .noneMatch(n -> n.startsWith("promptbackup-") && n.endsWith(".tmp"));
        }
    }

    @Test
    void aCopyFromAnotherPcWithMorePartsThanItsSizeAllowsIsRefusedBeforeItFillsTheMemory() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("shared"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        BackupCopies copies = copies();
        long limit = copies.restoreLimit();
        undo.add(() -> copies.restoreLimit(limit));
        copies.restoreLimit(1 << 20); // at most 65,536 parts
        // 100,000 chats of nothing but their numbers (security review r2): 25 bytes each in the file, over 100 in
        // memory; the parts run out long before the bytes
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(packed)) {
            gz.write("{\"format\":\"promptbackup-export\",\"version\":2,\"prompts\":[".getBytes(StandardCharsets.UTF_8));
            gz.write("{\"id\":0,\"workspaceId\":0},".repeat(100_000).getBytes(StandardCharsets.UTF_8));
            gz.write("{\"id\":0,\"workspaceId\":0}]}".getBytes(StandardCharsets.UTF_8));
        }
        Files.write(copiesDir.resolve("promptbackup-20200101-000002.json.gz"), packed.toByteArray());

        MvcTestResult refused = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true",
                "promptbackup-20200101-000002.json.gz").exchange();

        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).isEqualTo("This backup has too many parts to restore from "
                + "here. To restore it, choose the file under Restore from a file, then Import");
    }

    @Test
    void aCopyThatGrowsWhileItIsReadIsRefusedAndReadNoFurther() throws Exception {
        // security review LOW: it was copied to its end, however far it grew (a sync app still bringing it, or a file
        // that never ends); now at most the size it had when Restore was chosen
        Path copiesDir = Files.createDirectories(tmp.resolve("growing"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String mine = backUpNow();
        BackupCopies copies = copies();
        undo.add(() -> copies.beforeCopying(p -> { }));
        copies.beforeCopying(p -> {
            try {
                Files.write(p, new byte[1 << 20], java.nio.file.StandardOpenOption.APPEND);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });

        MvcTestResult refused = mvc.post().uri("/api/backup/copies/files/{name}/restore", mine).exchange();

        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).isEqualTo("This backup changed while it was read (a sync app may "
                + "still be bringing it). Wait until it is complete, then try again.");
        try (Stream<Path> left = Files.list(DIR)) {
            assertThat(left.map(p -> p.getFileName().toString())).noneMatch(n -> n.startsWith("promptbackup-restore-"));
        }
    }

    @Test
    void anotherPcsBackupWithPicturesLargerThanTheLimitIsRestoredFromHere() throws Exception {
        // a new PC restoring the old one's backup: its pictures are read one at a time, so only the chats and notes
        // count towards what the service reads from a shared folder
        byte[] large = BackupApiTest.picture(3 << 20, 7);
        MvcTestResult stored = mvc.post().uri("/api/attachments?filename=large").contentType("image/png").content(large)
                .exchange();
        assertThat(stored).hasStatus(201);
        String id = read(stored, "$.id");
        postJson("/api/notes", Map.of("workspace", "alpha", "title", "Picture", "content",
                "![a](/api/attachments/" + id + "/large.png)"));
        Path copiesDir = Files.createDirectories(tmp.resolve("from-the-old-pc"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String copied = backUpNow();
        assertThat(Files.size(copiesDir.resolve(copied))).isGreaterThan(3L << 20);
        jdbc.sql("TRUNCATE workspace, attachment, backup_copy_file CASCADE").update(); // a fresh install
        BackupCopies copies = copies();
        long limit = copies.restoreLimit();
        undo.add(() -> copies.restoreLimit(limit));
        copies.restoreLimit(1 << 20);

        MvcTestResult restored = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true", copied)
                .exchange();

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.attachmentsImported")).isEqualTo(1);
        assertThat(readLong(restored, "$.notesImported")).isEqualTo(1);
        assertThat(jdbc.sql("select data from attachment where sha256 = :id").param("id", id).query(byte[].class)
                .single()).isEqualTo(large);
    }

    @Test
    void thisPcsOwnCopyIsRestoredWhateverItsSizeAndOneSwappedForAnotherOfTheSameSizeIsNot() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String mine = backUpNow();
        BackupCopies copies = copies();
        long limit = copies.restoreLimit();
        undo.add(() -> copies.restoreLimit(limit));
        copies.restoreLimit(16); // smaller than any backup: this PC's own copy is still read like its own backups
        jdbc.sql("TRUNCATE workspace CASCADE").update();

        MvcTestResult restored = mvc.post().uri("/api/backup/copies/files/{name}/restore", mine).exchange();
        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.promptsImported")).isEqualTo(1);

        // the same name and size, other bytes (a synced file, or a gzip bomb): not this PC's, so the limit holds
        byte[] changed = Files.readAllBytes(copiesDir.resolve(mine));
        changed[changed.length - 9] ^= 0x01;
        Files.write(copiesDir.resolve(mine), changed);
        MvcTestResult swapped = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true", mine)
                .exchange();
        assertThat(swapped).hasStatus(400);
        assertThat((String) read(swapped, "$.detail")).startsWith("The chats and notes in this backup are larger than "
                + "0 MB once unpacked, too large");
    }

    @Test
    void aDriveThatFillsUpWhileACopyIsReadInIsSaidAsSuchNeverAsADamagedBackup() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String mine = backUpNow();
        catchUp();
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        BackupFiles files = getBean(BackupFiles.class);
        undo.add(() -> files.writeThrough(null));
        files.writeThrough(BackupFailureApiTest.fullFor("restore", 100)); // the copy, read into the backups folder

        MvcTestResult full = mvc.post().uri("/api/backup/copies/files/{name}/restore", mine).exchange();
        assertThat(full).hasStatus(507);
        assertThat((String) read(full, "$.detail")).isEqualTo(BackupFailureApiTest.noSpaceToRestore());
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
        assertThat(names(DIR)).as("nothing left in the backups folder").allMatch(n -> !n.endsWith(".tmp"));

        files.writeThrough(null);
        assertThat(mvc.post().uri("/api/backup/copies/files/{name}/restore", mine).exchange()).hasStatusOk();
    }

    @Test
    void aCopyKeptOnlyOnlineBySyncAppSaysHowToBringItBack() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("OneDrive").resolve("PromptBackup"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String mine = backUpNow();
        unreadable(copiesDir.resolve(mine)); // what the service meets when the data is only in the cloud
        BackupCopies copies = copies();
        undo.add(() -> copies.inTheCloudOnly(p -> false));
        copies.inTheCloudOnly(p -> p.getFileName().toString().equals(mine));

        MvcTestResult restore = mvc.post().uri("/api/backup/copies/files/{name}/restore", mine).exchange();

        assertThat(restore).hasStatus(400);
        assertThat((String) read(restore, "$.detail")).isEqualTo("This copy is only in OneDrive's cloud right now. In "
                + "File Explorer, right-click it and choose Always keep on this device, then try again");
        assertThat(BackupCopies.onlyInTheCloudText(Path.of("E:\\Dropbox\\PromptBackup"))).isEqualTo("This copy is only "
                + "online right now. In File Explorer, make it available on this device (for OneDrive: right-click it "
                + "and choose Always keep on this device), then try again");
        assertThat(BackupCopies.onlyInTheCloud(0x400000 | 0x20)).as("recall on data access").isTrue();
        assertThat(BackupCopies.onlyInTheCloud(0x40000)).as("recall on open").isTrue();
        assertThat(BackupCopies.onlyInTheCloud(0x1000)).as("offline").isTrue();
        assertThat(BackupCopies.onlyInTheCloud(0x20 | 0x400 | 0x80000)).as("archive, a pinned placeholder").isFalse();
    }

    @Test
    void theListSaysWhenTheFolderIsNotThere() {
        assertThat(choose(tmp.resolve("no-drive").resolve("PromptBackup").toString(), null)).hasStatusOk();

        MvcTestResult list = get("/api/backup/copies/files");

        assertThat(list).hasStatusOk();
        assertThat((String) read(list, "$.problem")).isEqualTo("missing");
        assertThat(list(list, "$.files")).isEmpty();
    }

    @Test
    void withNoFolderChosenThereIsNothingToListOrRestore() {
        MvcTestResult list = get("/api/backup/copies/files");
        assertThat(list).hasStatusOk();
        assertThat(value(list, "$.folder")).isNull();
        assertThat(list(list, "$.files")).isEmpty();
        assertThat(mvc.post().uri("/api/backup/copies/files/{name}/restore",
                "promptbackup-20261219-023000.json.gz").exchange()).hasStatus(404);
        assertThat(mvc.post().uri("/api/backup/copies/sync").exchange()).hasStatusOk();
    }

    @Test
    void theFolderBelongsToThisPcSoBackupsDoNotCarryItAndRestoresLeaveItAlone() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("PromptBackup-copies-marker"));
        assertThat(choose(copiesDir.toString(), 3)).hasStatusOk();
        String name = backUpNow();

        String json;
        try (var in = new GZIPInputStream(Files.newInputStream(DIR.resolve(name)))) {
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(json).doesNotContain("PromptBackup-copies-marker").doesNotContain("keepNewest")
                .doesNotContain("copies").doesNotContain(BackupCopier.digest(DIR.resolve(name)).sha256());
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        try (var in = new GZIPInputStream(new java.io.ByteArrayInputStream(export))) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).doesNotContain("copies-marker");
        }

        jdbc.sql("delete from backup_copies").update();
        assertThat(mvc.post().uri("/api/backup/files/{name}/restore", name).exchange()).hasStatusOk();
        assertThat(value(get("/api/backup/copies"), "$.folder")).as("a restore chooses no folder").isNull();
    }

    @Test
    void foldersThatCannotHoldTheCopiesAreRefusedInPlainWords() throws IOException {
        String root = tmp.getRoot().toString();
        Map<Object, String> refused = new java.util.LinkedHashMap<>();
        refused.put("", "Type the folder for the copies");
        refused.put("   ", "Type the folder for the copies");
        refused.put("relative\\folder", "Type the whole folder path, starting with its drive");
        refused.put(root, "not the whole drive");
        refused.put(DIR.toAbsolutePath().toString(), "The backups are written to that folder already");
        refused.put(DIR.toAbsolutePath().resolve("inside").toString(), "The backups are written to that folder already");
        refused.put(DIR.toAbsolutePath().getParent().toString(), "The backups folder is inside that folder");
        refused.put(tmp.resolve("ab") + "\u0007", "isn't a folder name");
        refused.put(tmp.resolve("copies\u202Egpj.exe").toString(), "characters in it that can't be seen");
        refused.put(tmp.resolve("zero\u200Bwidth").toString(), "characters in it that can't be seen");
        refused.put("x".repeat(1001), "too long");
        if (WINDOWS) {
            refused.put("\\\\server\\share\\PromptBackup", "can't use network drives or folders");
            // Windows reads any two slashes at the start as \\server\share, and \\.\pipe is a device
            refused.put("\\/server/share/PromptBackup", "can't use network drives or folders");
            refused.put("/\\server\\share\\PromptBackup", "can't use network drives or folders");
            refused.put("\\/./pipe/PromptBackup", "can't use network drives or folders");
            refused.put("/\\.\\pipe\\PromptBackup", "can't use network drives or folders");
            refused.put("E:\\a|b", "isn't a folder name");
        }
        for (var entry : refused.entrySet()) {
            MvcTestResult result = choose(entry.getKey(), null);
            assertThat(result).as(String.valueOf(entry.getKey())).hasStatus(400);
            assertThat((String) read(result, "$.detail")).as(String.valueOf(entry.getKey())).contains(entry.getValue());
        }
        Path ok = Files.createDirectories(tmp.resolve("ok"));
        for (int keep : new int[] {0, -1, 1001}) {
            MvcTestResult result = choose(ok.toString(), keep);
            assertThat(result).hasStatus(400);
            assertThat((String) read(result, "$.detail")).isEqualTo("Keep from 1 to 1000 copies there, or keep them all");
        }
        assertThat(putJson("/api/backup/copies", Map.of()).getResponse().getStatus()).isEqualTo(400);
        assertThat(value(get("/api/backup/copies"), "$.folder")).as("nothing refused was saved").isNull();
    }

    @Test
    void foldersInPromptBackupsOwnDataFolderAreRefusedAlsoThroughALink() throws Exception {
        BackupCopies copies = copies();
        Path installed = copies.dataFolder();
        if (WINDOWS) {
            assertThat(installed).isEqualTo(Path.of(System.getenv("ProgramData"), "PromptBackup"));
            MvcTestResult logs = choose(installed.resolve("logs").toString(), null);
            assertThat(logs).hasStatus(400);
            assertThat((String) read(logs, "$.detail")).isEqualTo("PromptBackup keeps its own files in that folder: "
                    + "choose a folder on another drive, a USB drive, or a folder that OneDrive or Google Drive syncs");
        }
        Path data = Files.createDirectories(tmp.resolve("ProgramData").resolve("PromptBackup"));
        Files.createDirectories(data.resolve("pgdata"));
        undo.add(() -> copies.dataFolder(installed));
        copies.dataFolder(data);
        for (Path inside : List.of(data, data.resolve("pgdata"), data.resolve("logs").resolve("copies"))) {
            MvcTestResult refused = choose(inside.toString(), null);
            assertThat(refused).as(inside.toString()).hasStatus(400);
            assertThat((String) read(refused, "$.detail")).startsWith("PromptBackup keeps its own files in that folder");
        }
        Path link = tmp.resolve("looks-like-a-usb-drive");
        link(link, data);
        MvcTestResult linked = choose(link.resolve("pgdata").toString(), null);
        assertThat(linked).hasStatus(400);
        assertThat((String) read(linked, "$.detail")).startsWith("PromptBackup keeps its own files in that folder");
        assertThat(data.resolve("pgdata")).as("nothing was written there").isEmptyDirectory();
        assertThat(data.resolve("logs")).doesNotExist();
        assertThat(value(get("/api/backup/copies"), "$.folder")).isNull();
    }

    @Test
    void aFolderWhoseRealNameHidesCharactersIsRefusedThoughItWasTypedPlainly() throws Exception {
        // reached through a short name (COPIES~1) or a link, the name typed has nothing hidden; the real one has
        Path disguised = Files.createDirectories(tmp.resolve("Copies\u202Etxt.exe"));
        Path plain = tmp.resolve("copies-plain");
        link(plain, disguised);

        MvcTestResult refused = choose(plain.toString(), null);
        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).isEqualTo("That folder's real name has characters in it that "
                + "can't be seen: make a new folder for the copies, with a plain name, and choose it");

        // a folder chosen as it was, replaced later by a link to such a folder
        Path later = Files.createDirectories(tmp.resolve("later"));
        assertThat(choose(later.toString(), null)).hasStatusOk();
        Files.delete(later);
        link(later, disguised);
        backUpNow();
        MvcTestResult status = get("/api/backup/copies");
        assertThat((String) read(status, "$.problem")).isEqualTo("unusable");
        assertThat((String) read(status, "$.problemDetail")).startsWith("That folder's real name has characters");
        assertThat(names(disguised)).isEmpty();
    }

    /** A drive letter that isn't there on this PC (as Google Drive's own drive isn't, for the service). */
    private static String driveNotThere() {
        for (char letter = 'Z'; letter >= 'H'; letter--) {
            if (!Files.exists(Path.of(letter + ":\\"))) {
                return letter + ":";
            }
        }
        throw new IllegalStateException("every drive letter is taken");
    }

    @Test
    void googleDrivesOwnDriveIsRefusedInPlainWordsAndNeverTakenForAnUnpluggedDrive() throws IOException {
        assumeThat(WINDOWS).as("drive letters").isTrue();
        String drive = driveNotThere();
        String plainly = "Google Drive's " + drive + " drive can't be used for copies. In Google Drive's settings, "
                + "choose Mirror files, then pick a folder inside My Drive (C:\\Users\\<you>\\My Drive)";

        for (String top : List.of("My Drive", "my drive", "Shared drives", "Other computers")) {
            MvcTestResult chosen = choose(drive + "\\" + top + "\\PromptBackup", null);
            assertThat(chosen).as(top).hasStatus(400);
            assertThat((String) read(chosen, "$.detail")).isEqualTo(plainly);
        }
        assertThat((String) read(choose(drive + "\\Backups\\PromptBackup", null), "$.problem"))
                .as("any other folder on a drive that isn't there: unplugged").isEqualTo("unplugged");
        Path mirrored = Files.createDirectories(tmp.resolve("My Drive").resolve("PromptBackup"));
        assertThat(choose(mirrored.toString(), null)).as("Mirror files: a folder on a disk").hasStatusOk();

        // a folder saved before this was refused
        jdbc.sql("update backup_copies set folder = :folder").param("folder", drive + "\\My Drive\\PromptBackup")
                .update();
        backUpNow();
        MvcTestResult status = get("/api/backup/copies");
        assertThat((String) read(status, "$.problem")).isEqualTo("unusable");
        assertThat((String) read(status, "$.problemDetail")).isEqualTo(plainly);
    }

    @Test
    void aNetworkFolderStoredBeforeIsNeverAskedFor() throws IOException {
        assumeThat(WINDOWS).as("network paths").isTrue();
        // a folder saved by an earlier build that let it through: nothing may connect to that computer
        jdbc.sql("insert into backup_copies (id, folder) values (1, :folder)")
                .param("folder", "\\\\192.0.2.1\\share\\PromptBackup").update();
        backUpNow();

        MvcTestResult status = get("/api/backup/copies");
        assertThat((String) read(status, "$.problem")).isEqualTo("unusable");
        assertThat((String) read(status, "$.problemDetail")).contains("can't use network drives or folders");
        MvcTestResult now = mvc.post().uri("/api/backup/copies/sync").exchange();
        assertThat((String) read(now, "$.problemDetail")).contains("can't use network drives or folders");
        assertThat((String) read(get("/api/backup/copies/files"), "$.problemDetail"))
                .contains("can't use network drives or folders");
        MvcTestResult restore = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true",
                "promptbackup-20261219-023000.json.gz").exchange();
        assertThat(restore).hasStatus(400);
        assertThat((String) read(restore, "$.detail")).contains("can't use network drives or folders");
    }

    @Test
    void aLinkToTheBackupsFolderIsRefusedByItsRealPathWhenChosenAndWhenCopying() throws Exception {
        Path link = tmp.resolve("looks-like-another-drive");
        link(link, DIR.toAbsolutePath());

        MvcTestResult refused = choose(link.toString(), null);
        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).contains("The backups are written to that folder already");
        MvcTestResult inside = choose(link.resolve("copies").toString(), null);
        assertThat(inside).hasStatus(400);
        assertThat(DIR.resolve("copies")).as("nothing was made there").doesNotExist();

        // a folder chosen as it was, replaced later by a link to the backups folder
        Path later = tmp.resolve("later");
        assertThat(choose(later.toString(), null)).hasStatusOk();
        Files.delete(later);
        link(later, DIR.toAbsolutePath());
        copies().retryEvery(Duration.ofMinutes(1));
        String name = backUpNow();
        MvcTestResult status = get("/api/backup/copies");
        assertThat((String) read(status, "$.problem")).isEqualTo("unusable");
        assertThat((String) read(status, "$.problemDetail")).contains("The backups are written to that folder already");
        assertThat(names(DIR)).containsExactly(name);

        // a folder that can't be used is looked at less often each time, as one that can't be written to
        catchUp();
        MvcTestResult twice = get("/api/backup/copies");
        assertThat((String) read(twice, "$.problem")).isEqualTo("unusable");
        assertThat(Instant.parse(read(twice, "$.nextTryAt"))).as("twice the time")
                .isEqualTo(Instant.parse(read(twice, "$.triedAt")).plus(Duration.ofMinutes(2)));
        String tried = read(twice, "$.triedAt");
        catchUp();
        assertThat((String) read(get("/api/backup/copies"), "$.triedAt")).as("not looked at again yet").isEqualTo(tried);
    }

    @Test
    void aSymbolicLinkOnTheWayIsRefusedBeforeAnythingFollowsIt() throws IOException {
        // on Windows a symbolic link may lead to another computer (\\host\share): following it, even to look, would
        // connect there. Here it leads to a folder that isn't there, so anything that followed it would say "missing".
        Path way = Files.createDirectories(tmp.resolve("way"));
        Path link = way.resolve("to-another-computer");
        try {
            Files.createSymbolicLink(link, WINDOWS ? Path.of("\\\\192.0.2.1\\share") : tmp.resolve("not-there"));
        } catch (IOException | UnsupportedOperationException e) {
            assumeThat(e).as("symbolic links can't be made here (Windows without Developer Mode)").isNull();
        }
        copies().refuseLinks(true);
        String why = "PromptBackup doesn't follow symbolic links, and the way to that folder goes through one (" + link
                + "): choose the folder it leads to, on a drive of this PC";

        MvcTestResult refused = choose(link.resolve("PromptBackup").toString(), null);
        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).isEqualTo(why);
        assertThat(BackupCopies.linkOnTheWay(way.resolve("PromptBackup"))).as("no link on the way").isNull();

        // a folder saved before it was replaced by a link
        jdbc.sql("insert into backup_copies (id, folder) values (1, :folder)")
                .param("folder", link.resolve("PromptBackup").toString()).update();
        backUpNow();
        MvcTestResult status = get("/api/backup/copies");
        assertThat((String) read(status, "$.problem")).isEqualTo("unusable");
        assertThat((String) read(status, "$.problemDetail")).isEqualTo(why);
        assertThat((String) read(get("/api/backup/copies/files"), "$.problemDetail")).isEqualTo(why);
        // and a restore from there, before anything reads the way to the file
        MvcTestResult restored = mvc.post().uri("/api/backup/copies/files/{name}/restore?fromElsewhere=true",
                "promptbackup-20261219-023000.json.gz").exchange();
        assertThat(restored).hasStatus(400);
        assertThat((String) read(restored, "$.detail")).isEqualTo(why);
        assertThat(tmp.resolve("not-there")).as("nothing was made where it leads").doesNotExist();
    }

    @Test
    void afterBackUpNowTheCopiesKnowTheBackupsSizeAndSha256WithoutReadingItAgain() throws IOException {
        // worked out while it was written: the page's status (asked every few seconds) doesn't read the backup
        MvcTestResult written = mvc.post().uri("/api/backup/run").exchange();
        assertThat(written).hasStatus(201);
        Path file = DIR.resolve((String) read(written, "$.name"));
        assertThat(copies().knownDigest(file)).contains(BackupCopier.digest(file));
        Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-01-01T00:00:00Z")));
        assertThat(copies().knownDigest(file)).as("not once the file changed").isEmpty();
    }

    @Test
    void sevenDaysWithoutACopyAreCountedFromTheLastCopyOrFromWhenTheFolderWasChosen() throws IOException {
        Path copiesDir = tmp.resolve("drive-away").resolve("PromptBackup");
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        backUpNow();
        jdbc.sql("update backup_copies set chosen_at = now() - interval '8 days'").update();

        MvcTestResult status = get("/api/backup/copies");

        assertThat(Instant.parse(read(status, "$.chosenAt"))).isBefore(Instant.now().minus(7, ChronoUnit.DAYS));
        assertThat((Boolean) read(status, "$.waiting")).isTrue();
        assertThat(value(status, "$.lastCopyAt")).isNull();
    }

    @Test
    void theStatusSaysWhetherTheStartMenuStepCanAllowTheFolder() {
        MvcTestResult status = get("/api/backup/copies");
        assertThat((Boolean) read(status, "$.windows")).isEqualTo(WINDOWS);
    }

    // ------------------------------------------------------------------ helpers

    private static org.assertj.core.data.TemporalUnitOffset within(long seconds) {
        return org.assertj.core.api.Assertions.within(seconds, ChronoUnit.SECONDS);
    }

    /**
     * Takes away every right to the folder, as the PromptBackup service has none in a person's own folders: an empty
     * access list (Windows), or no permissions at all (elsewhere). Its owner can give them back.
     */
    private void hide(Path dir) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(dir, AclFileAttributeView.class);
        if (acl != null) {
            List<AclEntry> before = acl.getAcl();
            acl.setAcl(List.of());
            undo.add(() -> {
                try {
                    acl.setAcl(before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        } else {
            assumeThat(System.getProperty("user.name")).as("root may see anything").isNotEqualTo("root");
            Set<PosixFilePermission> before = Files.getPosixFilePermissions(dir);
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("---------"));
            undo.add(() -> {
                try {
                    Files.setPosixFilePermissions(dir, before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    /** PromptBackup may see the folder and read it, but not write to it (Windows: an access list that says so). */
    private void readOnly(Path dir) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(dir, AclFileAttributeView.class);
        if (acl != null) {
            List<AclEntry> before = acl.getAcl();
            var me = dir.getFileSystem().getUserPrincipalLookupService()
                    .lookupPrincipalByName(System.getProperty("user.name"));
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(me)
                    .setPermissions(AclEntryPermission.READ_DATA, AclEntryPermission.READ_NAMED_ATTRS,
                            AclEntryPermission.EXECUTE, AclEntryPermission.READ_ATTRIBUTES,
                            AclEntryPermission.READ_ACL, AclEntryPermission.SYNCHRONIZE)
                    .build()));
            undo.add(() -> {
                try {
                    acl.setAcl(before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        } else {
            assumeThat(System.getProperty("user.name")).as("root may write anywhere").isNotEqualTo("root");
            Set<PosixFilePermission> before = Files.getPosixFilePermissions(dir);
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"));
            undo.add(() -> {
                try {
                    Files.setPosixFilePermissions(dir, before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    /** A file nobody may read (its data can't be had, as when a sync app keeps it only online). */
    private void unreadable(Path file) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl != null) {
            List<AclEntry> before = acl.getAcl();
            var me = file.getFileSystem().getUserPrincipalLookupService()
                    .lookupPrincipalByName(System.getProperty("user.name"));
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(me)
                    .setPermissions(AclEntryPermission.READ_ATTRIBUTES, AclEntryPermission.READ_ACL,
                            AclEntryPermission.WRITE_ACL, AclEntryPermission.SYNCHRONIZE)
                    .build()));
            undo.add(() -> {
                try {
                    acl.setAcl(before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        } else {
            assumeThat(System.getProperty("user.name")).as("root may read anything").isNotEqualTo("root");
            Set<PosixFilePermission> before = Files.getPosixFilePermissions(file);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
            undo.add(() -> {
                try {
                    Files.setPosixFilePermissions(file, before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    /**
     * A link to another folder: a junction on Windows (no rights needed), a symbolic link elsewhere. It is taken away
     * again (never what it points to) before the temporary folder is cleaned up.
     */
    private void link(Path link, Path target) throws Exception {
        if (WINDOWS) {
            String[] made = new String[1];
            int code = cmd(out -> made[0] = out, "mklink", "/J", link.toAbsolutePath().toString(), target.toString());
            assumeThat(code).as("mklink /J: %s", made[0]).isZero();
            undo.add(() -> cmd(out -> { }, "rmdir", link.toAbsolutePath().toString())); // the junction only
        } else {
            Files.createSymbolicLink(link, target);
            undo.add(() -> {
                try {
                    Files.deleteIfExists(link);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    private static int cmd(java.util.function.Consumer<String> output, String... arguments) {
        List<String> command = new ArrayList<>(List.of("cmd.exe", "/c"));
        command.addAll(List.of(arguments));
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            output.accept(new String(process.getInputStream().readAllBytes()));
            return process.waitFor();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}

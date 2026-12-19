package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Backup & restore › Also keep a copy in…: each backup is copied to a second folder and checked; a folder that isn't
 * there waits and catches up; nothing there is deleted unless "Keep only the newest N copies" is on; the folder
 * belongs to this PC, so backups don't carry it; restore lists the backups in that folder.
 */
class BackupCopiesApiTest extends ApiTestSupport {

    /** promptstore.backup.dir in ApiTestSupport. */
    private static final Path DIR = Path.of("target/test-backups");

    @TempDir
    Path tmp;

    private Runnable restoreRights = () -> { };

    @BeforeEach
    void emptyTheBackupsFolder() throws IOException {
        Files.createDirectories(DIR);
        try (Stream<Path> files = Files.list(DIR)) {
            for (Path f : files.toList()) {
                Files.delete(f);
            }
        }
        postJson("/api/prompts", Map.of("workspace", "alpha", "prompt", "naïve 🚀 retry?\r\n", "response", "Yes."));
    }

    @AfterEach
    void giveTheRightsBack() {
        restoreRights.run();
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

    @Test
    void noFolderIsChosenAtFirstAndBackingUpWorksAsBefore() throws IOException {
        MvcTestResult status = get("/api/backup/copies");
        assertThat(status).hasStatusOk();
        assertThat(value(status, "$.folder")).isNull();
        assertThat(value(status, "$.lastCopyAt")).isNull();
        assertThat((Boolean) read(status, "$.waiting")).isFalse();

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
        assertThat(value(chosen, "$.problem")).isNull();
        assertThat(value(chosen, "$.keepNewest")).isNull();
        assertThat(names(copiesDir)).as("only the newest: each backup holds everything").containsExactly(newest);
        assertThat(Files.readAllBytes(copiesDir.resolve(newest))).isEqualTo(Files.readAllBytes(DIR.resolve(newest)));
        assertThat((String) read(get("/api/backup/copies"), "$.lastCopyName")).isEqualTo(newest);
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
        Path drive = tmp.resolve("unplugged-drive");
        Path copiesDir = drive.resolve("PromptBackup");

        MvcTestResult chosen = choose(copiesDir.toString(), null);
        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.problem")).isEqualTo("missing");
        assertThat(drive).as("the drive is never made up").doesNotExist();

        backUpNow();
        String newest = backUpNow();
        MvcTestResult waiting = get("/api/backup/copies");
        assertThat((String) read(waiting, "$.problem")).isEqualTo("missing");
        assertThat((Boolean) read(waiting, "$.waiting")).isTrue();
        assertThat(value(waiting, "$.lastCopyAt")).isNull();
        assertThat(read(waiting, "$.triedAt").toString()).isNotBlank();
        copies().catchUp();
        assertThat(drive).as("still not there: the background check makes nothing").doesNotExist();

        Files.createDirectories(copiesDir); // the drive is plugged in again
        copies().catchUp();

        MvcTestResult caughtUp = get("/api/backup/copies");
        assertThat(value(caughtUp, "$.problem")).isNull();
        assertThat((Boolean) read(caughtUp, "$.waiting")).isFalse();
        assertThat((String) read(caughtUp, "$.lastCopyName")).isEqualTo(newest);
        assertThat(names(copiesDir)).containsExactly(newest);
        assertThat(Files.readAllBytes(copiesDir.resolve(newest))).isEqualTo(Files.readAllBytes(DIR.resolve(newest)));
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
    void nothingThereIsDeletedUnlessKeepOnlyTheNewestIsOn() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("synced"));
        for (int i = 10; i < 15; i++) {
            Files.writeString(copiesDir.resolve("promptbackup-20200101-0000" + i + ".json.gz"), "from another PC");
        }
        Files.writeString(copiesDir.resolve("my-notes.txt"), "not a backup");
        Files.writeString(copiesDir.resolve("promptbackup-20200101-000009.json.gz.tmp"), "not a backup either");
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        for (int i = 0; i < 3; i++) {
            backUpNow();
        }
        assertThat(names(copiesDir)).hasSize(5 + 3 + 2);

        MvcTestResult keepTwo = choose(copiesDir.toString(), 2);
        assertThat(keepTwo).hasStatusOk();
        assertThat(readLong(keepTwo, "$.keepNewest")).isEqualTo(2);
        assertThat(names(copiesDir)).as("turning it on deletes nothing by itself").hasSize(10);

        String newest = backUpNow();

        List<String> local = newestFirst();
        assertThat(local.get(0)).isEqualTo(newest);
        assertThat(names(copiesDir)).containsExactlyInAnyOrder(newest, local.get(1), "my-notes.txt",
                "promptbackup-20200101-000009.json.gz.tmp");
        assertThat(local).as("the backups here are never touched").hasSize(4);
    }

    @Test
    void anInterruptedCopyLeavesTheEarlierCopiesAndIsMadeAgainLater() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("usb"));
        assertThat(choose(copiesDir.toString(), 1)).hasStatusOk();
        String first = backUpNow();
        byte[] firstCopy = Files.readAllBytes(copiesDir.resolve(first));
        BackupCopies copies = copies();
        copies.useCopier(new BackupCopier(path -> {
            throw new java.nio.file.FileSystemException(path.toString(), null, "The device is not ready.");
        }));
        try {
            String second = backUpNow();

            MvcTestResult failed = get("/api/backup/copies");
            assertThat((String) read(failed, "$.problem")).isEqualTo("failed");
            assertThat((String) read(failed, "$.problemDetail")).isEqualTo("The device is not ready.");
            assertThat((Boolean) read(failed, "$.waiting")).isTrue();
            assertThat((String) read(failed, "$.lastCopyName")).isEqualTo(first);
            assertThat(names(copiesDir)).as("keep only the newest 1: nothing goes before a new copy is there")
                    .containsExactly(first);
            assertThat(Files.readAllBytes(copiesDir.resolve(first))).isEqualTo(firstCopy);

            copies.useCopier(new BackupCopier());
            copies.catchUp();

            assertThat(names(copiesDir)).containsExactly(second);
            assertThat(value(get("/api/backup/copies"), "$.problem")).isNull();
        } finally {
            copies.useCopier(new BackupCopier());
        }
    }

    @Test
    void aFolderPromptBackupMayNotWriteToIsSavedAndSaidPlainly() throws IOException {
        Path copiesDir = Files.createDirectories(tmp.resolve("OneDrive").resolve("PromptBackup"));
        denyWrites(copiesDir);

        MvcTestResult chosen = choose(copiesDir.toString(), null);

        assertThat(chosen).hasStatusOk();
        assertThat((String) read(chosen, "$.problem")).isEqualTo("denied");
        assertThat((String) read(chosen, "$.folder")).isEqualTo(copiesDir.toString());
        String waits = backUpNow();
        assertThat((Boolean) read(get("/api/backup/copies"), "$.waiting")).isTrue();

        restoreRights.run(); // the person allowed it (the Start-menu step)
        restoreRights = () -> { };
        MvcTestResult now = mvc.post().uri("/api/backup/copies/sync").exchange();

        assertThat(now).hasStatusOk();
        assertThat(value(now, "$.problem")).isNull();
        assertThat((String) read(now, "$.lastCopyName")).isEqualTo(waits);
        assertThat(names(copiesDir)).containsExactly(waits);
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
    void restoreListsTheBackupsInThatFolderSoAFreshInstallCanRestoreFromIt() throws Exception {
        Path copiesDir = Files.createDirectories(tmp.resolve("from-the-old-pc"));
        assertThat(choose(copiesDir.toString(), null)).hasStatusOk();
        String copied = backUpNow();
        Files.writeString(copiesDir.resolve("my-notes.txt"), "not a backup");
        // a fresh install: empty database, no backups of its own
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        Files.delete(DIR.resolve(copied));

        MvcTestResult list = get("/api/backup/copies/files");
        assertThat(list).hasStatusOk();
        assertThat((String) read(list, "$.folder")).isEqualTo(copiesDir.toString());
        assertThat(value(list, "$.problem")).isNull();
        assertThat(list(list, "$.files[*].name")).containsExactly(copied);
        assertThat(readLong(list, "$.files[0].size")).isEqualTo(Files.size(copiesDir.resolve(copied)));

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
                .doesNotContain("copies");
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
        refused.put(tmp.resolve("ab") + "\u0007", "isn't a folder name");
        refused.put("x".repeat(1001), "too long");
        if (FileSystems.getDefault().getSeparator().equals("\\")) {
            refused.put("\\\\server\\share\\PromptBackup", "network folders");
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
        assertThat((Boolean) read(status, "$.windows"))
                .isEqualTo(System.getProperty("os.name").startsWith("Windows"));
    }

    // ------------------------------------------------------------------ helpers

    private static org.assertj.core.data.TemporalUnitOffset within(long seconds) {
        return org.assertj.core.api.Assertions.within(seconds, ChronoUnit.SECONDS);
    }

    /** Takes away this test's right to add files to the folder (as the PromptBackup service has none in a profile). */
    private void denyWrites(Path dir) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(dir, AclFileAttributeView.class);
        if (acl != null) {
            List<AclEntry> before = acl.getAcl();
            UserPrincipal me = dir.getFileSystem().getUserPrincipalLookupService()
                    .lookupPrincipalByName(System.getProperty("user.name"));
            List<AclEntry> denied = new ArrayList<>(before);
            denied.add(0, AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(me)
                    .setPermissions(AclEntryPermission.ADD_FILE, AclEntryPermission.WRITE_DATA,
                            AclEntryPermission.ADD_SUBDIRECTORY, AclEntryPermission.APPEND_DATA)
                    .build());
            acl.setAcl(denied);
            restoreRights = () -> {
                try {
                    acl.setAcl(before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            };
        } else {
            assumeThat(System.getProperty("user.name")).as("root may write anywhere").isNotEqualTo("root");
            Set<PosixFilePermission> before = Files.getPosixFilePermissions(dir);
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"));
            restoreRights = () -> {
                try {
                    Files.setPosixFilePermissions(dir, before);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            };
        }
    }
}

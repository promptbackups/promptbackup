package com.kvn.promptstore.backup;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import com.kvn.promptstore.backup.BackupFiles.BackupFile;
import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.web.BadRequestException;

/**
 * A second copy of the backups (Backup & restore › Also keep a copy in…), so a failed or stolen disk, or a fresh
 * install of Windows, doesn't take the chats and every backup at once: the folder is on another drive, a USB drive, or
 * synced by OneDrive or Google Drive (PromptBackup only writes the file; that app uploads it).
 *
 * <p>After each backup (nightly or Back up now) the newest backup is copied there and checked ({@link BackupCopier}).
 * When the folder isn't there (a drive not plugged in) or PromptBackup may not write to it, the copy waits: a
 * background check tries again every few minutes and copies the newest backup once it can (each backup holds
 * everything, so the newest is enough). Nothing there is deleted unless "Keep only the newest N copies" is on; then
 * older backup files there go after each new copy, never other files. The folder belongs to this PC: it lives in its
 * own table, which backups ({@link BackupDocument}) don't carry, and updates keep.
 */
@Service
public class BackupCopies {

    static final int MAX_FOLDER = 1000;
    static final int MAX_KEEP = 1000;
    private static final Logger log = LoggerFactory.getLogger(BackupCopies.class);
    private static final byte[] TEST_FILE = "PromptBackup checks that it may write here. This file is deleted at once.\n"
            .getBytes(StandardCharsets.UTF_8);
    private static final String ANOTHER_FOLDER = "choose a folder on another drive, a USB drive, or a folder that "
            + "OneDrive or Google Drive syncs";

    /**
     * The copies for Backup & restore: the folder ({@code null} when none was chosen), when it was chosen, "Keep only
     * the newest N copies" ({@code null}: off), the last copy (its name there, when it was made and checked), whether
     * the newest backup still waits to be copied, why the last try failed ({@code missing}: the folder isn't there,
     * {@code denied}: PromptBackup may not write there, {@code failed}: see {@code problemDetail}; {@code null} once
     * a copy or a check worked) and when that was, and whether the Start-menu step can allow the folder (Windows).
     */
    public record Status(String folder, Instant chosenAt, Integer keepNewest, String lastCopyName, Instant lastCopyAt,
            boolean waiting, String problem, String problemDetail, Instant triedAt, boolean windows) {
    }

    /** The backups in the folder of the copies, newest first, to restore from; or why they can't be read. */
    public record Listing(String folder, String problem, String problemDetail, List<BackupFile> files) {
    }

    record Problem(String kind, String detail) {
        static final Problem MISSING = new Problem("missing", null);
        static final Problem DENIED = new Problem("denied", null);
    }

    private record Settings(String folder, Instant chosenAt, Integer keepNewest, String copiedName, String copiedAs,
            Instant copiedAt, String problem, String problemDetail, Instant triedAt) {
    }

    private final JdbcClient jdbc;
    private final BackupFiles files;
    private final DatabaseStatus database;
    private final boolean windows;
    private volatile BackupCopier copier = new BackupCopier();

    BackupCopies(JdbcClient jdbc, BackupFiles files, DatabaseStatus database) {
        this.jdbc = jdbc;
        this.files = files;
        this.database = database;
        this.windows = System.getProperty("os.name", "").startsWith("Windows");
    }

    /** Tests break the copy on the way. */
    void useCopier(BackupCopier copier) {
        this.copier = copier;
    }

    public Status status() throws IOException {
        Optional<Settings> settings = load();
        return settings.isEmpty() ? none() : status(settings.get());
    }

    /**
     * Chooses the folder (or keeps it and changes "Keep only the newest N copies"): it is made when it isn't there but
     * the folder it goes in is (never a drive or its parents), a small test file says whether PromptBackup may write
     * there, and the newest backup is copied at once. A folder PromptBackup can't use yet is kept all the same: the
     * copy waits for the drive, or for the person to allow it.
     */
    public synchronized Status choose(String typed, Integer keepNewest) throws IOException {
        Path folder = folder(typed);
        if (keepNewest != null && (keepNewest < 1 || keepNewest > MAX_KEEP)) {
            throw new BadRequestException("Keep from 1 to " + MAX_KEEP + " copies there, or keep them all");
        }
        Problem problem = prepare(folder);
        jdbc.sql("""
                insert into backup_copies (id, folder, keep_newest, problem, problem_detail, tried_at)
                values (1, :folder, cast(:keep as integer), cast(:problem as text), cast(:detail as text), now())
                on conflict (id) do update set folder = :folder, keep_newest = cast(:keep as integer),
                    problem = cast(:problem as text), problem_detail = cast(:detail as text), tried_at = now(),
                    chosen_at = case when backup_copies.folder = :folder then backup_copies.chosen_at else now() end,
                    copied_name = case when backup_copies.folder = :folder then backup_copies.copied_name end,
                    copied_as = case when backup_copies.folder = :folder then backup_copies.copied_as end,
                    copied_at = case when backup_copies.folder = :folder then backup_copies.copied_at end""")
                .param("folder", folder.toString()).param("keep", keepNewest)
                .param("problem", problem == null ? null : problem.kind())
                .param("detail", problem == null ? null : problem.detail()).update();
        log.info("Backups are copied to {} from now on{}", folder,
                keepNewest == null ? "" : " (only the newest " + copies(keepNewest) + " are kept there)");
        return sync();
    }

    /** No more copies; the ones in the folder stay. */
    public synchronized void stop() {
        jdbc.sql("delete from backup_copies").update();
    }

    /**
     * Copies the newest backup when it isn't there yet (and then, with "Keep only the newest N copies" on, deletes the
     * older backup files there). With nothing to copy, a problem of the last try is checked again. A copy that can't
     * be made is noted for the page, never thrown: the backup itself is fine.
     */
    public synchronized Status sync() throws IOException {
        Optional<Settings> found = load();
        if (found.isEmpty()) {
            return none();
        }
        Settings settings = found.get();
        Path folder = Path.of(settings.folder());
        Optional<Path> waiting = waiting(settings);
        if (waiting.isEmpty()) {
            if (settings.problem() != null) {
                note(probe(folder), settings);
            }
            return status();
        }
        BackupCopier.Copied copied;
        try {
            if (!Files.isDirectory(folder)) {
                throw new NoSuchFileException(folder.toString());
            }
            copied = copier.copy(waiting.get(), folder);
        } catch (IOException | UncheckedIOException e) {
            note(problem(folder, e instanceof UncheckedIOException u ? u.getCause() : e), settings);
            return status();
        }
        jdbc.sql("""
                update backup_copies set copied_name = :name, copied_as = :as, copied_at = now(), problem = null,
                    problem_detail = null, tried_at = now()""")
                .param("name", waiting.get().getFileName().toString()).param("as", copied.name()).update();
        log.info("Backup copied to {} ({} bytes; size and SHA-256 checked{})", folder.resolve(copied.name()),
                copied.size(), copied.alreadyThere() ? ", it was there already" : "");
        if (settings.keepNewest() != null) {
            keepOnlyTheNewest(folder, settings.keepNewest(), copied.name());
        }
        return status();
    }

    /** After each backup: its copy. Nothing here may stop a backup. */
    @EventListener
    void backupWritten(BackupWritten event) {
        try {
            if (load().isPresent()) {
                sync();
            }
        } catch (IOException | RuntimeException e) {
            log.warn("The backup {} could not be copied yet, will retry: {}", event.name(), e.getMessage());
        }
    }

    /** Every few minutes while a copy waits or the last try failed: the drive may be back, or the folder allowed. */
    @Scheduled(initialDelayString = "${promptstore.backup.copies.retry-ms:300000}",
            fixedDelayString = "${promptstore.backup.copies.retry-ms:300000}")
    void catchUp() {
        if (!database.ready()) {
            return;
        }
        try {
            Optional<Settings> settings = load();
            if (settings.isPresent() && (settings.get().problem() != null || waiting(settings.get()).isPresent())) {
                sync();
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Copying the newest backup failed, will retry: {}", e.getMessage());
        }
    }

    /** The backups in the folder of the copies, to restore from (a new PC, or a fresh install). */
    public Listing list() {
        Optional<Settings> settings = load();
        if (settings.isEmpty()) {
            return new Listing(null, null, null, List.of());
        }
        String text = settings.get().folder();
        Path folder = Path.of(text);
        if (!Files.isDirectory(folder)) {
            return new Listing(text, Problem.MISSING.kind(), null, List.of());
        }
        try {
            return new Listing(text, null, null, BackupFiles.list(folder));
        } catch (IOException | UncheckedIOException e) {
            Problem problem = problem(folder, e instanceof UncheckedIOException u ? u.getCause() : e);
            return new Listing(text, problem.kind(), problem.detail(), List.of());
        }
    }

    /** The backup of this exact name in the folder of the copies; anything else is "not found". */
    public Optional<Path> find(String name) {
        return load().flatMap(settings -> BackupFiles.find(Path.of(settings.folder()), name));
    }

    // ------------------------------------------------------------------ the folder

    /** The folder as typed (spaces around it and the quotes of Explorer's "Copy as path" dropped), or a 400. */
    Path folder(String typed) {
        String text = typed == null ? "" : typed.strip();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1).strip();
        }
        if (text.isEmpty()) {
            throw new BadRequestException("Type the folder for the copies, for example E:\\PromptBackup");
        }
        if (text.length() > MAX_FOLDER) {
            throw new BadRequestException("The folder's name is too long: use at most " + MAX_FOLDER + " characters");
        }
        if (text.chars().anyMatch(Character::isISOControl)) {
            throw new BadRequestException("That isn't a folder name this computer can use: type it again");
        }
        if (windows && (text.startsWith("\\\\") || text.startsWith("//"))) {
            throw new BadRequestException("PromptBackup can't write to network folders: " + ANOTHER_FOLDER);
        }
        Path path;
        try {
            path = Path.of(text);
        } catch (InvalidPathException e) {
            throw new BadRequestException("\"" + text + "\" isn't a folder name this computer can use: type it again");
        }
        if (!path.isAbsolute()) {
            throw new BadRequestException(
                    "Type the whole folder path, starting with its drive, for example E:\\PromptBackup");
        }
        path = path.normalize();
        if (path.getParent() == null) {
            throw new BadRequestException(
                    "Choose a folder on the drive, for example E:\\PromptBackup, not the whole drive");
        }
        if (path.startsWith(files.directory())) {
            throw new BadRequestException("The backups are written to that folder already: " + ANOTHER_FOLDER);
        }
        return path;
    }

    /** A folder chosen just now is made when the folder it goes in is there; then the test file. */
    private static Problem prepare(Path folder) {
        Path parent = folder.getParent();
        if (!Files.exists(folder) && parent != null && Files.isDirectory(parent)) {
            try {
                Files.createDirectory(folder);
            } catch (FileAlreadyExistsException e) {
                // made meanwhile
            } catch (IOException e) {
                return problem(folder, e);
            }
        }
        return probe(folder);
    }

    /** {@code null} when PromptBackup may write there: a small test file is written there and deleted at once. */
    static Problem probe(Path folder) {
        if (!Files.exists(folder)) {
            return Problem.MISSING;
        }
        if (!Files.isDirectory(folder)) {
            return new Problem("failed", "it is a file, not a folder");
        }
        Path test = folder.resolve("promptbackup-write-test-" + UUID.randomUUID() + ".tmp");
        try {
            Files.write(test, TEST_FILE, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return null;
        } catch (IOException e) {
            return problem(folder, e);
        } finally {
            try {
                Files.deleteIfExists(test);
            } catch (IOException e) {
                log.warn("The test file {} could not be deleted: {}", test, e.getMessage());
            }
        }
    }

    /** Why a copy or the test file couldn't be written, in the page's words. */
    static Problem problem(Path folder, Throwable e) {
        if (!Files.isDirectory(folder)) {
            return Problem.MISSING;
        }
        if (e instanceof AccessDeniedException) {
            return Problem.DENIED;
        }
        if (e instanceof FileSystemException f && f.getReason() != null && !f.getReason().isBlank()) {
            return new Problem("failed", f.getReason().strip());
        }
        String message = e.getMessage();
        return new Problem("failed", message == null || message.isBlank() ? e.getClass().getSimpleName()
                : message.strip().lines().findFirst().orElse(message));
    }

    // ------------------------------------------------------------------ state

    private Status none() {
        return new Status(null, null, null, null, null, false, null, null, null, windows);
    }

    private Status status(Settings s) throws IOException {
        return new Status(s.folder(), s.chosenAt(), s.keepNewest(), s.copiedAs(), s.copiedAt(),
                waiting(s).isPresent(), s.problem(), s.problemDetail(), s.triedAt(), windows);
    }

    /** The newest backup here, when it is newer than the last one copied (or none was copied to this folder yet). */
    private Optional<Path> waiting(Settings settings) throws IOException {
        Optional<Path> newest = files.newest();
        String copied = settings.copiedName();
        if (newest.isEmpty() || copied == null || !BackupFiles.NAME.matcher(copied).matches()) {
            return newest;
        }
        String name = newest.get().getFileName().toString();
        return BackupFiles.sortKey(name).compareTo(BackupFiles.sortKey(copied)) > 0 ? newest : Optional.empty();
    }

    /** The outcome of a try that copied nothing; a new or different problem goes in the log once. */
    private void note(Problem problem, Settings before) {
        String kind = problem == null ? null : problem.kind();
        String detail = problem == null ? null : problem.detail();
        if (kind != null && !(kind.equals(before.problem()) && Objects.equals(detail, before.problemDetail()))) {
            log.warn("The newest backup can't be copied to {} yet ({}{}): it is tried again in a few minutes",
                    before.folder(), kind, detail == null ? "" : ": " + detail);
        }
        jdbc.sql("""
                update backup_copies set problem = cast(:kind as text), problem_detail = cast(:detail as text),
                    tried_at = now()""").param("kind", kind).param("detail", detail).update();
    }

    /** "1 copy", "10 copies": for the log. */
    private static String copies(int n) {
        return n == 1 ? "1 copy" : n + " copies";
    }

    /** Keep only the newest N copies: older backup files there go, never the copy just made, never other files. */
    private static void keepOnlyTheNewest(Path folder, int keep, String justMade) {
        try {
            List<Path> copies = BackupFiles.backupsIn(folder).stream()
                    .filter(p -> !p.getFileName().toString().equals(justMade)).toList();
            for (Path older : copies.subList(Math.min(Math.max(keep - 1, 0), copies.size()), copies.size())) {
                Files.deleteIfExists(older);
                log.info("Deleted the older copy {} (only the newest {} are kept there)", older, copies(keep));
            }
        } catch (IOException | UncheckedIOException e) {
            log.warn("Older copies in {} could not be deleted: {}", folder, e.getMessage());
        }
    }

    private Optional<Settings> load() {
        return jdbc.sql("""
                select folder, chosen_at, keep_newest, copied_name, copied_as, copied_at, problem, problem_detail,
                    tried_at
                from backup_copies where id = 1""").query(BackupCopies::row).optional();
    }

    private static Settings row(ResultSet rs, int n) throws SQLException {
        return new Settings(rs.getString(1), instant(rs.getTimestamp(2)), rs.getObject(3, Integer.class),
                rs.getString(4), rs.getString(5), instant(rs.getTimestamp(6)), rs.getString(7), rs.getString(8),
                instant(rs.getTimestamp(9)));
    }

    private static Instant instant(Timestamp at) {
        return at == null ? null : at.toInstant();
    }
}

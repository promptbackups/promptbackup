package com.kvn.promptstore.backup;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.ToLongFunction;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.support.SmallFiles;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ErrorText;
import com.kvn.promptstore.web.InsufficientStorageException;

/**
 * Backup files in {@code promptstore.backup.dir}: written nightly ({@code promptstore.backup.cron}, default 02:30) or on
 * demand, named {@code promptbackup-YYYYMMDD-HHMMSS.json.gz}. Nothing is ever deleted automatically: a backup stays
 * until the user deletes it. Besides the backups, PromptBackup keeps only its own files in the folder: the temporary
 * files of a backup or a restore (named {@code promptbackup-…tmp}), why the last backup failed ({@value #FAILURE_FILE})
 * and its record of starts ({@link com.kvn.promptstore.support.RestartLoop}); others are never touched. Each new
 * backup is announced ({@link BackupWritten}), so {@link BackupCopies} can copy it to a second folder. A backup that
 * fails is said on Backup &amp; restore until one is written again ({@link #failure}), also after a restart: it is
 * written down in the folder.
 */
@Component
public class BackupFiles {

    /** A backup's name: its time, and a number (up to six digits) when two were written in the same second. */
    static final Pattern NAME = Pattern.compile("promptbackup-\\d{8}-\\d{6}(-\\d{1,6})?\\.json\\.gz");
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final Logger log = LoggerFactory.getLogger(BackupFiles.class);

    private final BackupService service;
    private final DatabaseStatus database;
    private final ApplicationEventPublisher events;
    private final Path dir;
    private final String schedule;

    BackupFiles(BackupService service, DatabaseStatus database, ApplicationEventPublisher events,
            @Value("${promptstore.backup.dir:backups}") String dir,
            @Value("${promptstore.backup.cron:0 30 2 * * *}") String schedule) {
        this.service = service;
        this.database = database;
        this.events = events;
        this.dir = Path.of(dir).toAbsolutePath().normalize();
        this.schedule = schedule;
    }

    public record BackupFile(String name, long size, Instant createdAt) {
    }

    /**
     * Why the last backup failed: {@code reason} is {@code memory}, {@code stopped} (PromptBackup stopped while
     * writing it), {@code disk_full}, {@code database} (not reachable), {@code database_memory} (it ran out of memory)
     * or {@code failed}; {@code detail} says it in plain words, with what to do.
     */
    public record Failure(Instant at, String reason, String detail) {
    }

    /** Where the last failure is written down until a backup is written again (it is not a backup's name). */
    static final String FAILURE_FILE = "last-backup-failed.txt";

    /** A backup being written ({@code .tmp}): one still there when PromptBackup starts was cut off. */
    private static final Pattern HALF_WRITTEN = Pattern.compile("promptbackup-\\d{8}-\\d{6}(-\\d{1,6})?\\.json\\.gz\\.tmp");

    /** What a restore reads through the disk (an upload, a picture, a copy): left only by one that was cut off. */
    /** What restoring an upload must leave free on the drive of the backups folder: the database and Windows need it. */
    static final long RESERVE = 256L << 20;
    /** How often the free space is looked at while an upload is written. */
    private static final long CHECK_EVERY = 8L << 20;

    private static final Pattern LEFT_BY_A_RESTORE = Pattern.compile("promptbackup-(import|picture|restore)-[^/\\\\]+\\.tmp");

    /** What writes a backup's content into the file (a test may make it fail): the export, gzip-compressed. */
    @FunctionalInterface
    interface Content {
        void write(OutputStream out) throws IOException;
    }

    /** A backup just written, its size and SHA-256 worked out while it was written. */
    private record Written(BackupFile file, BackupCopier.Digest digest) {
    }

    private volatile Content content;
    private volatile TempFiles.Through through;
    private volatile Failure failure;
    private volatile ToLongFunction<Path> freeSpace;

    public Path directory() {
        return dir;
    }

    /** Where a restore reads a backup through the disk: temporary files in the backups folder. */
    TempFiles scratch() {
        TempFiles.Through written = through;
        return new TempFiles(dir, written == null ? TempFiles.AS_IT_IS : written);
    }

    /** How the temporary files of a restore are written (a test fills the drive); {@code null}: as they are. */
    void writeThrough(TempFiles.Through through) {
        this.through = through;
    }

    /** Tests: the free space on the drive of the backups folder; {@code null}: as the drive says. */
    void freeSpace(ToLongFunction<Path> free) {
        this.freeSpace = free;
    }

    private long free() throws IOException {
        ToLongFunction<Path> free = freeSpace;
        Files.createDirectories(dir);
        return free != null ? free.applyAsLong(dir) : Files.getFileStore(dir).getUsableSpace();
    }

    private InsufficientStorageException almostFull() {
        return new InsufficientStorageException("The drive of the backups folder (" + dir.toAbsolutePath().normalize()
                + ") is almost full: this backup would leave less than " + (RESERVE >> 20) + " MB on it, so it wasn't "
                + "restored; nothing was changed. Free some space on it, then try again.");
    }

    /**
     * Writes an upload of {@code length} bytes (-1: not known) to a new temporary file of the backups folder as it
     * comes (never whole in memory); the caller closes it, which deletes it. What is neither gzip nor JSON is refused
     * before any of it is written, and so is one that would leave less than {@link #RESERVE} on the drive (checked
     * before, and as it comes in). Nothing is left of one that couldn't be written, and a full drive is said as such.
     */
    TempFile spool(InputStream upload, long length) throws IOException {
        BufferedInputStream in = new BufferedInputStream(upload, 1 << 16);
        lookAt(in);
        if (length > 0 && free() - length < RESERVE) {
            throw almostFull();
        }
        TempFiles scratch = scratch();
        TempFile file = scratch.create("import");
        try {
            try (OutputStream out = new BufferedOutputStream(file.writer(), 1 << 16)) {
                byte[] buffer = new byte[1 << 16];
                long written = 0;
                long checked = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    written += n;
                    if (written - checked >= CHECK_EVERY) {
                        checked = written;
                        if (free() < RESERVE) {
                            throw almostFull();
                        }
                    }
                }
            }
            return file;
        } catch (TempFiles.WriteFailed e) {
            file.close();
            throw scratch.failed(e);
        } catch (IOException | RuntimeException | Error e) {
            file.close();
            throw e;
        }
    }

    /**
     * Refuses at once what doesn't start like gzip or JSON (after a byte order mark and spaces): nothing PromptBackup
     * exported. An empty file is said as such.
     */
    private static void lookAt(BufferedInputStream in) throws IOException {
        in.mark(1 << 10);
        byte[] head = in.readNBytes(1 << 10);
        in.reset();
        if (head.length == 0) {
            throw new BadRequestException("The file is empty");
        }
        if (head.length >= 2 && (head[0] & 0xff) == 0x1f && (head[1] & 0xff) == 0x8b) {
            return;
        }
        int i = head.length >= 3 && (head[0] & 0xff) == 0xef && (head[1] & 0xff) == 0xbb && (head[2] & 0xff) == 0xbf
                ? 3 : 0;
        while (i < head.length && (head[i] == ' ' || head[i] == '\t' || head[i] == '\r' || head[i] == '\n')) {
            i++;
        }
        if (i < head.length && head[i] != '{') {
            throw new BadRequestException("This file is not a PromptBackup export: it is neither a .json.gz nor a .json "
                    + "file. Choose a .json.gz or .json file that PromptBackup exported.");
        }
    }

    public String schedule() {
        return schedule;
    }

    @Scheduled(cron = "${promptstore.backup.cron:0 30 2 * * *}")
    void nightly() {
        if (!database.ready()) {
            log.warn("Nightly backup skipped: {}", database.describe());
            failed(new Failure(Instant.now(), "database", detail("database", null)));
            return;
        }
        try {
            Written written = write();
            log.info("Nightly backup written: {} ({} bytes)", dir.resolve(written.file().name()), written.file().size());
            // its copy is made on a thread of its own
            events.publishEvent(new BackupWritten(written.file().name(), written.digest()));
        } catch (Exception | Error e) {
            log.error("Nightly backup failed", e);
        }
    }

    /**
     * Writes a new backup (atomically: temp file, then rename), then announces it: a second copy is made on a thread of
     * its own ({@link BackupCopies}), when a folder for copies was chosen. Older backups are left alone.
     */
    public BackupFile run() throws IOException {
        Written written = write();
        events.publishEvent(new BackupWritten(written.file().name(), written.digest()));
        return written.file();
    }

    /** Why the last backup failed, until one is written again; {@code null} when it didn't. */
    public Failure failure() {
        return failure;
    }

    void contentFrom(Content content) {
        this.content = content;
    }

    private synchronized Written write() throws IOException {
        try {
            Files.createDirectories(dir);
            String stamp = LocalDateTime.now().format(STAMP);
            String name = "promptbackup-" + stamp + ".json.gz";
            for (int i = 1; Files.exists(dir.resolve(name)); i++) {
                name = "promptbackup-" + stamp + "-" + i + ".json.gz";
            }
            Path tmp = dir.resolve(name + ".tmp");
            Path target = dir.resolve(name);
            MessageDigest sha = sha256();
            try {
                try (OutputStream out = new DigestOutputStream(
                        new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16), sha)) {
                    Content writer = content;
                    if (writer == null) {
                        service.writeGzip(out);
                    } else {
                        writer.write(out);
                    }
                }
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException | Error e) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException | RuntimeException gone) {
                    e.addSuppressed(gone);
                }
                throw e;
            }
            BackupFile file = info(target);
            failure = null;
            try {
                Files.deleteIfExists(dir.resolve(FAILURE_FILE));
            } catch (IOException e) {
                log.warn("{} can't be deleted: {}", dir.resolve(FAILURE_FILE), e.getMessage());
            }
            return new Written(file, new BackupCopier.Digest(file.size(), HexFormat.of().formatHex(sha.digest())));
        } catch (IOException | RuntimeException | Error e) {
            String reason = reason(e);
            failed(new Failure(Instant.now(), reason, detail(reason, e)));
            throw e;
        }
    }

    /**
     * Said until a backup is written; written down in the folder (a small file: {@link SmallFiles}), so it is said
     * after a restart too.
     */
    private void failed(Failure failed) {
        String head = failed.at() + "\n" + failed.reason() + "\n";
        String detail = SmallFiles.fitted(failed.detail(),
                SmallFiles.MAX_BYTES - head.getBytes(StandardCharsets.UTF_8).length);
        failure = new Failure(failed.at(), failed.reason(), detail);
        try {
            Files.createDirectories(dir);
            SmallFiles.write(dir.resolve(FAILURE_FILE), head + detail);
        } catch (IOException | RuntimeException e) {
            log.warn("Why the backup failed couldn't be written down in {}: {}", dir, e.getMessage());
        }
    }

    /**
     * When PromptBackup starts: what failed before is said again, and what a backup or a restore that was cut off
     * left in the folder is deleted. A backup left half written is said, unless a backup was written after it:
     * PromptBackup stopped while writing it (it ran out of memory and ended, or the computer was turned off). The page
     * already answers by then, so what was made since this PromptBackup started belongs to a backup or a restore under
     * way, and is left alone.
     */
    @EventListener(ApplicationReadyEvent.class)
    void recover() {
        Failure saved = null;
        Path written = dir.resolve(FAILURE_FILE);
        try {
            Optional<String> text = SmallFiles.read(written);
            if (text.isPresent()) {
                List<String> lines = text.get().lines().toList();
                if (lines.size() >= 3) {
                    saved = new Failure(Instant.parse(lines.get(0)), lines.get(1),
                            String.join("\n", lines.subList(2, lines.size())));
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Why the last backup failed can't be read from {}: {}", written, e.getMessage());
        }
        failure = saved;
        if (!Files.isDirectory(dir)) {
            return;
        }
        Instant started = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
        Instant cutOff = null;
        Instant newest = null;
        try (DirectoryStream<Path> all = Files.newDirectoryStream(dir)) {
            for (Path p : all) {
                String name = p.getFileName().toString();
                if (NAME.matcher(name).matches()) {
                    Instant at = modified(p);
                    newest = at != null && (newest == null || at.isAfter(newest)) ? at : newest;
                    continue;
                }
                boolean half = HALF_WRITTEN.matcher(name).matches();
                if (!half && !LEFT_BY_A_RESTORE.matcher(name).matches()) {
                    continue;
                }
                try {
                    Instant at = Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toInstant();
                    if (!at.isBefore(started)) {
                        continue; // a backup or a restore under way
                    }
                    if (half) {
                        cutOff = cutOff == null || at.isAfter(cutOff) ? at : cutOff;
                    }
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("{} was left by a backup or a restore that was cut off, and can't be deleted: {}", p,
                            e.getMessage());
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("What a backup or a restore that was cut off left in {} can't be listed: {}", dir, e.getMessage());
        }
        boolean writtenSince = newest != null && !newest.isBefore(cutOff == null ? Instant.MAX : cutOff);
        if (cutOff != null && !writtenSince && (saved == null || saved.at().isBefore(cutOff))) {
            failed(new Failure(cutOff, "stopped", detail("stopped", null)));
        }
    }

    /** When a file was last written; {@code null} when that can't be read. */
    private static Instant modified(Path p) {
        try {
            return Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toInstant();
        } catch (IOException e) {
            return null;
        }
    }

    /** What kind of failure it was (see {@link Failure}). */
    static String reason(Throwable e) {
        if (ErrorText.outOfMemory(e)) {
            return "memory";
        }
        if (TempFiles.noSpace(e)) {
            return "disk_full";
        }
        if (ErrorText.databaseOutOfMemory(e)) {
            return "database_memory";
        }
        return ErrorText.databaseUnreachable(e) ? "database" : "failed";
    }

    /** The plain words for a failure, with what to do. */
    private String detail(String reason, Throwable e) {
        return switch (reason) {
            case "memory" -> "PromptBackup ran out of memory while writing it. Choose Back up now to try again; if it "
                    + "keeps happening, the app's log has the details.";
            case "stopped" -> "PromptBackup stopped while writing it: it may have run out of memory, or the computer "
                    + "was turned off. Choose Back up now to try again.";
            case "disk_full" -> "The drive of the backups folder (" + dir + ") is full. Free some space on it, then "
                    + "choose Back up now.";
            case "database" -> "PromptBackup's database couldn't be reached. Once it runs again, choose Back up now.";
            case "database_memory" -> "PromptBackup's database ran out of memory while writing it. Choose Back up now "
                    + "to try again; if it keeps happening, the app's log has the details.";
            default -> {
                String why = fileProblem(e);
                yield "Something went wrong while writing it" + (why == null ? "" : " (" + why + ")")
                        + ". Choose Back up now to try again; if it keeps happening, the app's log has the details.";
            }
        };
    }

    /** What the file system said, in its words; {@code null} for anything else (its words are for the log). */
    private static String fileProblem(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof AccessDeniedException) {
                return "PromptBackup may not write to the backups folder";
            }
            String said = t instanceof FileSystemException fs ? fs.getReason()
                    : t instanceof IOException ? t.getMessage() : null;
            if (said != null && !said.isBlank()) {
                int nl = said.indexOf('\n');
                return SmallFiles.fitted((nl < 0 ? said : said.substring(0, nl)).strip(), 300);
            }
        }
        return null;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The backups, newest first; none when the folder isn't there yet. */
    public List<BackupFile> list() throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<BackupFile> files = new ArrayList<>();
        for (Path p : backupsIn(dir)) {
            files.add(info(p));
        }
        return files;
    }

    /**
     * The backup changed last, if there is one (the latest name among those of the same time): by time, not by name,
     * as a backup written after the clock went back has an earlier name.
     */
    Optional<Path> newest() throws IOException {
        if (!Files.isDirectory(dir)) {
            return Optional.empty();
        }
        Path newest = null;
        long newestAt = Long.MIN_VALUE;
        for (Path p : backupsIn(dir)) { // latest name first: it wins a tie
            try {
                long at = Files.getLastModifiedTime(p).toMillis();
                if (at > newestAt) {
                    newest = p;
                    newestAt = at;
                }
            } catch (IOException e) {
                // gone meanwhile
            }
        }
        return Optional.ofNullable(newest);
    }

    /** The backup with this exact name; anything that is not a backup file name is "not found". */
    public Optional<Path> find(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            return Optional.empty();
        }
        Path p = dir.resolve(name);
        return Files.isRegularFile(p) ? Optional.of(p) : Optional.empty();
    }

    /** Deletes the backup with this exact name, at the user's request; false when there is no such backup. */
    public synchronized boolean delete(String name) throws IOException {
        Optional<Path> file = find(name);
        return file.isPresent() && Files.deleteIfExists(file.get());
    }

    /** The backup files in a folder, newest first (the timestamped names sort chronologically). */
    static List<Path> backupsIn(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(p -> NAME.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparing((Path p) -> sortKey(p.getFileName().toString())).reversed())
                    .toList();
        }
    }

    /** "promptbackup-20261122-023000-2.json.gz" sorts after "...-023000.json.gz" and "...-023000-1.json.gz". */
    static String sortKey(String name) {
        String core = name.substring("promptbackup-".length(), name.length() - ".json.gz".length());
        String[] parts = core.split("-");
        int suffix = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
        return parts[0] + parts[1] + String.format("%06d", suffix);
    }

    static BackupFile info(Path p) throws IOException {
        return new BackupFile(p.getFileName().toString(), Files.size(p), Files.getLastModifiedTime(p).toInstant());
    }
}

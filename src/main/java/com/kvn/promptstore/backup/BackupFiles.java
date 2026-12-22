package com.kvn.promptstore.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.kvn.promptstore.database.DatabaseStatus;

/**
 * Backup files in {@code promptstore.backup.dir}: written nightly ({@code promptstore.backup.cron}, default 02:30) or on
 * demand, named {@code promptbackup-YYYYMMDD-HHMMSS.json.gz}. Nothing is ever deleted automatically: a backup stays
 * until the user deletes it. Other files in the folder are never touched. Each new backup is announced
 * ({@link BackupWritten}), so {@link BackupCopies} can copy it to a second folder.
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

    public Path directory() {
        return dir;
    }

    /**
     * Writes what comes in to a new file of the backups folder as it comes (never whole in memory), under a name the
     * list of backups doesn't show; the caller deletes it. Nothing is left of one that couldn't be written.
     */
    public Path spool(InputStream in) throws IOException {
        Files.createDirectories(dir);
        Path spooled = dir.resolve("promptbackup-import-" + UUID.randomUUID() + ".tmp");
        try {
            Files.copy(in, spooled);
            return spooled;
        } catch (IOException | RuntimeException | Error e) {
            Files.deleteIfExists(spooled);
            throw e;
        }
    }

    public String schedule() {
        return schedule;
    }

    @Scheduled(cron = "${promptstore.backup.cron:0 30 2 * * *}")
    void nightly() {
        if (!database.ready()) {
            log.warn("Nightly backup skipped: {}", database.describe());
            return;
        }
        try {
            BackupFile file = write();
            log.info("Nightly backup written: {} ({} bytes)", dir.resolve(file.name()), file.size());
            events.publishEvent(new BackupWritten(file.name())); // its copy is made on a thread of its own
        } catch (Exception e) {
            log.error("Nightly backup failed", e);
        }
    }

    /**
     * Writes a new backup (atomically: temp file, then rename), then announces it: a second copy is made on a thread of
     * its own ({@link BackupCopies}), when a folder for copies was chosen. Older backups are left alone.
     */
    public BackupFile run() throws IOException {
        BackupFile file = write();
        events.publishEvent(new BackupWritten(file.name()));
        return file;
    }

    private synchronized BackupFile write() throws IOException {
        Files.createDirectories(dir);
        String stamp = LocalDateTime.now().format(STAMP);
        String name = "promptbackup-" + stamp + ".json.gz";
        for (int i = 1; Files.exists(dir.resolve(name)); i++) {
            name = "promptbackup-" + stamp + "-" + i + ".json.gz";
        }
        Path tmp = dir.resolve(name + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            service.writeGzip(out);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        Path target = dir.resolve(name);
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        return info(target);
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

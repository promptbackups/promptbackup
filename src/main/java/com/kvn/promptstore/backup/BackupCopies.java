package com.kvn.promptstore.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * A second copy of the backups (Backup & restore › Also keep a copy in…), so a failed or stolen disk, or a fresh
 * install of Windows, doesn't take the chats and every backup at once: the folder is on another drive, a USB drive, or
 * synced by OneDrive or Google Drive (PromptBackup only writes the file; that app uploads it).
 *
 * <p>After each backup (nightly or Back up now) the newest backup is copied there; the copy is read back and its size
 * and SHA-256 compared with the backup's ({@link BackupCopier}): that is what "checked" means. Copies are made on a
 * thread of their own, so a drive that hangs never holds up a backup; Back up now waits for its copy a little while
 * at most. When the folder isn't there (a drive not plugged in) or PromptBackup may not write to it, the copy waits: a
 * background check tries again every few minutes and copies the newest backup once it can (each backup holds
 * everything, so the newest is enough); after copies that failed in a row it waits longer each time.
 *
 * <p>Each copy this PC makes is written down (folder, name, size, SHA-256, in {@code backup_copy_file}). Nothing there
 * is deleted unless "Keep only the newest N copies" is on, and then only older copies this PC made that still match
 * what was written down: other PCs' backups in a synced folder and every other file stay. A backup in that folder this
 * PC didn't make is restored only when the person confirms it. The folder belongs to this PC: its tables aren't in
 * backups ({@link BackupDocument}), and updates keep them.
 */
@Service
public class BackupCopies implements DisposableBean {

    static final int MAX_FOLDER = 1000;
    static final int MAX_KEEP = 1000;
    /** The longest wait between background tries after copies that failed in a row. */
    static final Duration MAX_BACKOFF = Duration.ofHours(6);
    /** How long choosing a folder waits while the copies' thread is busy before the page is told it comes next. */
    static final Duration QUEUED_WAIT = Duration.ofSeconds(1);
    /** How long the service waits, as it stops, for a copy under way to break off. */
    static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(5);
    /** Who says that a folder chosen was refused: the request while it waits, else the line (see Status.refused). */
    private static final int ASKING = 0;
    private static final int TOLD = 1;
    private static final int LEFT = 2;
    static final String NOT_MADE_HERE = "This backup wasn't made by this PC: restore it only if you know where it came "
            + "from, such as your previous PC, or this PC before Windows was reinstalled";
    static final String CHANGED_WHILE_READ = "This backup changed while it was read (a sync app may still be bringing "
            + "it). Wait until it is complete, then try again.";
    private static final Logger log = LoggerFactory.getLogger(BackupCopies.class);
    private static final byte[] TEST_FILE = "PromptBackup checks that it may write here. This file is deleted at once.\n"
            .getBytes(StandardCharsets.UTF_8);
    private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;
    /** The last try found the folder not there or not allowed: the next one starts with a small test file. */
    private static final Set<String> NOT_REACHED = Set.of("unplugged", "missing", "denied");
    /**
     * Tried less often after tries in a row that failed: a copy that failed, or a folder PromptBackup may not use or
     * not have (keep the update in {@link #note} in step).
     */
    private static final Set<String> BACKS_OFF = Set.of("failed", "denied", "unusable");
    private static final String ANOTHER_FOLDER = "choose a folder on another drive, a USB drive, or a folder that "
            + "OneDrive or Google Drive syncs";
    private static final String NETWORK = "PromptBackup can't use network drives or folders: " + ANOTHER_FOLDER;
    /** The first folders of the drive Google Drive makes for each person (its "Stream files" way), never a disk's. */
    private static final Set<String> GOOGLE_DRIVE_TOP = Set.of("my drive", "shared drives", "other computers");
    private static final String BACKUPS_IN_IT = "The backups folder is inside that folder: " + ANOTHER_FOLDER;
    private static final String BACKUPS_ALREADY = "The backups are written to that folder already: " + ANOTHER_FOLDER;
    private static final String HIDDEN_IN_REAL_NAME = "That folder's real name has characters in it that can't be "
            + "seen: make a new folder for the copies, with a plain name, and choose it";
    private static final String DATA_FOLDER = "PromptBackup keeps its own files in that folder: " + ANOTHER_FOLDER;

    /**
     * The copies for Backup & restore: the folder ({@code null} when none was chosen), when it was chosen, "Keep only
     * the newest N copies" ({@code null}: off), the last copy (its name there, when it was made and checked), whether
     * the newest backup still waits to be copied and whether a copy is being made now, why the last try failed
     * ({@code unplugged}: the folder's drive isn't there, {@code missing}: the drive is, the folder isn't,
     * {@code denied}: PromptBackup may not see or write to it, {@code failed}: see {@code problemDetail}; {@code null}
     * once a copy or a check worked), when that was and when the next background try is, whether the Start-menu
     * step can allow the folder (Windows); a folder chosen while the copies' thread was busy, used once what it does
     * now ends ({@code next}), and one chosen so that couldn't be used, with why ({@code refused}, shown until the
     * next choice or Stop).
     */
    public record Status(String folder, Instant chosenAt, Integer keepNewest, String lastCopyName, Instant lastCopyAt,
            boolean waiting, boolean copying, String problem, String problemDetail, Instant triedAt, Instant nextTryAt,
            boolean windows, Next next, Refused refused) {
    }

    /** A folder (and "Keep only the newest N") chosen while the copies' thread was busy: used once that ends. */
    public record Next(String folder, Integer keepNewest) {
    }

    /** A folder chosen while the copies' thread was busy that couldn't be used, and why (the request had answered). */
    public record Refused(String folder, String reason) {
    }

    /** A backup in the folder of the copies: {@code madeHere} when this PC made it (written down, same size). */
    public record CopyFile(String name, long size, Instant createdAt, boolean madeHere) {
    }

    /** The backups in the folder of the copies, newest first by their time, to restore from; or why they can't be read. */
    public record Listing(String folder, String problem, String problemDetail, List<CopyFile> files) {
    }

    record Problem(String kind, String detail) {
        static final Problem UNPLUGGED = new Problem("unplugged", null);
        static final Problem MISSING = new Problem("missing", null);
        static final Problem DENIED = new Problem("denied", null);
        static final Problem NOT_A_FOLDER = new Problem("failed", "it is a file, not a folder");

        /** A folder that can never be used (a network folder, Google Drive's own drive, the backups folder): why. */
        static Problem unusable(String why) {
            return new Problem("unusable", why);
        }
    }

    private record Settings(String folder, Instant chosenAt, Integer keepNewest, String copiedName, String copiedAs,
            Instant copiedAt, String problem, String problemDetail, Instant triedAt, int failures) {
    }

    private record Made(String name, long size, String sha256) {
    }

    private record Digested(String key, BackupCopier.Digest digest) {
    }

    private final JdbcClient jdbc;
    private final BackupFiles files;
    private final DatabaseStatus database;
    private final boolean windows;
    private volatile Duration retry;
    private volatile Duration wait;
    private final ExecutorService worker;
    private final AtomicInteger pending = new AtomicInteger();
    private volatile Thread workerThread;
    /** The backup written last (its name), the one to copy: see {@link #waiting}. */
    private volatile String lastWritten;
    private volatile Digested digested;
    /** The copy of each backup still being made, by the backup's name: Back up now waits for its own. */
    private final Map<String, Future<Status>> copyOf = new ConcurrentHashMap<>();
    private volatile BackupCopier copier = new BackupCopier();
    /** Tests: something happens to an older copy right before "Keep only the newest" deletes it. */
    private volatile java.util.function.Consumer<Path> beforeDeleting = p -> { };
    /** Tests: something happens to a copy between Restore reading its size and copying it. */
    private volatile java.util.function.Consumer<Path> beforeCopying = p -> { };
    /** Whether a copy that couldn't be read is kept only online by a sync app (tests: any file). */
    private volatile java.util.function.Predicate<Path> inTheCloudOnly = BackupCopies::onlyInTheCloud;
    private volatile long restoreLimit = Math.max(64L << 20, Runtime.getRuntime().maxMemory() / 4);
    /** PromptBackup's own data (%ProgramData%\PromptBackup on Windows: the database, logs, backups, settings). */
    private volatile Path dataFolder;
    /**
     * Counts the choices of a folder and the presses of Stop, as they are asked for: a choice that waits its turn on
     * the copies' thread is skipped when another one, or Stop, came after it; a copy deletes older copies only while
     * nothing changed since it began. Saving a choice and Stop hold {@link #settingsLock}.
     */
    private final AtomicLong changes = new AtomicLong();
    private final Object settingsLock = new Object();
    private final AtomicReference<Next> next = new AtomicReference<>();
    private volatile Refused refused;
    /** Whether a symbolic link on the way to the folder is refused, never followed (Windows; tests: anywhere). */
    private volatile boolean linksRefused;

    BackupCopies(JdbcClient jdbc, BackupFiles files, DatabaseStatus database,
            @Value("${promptstore.backup.copies.retry-ms:300000}") long retryMs,
            @Value("${promptstore.backup.copies.wait-ms:20000}") long waitMs) {
        this.jdbc = jdbc;
        this.files = files;
        this.database = database;
        this.windows = System.getProperty("os.name", "").startsWith("Windows");
        this.linksRefused = windows;
        this.retry = Duration.ofMillis(retryMs);
        this.wait = Duration.ofMillis(waitMs);
        String programData = System.getenv("ProgramData");
        this.dataFolder = windows && programData != null && !programData.isBlank()
                ? Path.of(programData, "PromptBackup").toAbsolutePath().normalize() : null;
        this.worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "backup-copies");
            thread.setDaemon(true);
            workerThread = thread;
            return thread;
        });
    }

    /**
     * The service stops: a copy under way is broken off (its temporary file is deleted, the copies already there stay)
     * and waited for a few seconds, so it doesn't go on writing while the service closes the database.
     */
    @Override
    public void destroy() throws InterruptedException {
        worker.shutdownNow();
        if (!worker.awaitTermination(SHUTDOWN_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
            log.warn("Backup copies: the copy under way didn't stop within {} s", SHUTDOWN_WAIT.toSeconds());
        }
    }

    /** Tests: symbolic links refused as on Windows, on any system. */
    void refuseLinks(boolean refused) {
        this.linksRefused = refused;
    }

    /** Tests break the copy on the way. */
    void useCopier(BackupCopier copier) {
        this.copier = copier;
    }

    /** Tests: which copies count as kept only online by a sync app. */
    void inTheCloudOnly(java.util.function.Predicate<Path> test) {
        this.inTheCloudOnly = test;
    }

    /** Tests: something happens to an older copy right before "Keep only the newest" deletes it. */
    void beforeDeleting(java.util.function.Consumer<Path> hook) {
        this.beforeDeleting = hook;
    }

    /** Tests: something happens to a copy between Restore reading its size and copying it. */
    void beforeCopying(java.util.function.Consumer<Path> hook) {
        this.beforeCopying = hook;
    }

    /** Tests: the time between background checks that the waits after failed copies are counted in. */
    void retryEvery(Duration retry) {
        this.retry = retry;
    }

    /** Tests: how long a request waits for the copies' thread before it answers "copying". */
    void waitFor(Duration wait) {
        this.wait = wait;
    }

    /** Tests: PromptBackup's own data folder, where no copies may go. */
    void dataFolder(Path folder) {
        this.dataFolder = folder;
    }

    Path dataFolder() {
        return dataFolder;
    }

    /** Tests restore with a smaller limit. */
    void restoreLimit(long bytes) {
        this.restoreLimit = bytes;
    }

    long restoreLimit() {
        return restoreLimit;
    }

    /** Tests: the tasks handed to the copies' thread and not done yet. */
    int queued() {
        return pending.get();
    }

    /** Tests: everything handed to the copies' thread so far is done. */
    void drain() {
        try {
            submit(() -> null).get(2, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException(e);
        }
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
    public Status choose(String typed, Integer keepNewest) throws IOException {
        Path folder = folder(typed);
        if (keepNewest != null && (keepNewest < 1 || keepNewest > MAX_KEEP)) {
            throw new BadRequestException("Keep from 1 to " + MAX_KEEP + " copies there, or keep them all");
        }
        long version;
        synchronized (settingsLock) {
            version = changes.incrementAndGet();
            refused = null;
        }
        boolean busy = pending.get() > 0;
        Next queued = new Next(folder.toString(), keepNewest);
        next.set(queued);
        AtomicInteger handover = new AtomicInteger(ASKING);
        Future<Status> task = submit(() -> {
            try {
                return chooseNow(folder, keepNewest, version, queued);
            } catch (Exception e) {
                if (!handover.compareAndSet(ASKING, TOLD)) { // the request answered already: the line says it
                    refused = new Refused(folder.toString(), e instanceof BadRequestException ? e.getMessage()
                            : failed(e).detail());
                }
                throw e;
            } finally {
                next.compareAndSet(queued, null);
            }
        });
        // behind a copy on a slow drive: answered at once, and the line says the folder is used once it ends
        Duration patience = busy && wait.compareTo(QUEUED_WAIT) > 0 ? QUEUED_WAIT : wait;
        try {
            Status done = task.get(patience.toMillis(), TimeUnit.MILLISECONDS);
            return done == null ? status() : done;
        } catch (TimeoutException e) {
            if (handover.compareAndSet(ASKING, LEFT)) {
                return status();
            }
            return await(task); // it ended just now, refused: that is this request's answer
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return status();
        } catch (ExecutionException e) {
            throw unwrap(e);
        }
    }

    /**
     * No more copies; the ones in the folder stay (and stay known as this PC's, should it be chosen again). It takes
     * effect at once, also while a copy is being made: that copy deletes no older copies any more (see
     * {@link #keepOnlyTheNewest}), and a folder chosen before Stop that still waits its turn on the copies' thread is
     * skipped, so it can't come back. A folder chosen after Stop is used as usual.
     */
    public void stop() {
        synchronized (settingsLock) {
            changes.incrementAndGet();
            next.set(null);
            refused = null;
            jdbc.sql("delete from backup_copies").update();
        }
    }

    /** Try again now (the page's button, and the Start-menu step once the folder is allowed). */
    public Status sync() throws IOException {
        return await(submit(() -> syncNow(true)));
    }

    /**
     * After Back up now: how the copy of that backup went, waiting a little while at most; {@code null} with no folder
     * chosen, or when it can't be told. Never an error: the backup was written, and what went wrong with its copy (or
     * with anything else on the copies' thread) is in the line.
     */
    public Status afterBackup(String name) {
        try {
            if (load().isEmpty()) {
                return null;
            }
            Future<Status> mine = copyOf.get(name);
            if (mine != null) {
                try {
                    return await(mine);
                } catch (IOException | RuntimeException e) {
                    // noted for the line by the copies' thread
                }
            }
            return status();
        } catch (IOException | RuntimeException e) {
            log.warn("How the copy of the backup {} went can't be told: {}", name, e.getMessage());
            return null;
        }
    }

    /** After each backup: its copy, on the copies' own thread. Nothing here may stop or hold up a backup. */
    @EventListener
    void backupWritten(BackupWritten event) {
        lastWritten = event.name();
        if (event.digest() != null) {
            remember(files.directory().resolve(event.name()), event.digest());
        }
        try {
            if (load().isPresent()) {
                copyOf.values().removeIf(Future::isDone);
                copyOf.put(event.name(), submit(() -> syncNow(false)));
            }
        } catch (RuntimeException e) {
            log.warn("The backup {} could not be copied yet, will retry: {}", event.name(), e.getMessage());
        }
    }

    /**
     * Every few minutes while a copy waits or the last try failed: the drive may be back, or the folder allowed. After
     * copies that failed in a row ({@code failed}) it waits longer each time, up to {@link #MAX_BACKOFF}.
     */
    @Scheduled(initialDelayString = "${promptstore.backup.copies.retry-ms:300000}",
            fixedDelayString = "${promptstore.backup.copies.retry-ms:300000}")
    void catchUp() {
        if (!database.ready() || pending.get() > 0) {
            return;
        }
        try {
            Optional<Settings> found = load();
            if (found.isEmpty()) {
                return;
            }
            if (due(found.get())) {
                submit(() -> syncNow(false));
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
        String key = settings.get().folder();
        Path folder = Path.of(key);
        Problem seen = look(folder);
        if (seen != null) {
            return new Listing(key, seen.kind(), seen.detail(), List.of());
        }
        try {
            Map<String, Long> mine = madeHere(key);
            List<CopyFile> found = new ArrayList<>();
            for (Path p : BackupFiles.backupsIn(folder)) {
                try {
                    BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW);
                    if (a.isRegularFile()) {
                        String name = p.getFileName().toString();
                        boolean made = Objects.equals(mine.get(name), a.size());
                        found.add(new CopyFile(name, a.size(), a.lastModifiedTime().toInstant(), made));
                    }
                } catch (IOException | RuntimeException e) {
                    // gone meanwhile, or can't be read: not listed
                }
            }
            // newest first by the time the page shows (another PC's clock or a restored file can disagree with the
            // names); the same time keeps the names' order
            found.sort(java.util.Comparator.comparing(CopyFile::createdAt).reversed());
            return new Listing(key, null, null, found);
        } catch (IOException | RuntimeException e) {
            Problem problem = problem(folder, e instanceof UncheckedIOException u ? u.getCause() : e);
            return new Listing(key, problem.kind(), problem.detail(), List.of());
        }
    }

    /**
     * Reads a backup, as often as it needs ({@link BackupService#restore}): its chats and notes (all but the pictures)
     * may be at most {@code maxOutsideAttachments} bytes once unpacked, in at most one part of its JSON for every
     * {@value BackupService#BYTES_PER_PART} of them; {@code scratch} makes its temporary files.
     */
    @FunctionalInterface
    interface Reader<T> {
        T read(BackupService.Source backup, long maxOutsideAttachments, TempFiles scratch);
    }

    /**
     * The backup of this exact name in the folder of the copies, read by {@code reader} to restore it. It is copied
     * first into the service's own folder (deleted when it is closed, also should the service stop), and the SHA-256
     * of what was copied decides whether this PC made it. Unless {@code fromElsewhere} (the person confirmed it), one
     * this PC didn't make is refused: a file anyone put in a shared folder isn't merged unasked. Any size is read: the
     * pictures one at a time, none of their fields but the data longer than 64 KB. Only the chats and notes of one this
     * PC didn't make are held to what the service can safely hold in memory ({@link #restoreLimit} bytes once
     * unpacked, in at most one part for every {@value BackupService#BYTES_PER_PART} of them), else it is to be
     * restored through Import, where the person picks the file.
     */
    public <T> T restore(String name, boolean fromElsewhere, Reader<T> reader) throws IOException {
        Settings settings = load().orElseThrow(() -> notFound(name));
        if (name == null || !BackupFiles.NAME.matcher(name).matches()) {
            throw notFound(name);
        }
        Path folder = Path.of(settings.folder());
        if (onNetwork(folder)) {
            throw new BadRequestException(NETWORK);
        }
        String link = throughALink(folder); // before anything reads the way to the file: it may lead to \\host
        if (link != null) {
            throw new BadRequestException(link);
        }
        Path file = folder.resolve(name);
        BasicFileAttributes a;
        try {
            a = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW);
        } catch (NoSuchFileException e) {
            throw notFound(name);
        }
        if (!a.isRegularFile()) {
            throw notFound(name);
        }
        long limit = restoreLimit;
        Optional<Made> mine = madeHere(settings.folder(), name);
        boolean sameSize = mine.isPresent() && mine.get().size() == a.size();
        // the copy is read into the backups folder first, which a fresh install hasn't made yet
        TempFiles scratch = files.scratch();
        try (TempFile copy = scratch.create("restore")) {
            MessageDigest sha = sha256();
            long copied;
            beforeCopying.accept(file);
            try (InputStream in = Files.newInputStream(file, NOFOLLOW)) {
                copied = copy(in, copy.writer(), sha, a.size());
            } catch (TempFiles.WriteFailed e) {
                throw scratch.failed(e);
            } catch (NoSuchFileException e) {
                throw notFound(name);
            } catch (IOException e) {
                if (inTheCloudOnly.test(file)) {
                    throw new BadRequestException(onlyInTheCloudText(folder));
                }
                throw e;
            }
            if (copied > a.size()) { // never read further: it may never end
                throw new BadRequestException(CHANGED_WHILE_READ);
            }
            boolean made = sameSize && copied == a.size()
                    && HexFormat.of().formatHex(sha.digest()).equals(mine.get().sha256());
            if (!made && !fromElsewhere) {
                throw new ConflictException(NOT_MADE_HERE);
            }
            return reader.read(copy::reader, made ? Long.MAX_VALUE : limit, scratch);
        }
    }

    /** Copies it all, and returns how many bytes it copied. */
    /** Copies to the end, but at most one byte more than {@code most}: more than {@code most} means it grew. */
    private static long copy(InputStream in, OutputStream out, MessageDigest sha, long most) throws IOException {
        byte[] buffer = new byte[1 << 16];
        long copied = 0;
        int n;
        while (copied <= most && (n = in.read(buffer, 0, (int) Math.min(buffer.length, most + 1 - copied))) > 0) {
            sha.update(buffer, 0, n);
            out.write(buffer, 0, n);
            copied += n;
        }
        return copied;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Why a backup from the folder of the copies is restored through Import instead. */
    static String tooMany() {
        return "This backup has too many parts to restore from here. To restore it, choose the file under Restore from "
                + "a file, then Import";
    }

    static String tooLarge(long limit) {
        return "The chats and notes in this backup are larger than " + limit / (1024 * 1024) + " MB once unpacked, "
                + "too large to restore from here. To restore it, choose the file under Restore from a file, then "
                + "Import";
    }

    /** A copy a sync app keeps only online (OneDrive's Files On-Demand) can't be read by the service. */
    static String onlyInTheCloudText(Path folder) {
        return folder.toString().toLowerCase(java.util.Locale.ROOT).contains("onedrive")
                ? "This copy is only in OneDrive's cloud right now. In File Explorer, right-click it and choose Always "
                        + "keep on this device, then try again"
                : "This copy is only online right now. In File Explorer, make it available on this device (for "
                        + "OneDrive: right-click it and choose Always keep on this device), then try again";
    }

    /** Offline, recall on open, recall on data access: the file's data is not on this PC (Windows' attributes). */
    static boolean onlyInTheCloud(int attributes) {
        return (attributes & (0x1000 | 0x40000 | 0x400000)) != 0;
    }

    private static boolean onlyInTheCloud(Path file) {
        try {
            return Files.getAttribute(file, "dos:attributes", NOFOLLOW) instanceof Integer attributes
                    && onlyInTheCloud(attributes);
        } catch (IOException | RuntimeException e) {
            return false; // no such attributes here (not Windows)
        }
    }

    // ------------------------------------------------------------------ the copies' thread

    /**
     * Hands a task to the copies' thread. Anything unexpected that goes wrong there is logged with its stack trace and
     * noted for the line as a failed try; a folder refused when it is chosen is the person's to read, not an error.
     */
    private Future<Status> submit(Callable<Status> task) {
        pending.incrementAndGet();
        try {
            return worker.submit(() -> {
                try {
                    return task.call();
                } catch (BadRequestException e) {
                    throw e;
                } catch (Exception | Error e) {
                    if (worker.isShutdown()) { // broken off as the service stops: made again after it starts
                        log.info("Backup copies: stopped half way as the service stops ({})", e.toString());
                        throw e;
                    }
                    log.error("Backup copies: something unexpected went wrong; it is tried again later", e);
                    noteUnexpected(e);
                    throw e;
                } finally {
                    pending.decrementAndGet();
                }
            });
        } catch (RuntimeException e) {
            pending.decrementAndGet();
            throw e;
        }
    }

    /** The task's outcome, or, when it takes longer than a little while (a slow drive), the status: copying. */
    private Status await(Future<Status> future) throws IOException {
        try {
            Status done = future.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            return done == null ? status() : done;
        } catch (TimeoutException e) {
            return status();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return status();
        } catch (ExecutionException e) {
            throw unwrap(e);
        }
    }

    /** The error of a task, as it was thrown there (an I/O error is thrown as such by the caller). */
    private static RuntimeException unwrap(ExecutionException e) throws IOException {
        Throwable cause = e.getCause();
        if (cause instanceof IOException io) {
            throw io;
        }
        if (cause instanceof RuntimeException runtime) {
            return runtime;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        return new IllegalStateException(cause);
    }

    private Status chooseNow(Path typed, Integer keepNewest, long version, Next queued) throws IOException {
        if (changes.get() != version) {
            return status(); // another folder was chosen, or Stop pressed, after this one: that one counts
        }
        String why = throughALink(typed);
        if (why == null) {
            why = overlap(realPath(typed));
        }
        if (why != null) {
            throw new BadRequestException(why);
        }
        Problem problem = prepare(typed);
        Path folder = Objects.requireNonNullElse(realPath(typed), typed); // made now, if it wasn't there
        synchronized (settingsLock) { // never after a Stop pressed meanwhile
            if (changes.get() != version) {
                return status();
            }
            saveChoice(folder, keepNewest, problem);
            next.compareAndSet(queued, null); // the line shows it as the folder now
        }
        log.info("Backups are copied to {} from now on{}", folder,
                keepNewest == null ? "" : " (only the newest " + copies(keepNewest) + " this PC made are kept there)");
        return syncNow(true);
    }

    private void saveChoice(Path folder, Integer keepNewest, Problem problem) {
        rememberAs(folder.toString());
        jdbc.sql("""
                insert into backup_copies (id, folder, keep_newest, problem, problem_detail, tried_at)
                values (1, :folder, cast(:keep as integer), cast(:problem as text), cast(:detail as text), now())
                on conflict (id) do update set folder = :folder, keep_newest = cast(:keep as integer),
                    problem = cast(:problem as text), problem_detail = cast(:detail as text), tried_at = now(),
                    failures = 0,
                    chosen_at = case when backup_copies.folder = :folder then backup_copies.chosen_at else now() end,
                    copied_name = case when backup_copies.folder = :folder then backup_copies.copied_name end,
                    copied_as = case when backup_copies.folder = :folder then backup_copies.copied_as end,
                    copied_at = case when backup_copies.folder = :folder then backup_copies.copied_at end""")
                .param("folder", folder.toString()).param("keep", keepNewest)
                .param("problem", problem == null ? null : problem.kind())
                .param("detail", problem == null ? null : problem.detail()).update();
    }

    /**
     * Copies the newest backup when it isn't there yet (and then, with "Keep only the newest N copies" on, deletes
     * older copies this PC made there). With nothing to copy, a problem of the last try is checked again. A copy that
     * can't be made is noted for the page, never thrown: the backup itself is fine.
     */
    private Status syncNow(boolean byHand) throws IOException {
        long version = changes.get();
        Optional<Settings> found = load();
        if (found.isEmpty()) {
            return none();
        }
        Settings settings = found.get();
        String key = settings.folder();
        Path folder = Path.of(key);
        Problem seen = look(folder);
        if (seen == null) {
            String why = overlap(realPath(folder));
            seen = why == null ? null : Problem.unusable(why);
        }
        if (seen != null) {
            note(seen, settings, byHand);
            return status();
        }
        Optional<Path> waiting = waiting(settings);
        if (waiting.isEmpty()) {
            lastCopyThere(settings);
        }
        if (waiting.isEmpty() || in(NOT_REACHED, settings.problem())) {
            // nothing to copy, or the folder wasn't there or allowed last time: a small test file says whether it is
            // now, before the backup is read
            Problem now = settings.problem() == null ? null : probe(folder);
            if (settings.problem() != null) {
                note(now, settings, byHand);
            }
            if (waiting.isEmpty() || now != null) {
                return status();
            }
        }
        BackupCopier.Copied copied;
        String temp = BackupCopier.tempName();
        try {
            removeTemporaryFiles(folder, key);
            jdbc.sql("insert into backup_copy_file (folder, name, temporary) values (:folder, :name, true)")
                    .param("folder", key).param("name", temp).update();
            try {
                copied = copier.copy(waiting.get(), folder, temp, digestOf(waiting.get()));
            } finally {
                if (Files.notExists(folder.resolve(temp), NOFOLLOW)) {
                    forget(key, temp); // otherwise removed before the next copy (a drive pulled out half way)
                }
            }
        } catch (IOException | UncheckedIOException e) {
            note(problem(folder, e instanceof UncheckedIOException u ? u.getCause() : e), settings, byHand);
            return status();
        }
        jdbc.sql("""
                insert into backup_copy_file (folder, name, size, sha256)
                values (:folder, :name, :size, :sha)
                on conflict (folder, name) do update set size = :size, sha256 = :sha, temporary = false,
                    made_at = clock_timestamp()""")
                .param("folder", key).param("name", copied.name()).param("size", copied.size())
                .param("sha", copied.sha256()).update();
        jdbc.sql("""
                update backup_copies set copied_name = :name, copied_as = :as, copied_at = now(), problem = null,
                    problem_detail = null, tried_at = now(), failures = 0""")
                .param("name", waiting.get().getFileName().toString()).param("as", copied.name()).update();
        log.info("Backup copied to {} ({} bytes; read back, size and SHA-256 match{})", folder.resolve(copied.name()),
                copied.size(), copied.alreadyThere() ? "; it was there already" : "");
        if (settings.keepNewest() != null) {
            keepOnlyTheNewest(folder, key, settings.keepNewest(), copied.name(), version);
        }
        return status();
    }

    // ------------------------------------------------------------------ the folder

    /**
     * The folder is remembered by its real path (as it is spelled on the disk: its case, long names, links resolved),
     * so typing it again in another case finds the copies this PC made there. On Windows, where names differ in case
     * only, the folder and the copies written down under another spelling of it take this one.
     */
    private void rememberAs(String key) {
        if (!windows) {
            return;
        }
        jdbc.sql("""
                delete from backup_copy_file old where lower(old.folder) = lower(:key) and old.folder <> :key
                    and exists (select 1 from backup_copy_file f where f.folder = :key and f.name = old.name)""")
                .param("key", key).update();
        jdbc.sql("update backup_copy_file set folder = :key where lower(folder) = lower(:key) and folder <> :key")
                .param("key", key).update();
        jdbc.sql("update backup_copies set folder = :key where lower(folder) = lower(:key) and folder <> :key")
                .param("key", key).update();
    }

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
        if (text.codePoints().anyMatch(c -> Character.getType(c) == Character.FORMAT)) {
            throw new BadRequestException("The folder's name has characters in it that can't be seen: type it again");
        }
        if (windows && (text.startsWith("\\\\") || text.startsWith("//"))) {
            throw new BadRequestException(NETWORK);
        }
        Path path;
        try {
            path = Path.of(text);
        } catch (InvalidPathException e) {
            throw new BadRequestException("\"" + text + "\" isn't a folder name this computer can use: type it again");
        }
        if (onNetwork(path)) { // typed as \/host/share or /\host\share it is \\host\share all the same
            throw new BadRequestException(NETWORK);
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
        if (windows && onGoogleDrivesOwnDrive(path)) {
            throw new BadRequestException(googleDrive(path));
        }
        if (path.startsWith(files.directory())) {
            throw new BadRequestException(BACKUPS_ALREADY);
        }
        if (files.directory().startsWith(path)) {
            throw new BadRequestException(BACKUPS_IN_IT);
        }
        Path data = dataFolder;
        if (data != null && path.startsWith(data)) {
            throw new BadRequestException(DATA_FOLDER);
        }
        return path;
    }

    /**
     * The folder's real path (links, short names and subst drives resolved): through its nearest part that is there,
     * so a folder not made yet is checked too; {@code null} when not even that can be read, or a symbolic link is on
     * the way (see {@link #linkOnTheWay}).
     */
    private Path realPath(Path folder) {
        if (throughALink(folder) != null) {
            return null;
        }
        Path tail = null;
        for (Path p = folder; p != null; p = p.getParent()) {
            try {
                Path real = p.toRealPath();
                return tail == null ? real : real.resolve(tail);
            } catch (IOException | RuntimeException e) {
                Path name = p.getFileName();
                if (name == null) {
                    return null;
                }
                tail = tail == null ? name : name.resolve(tail);
            }
        }
        return null;
    }

    /**
     * Why a folder (its real path) can't hold the copies: on a network, the backups folder, in it or holding it, or in
     * PromptBackup's own data folder; or its real name (reached through a short name such as COPIES~1, or a link) has
     * characters that can't be seen, so what the page shows isn't what it is.
     */
    private String overlap(Path real) {
        if (real == null) {
            return null; // can't be read: the copy says why
        }
        if (windows && real.toString().startsWith("\\\\")) {
            return NETWORK;
        }
        if (real.toString().codePoints().anyMatch(c -> Character.getType(c) == Character.FORMAT)) {
            return HIDDEN_IN_REAL_NAME;
        }
        Path backups = files.directory();
        try {
            backups = backups.toRealPath();
        } catch (IOException | RuntimeException e) {
            // not made yet: its name as configured
        }
        if (real.startsWith(backups)) {
            return BACKUPS_ALREADY;
        }
        if (backups.startsWith(real)) {
            return BACKUPS_IN_IT;
        }
        Path data = dataFolder == null ? null : realPath(dataFolder);
        return data != null && real.startsWith(data) ? DATA_FOLDER : null;
    }

    /**
     * Why the folder can't be used when a symbolic link is on the way to it (Windows): {@code null} when none is.
     * On Windows a symbolic link may lead to another computer (\\host\share), and anything that follows it
     * connects there.
     */
    private String throughALink(Path folder) {
        Path link = linksRefused ? linkOnTheWay(folder) : null;
        return link == null ? null : "PromptBackup doesn't follow symbolic links, and the way to that folder goes "
                + "through one (" + link + "): choose the folder it leads to, on a drive of this PC";
    }

    /**
     * The first symbolic link on the way to the folder, the folder itself included, found without following any:
     * each part is read as itself, from the drive down, and a part is read only once those above it turned out to be
     * no symbolic links. Parts that can't be read (a person's own folders, which the service may not even look at)
     * are passed over: the service can't tell what they are, but refusing them would refuse every folder in a
     * person's own folders, such as OneDrive (the allow step, run as the person, refuses links there). The walk stops
     * where the path isn't there any more. Junctions aren't symbolic links: they can
     * only lead to a disk of this PC.
     */
    static Path linkOnTheWay(Path folder) {
        Path part = folder.getRoot();
        if (part == null) {
            return null;
        }
        for (Path name : folder) {
            part = part.resolve(name);
            try {
                if (Files.readAttributes(part, BasicFileAttributes.class, NOFOLLOW).isSymbolicLink()) {
                    return part;
                }
            } catch (NoSuchFileException | java.nio.file.NotDirectoryException e) {
                return null;
            } catch (IOException | RuntimeException e) {
                // can't be read: can't tell, go on
            }
        }
        return null;
    }

    /** A folder chosen just now is made when the folder it goes in is there; then the test file. */
    private Problem prepare(Path folder) {
        Path parent = folder.getParent();
        if (look(folder) == Problem.MISSING && parent != null && look(parent) == null) {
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

    /**
     * {@code null} when the folder is there and is a folder; otherwise why not: its drive isn't there
     * ({@code unplugged}), the drive is but the folder isn't ({@code missing}), PromptBackup may not see it
     * ({@code denied}: the service gets "access denied" for a folder in a person's own folders, so it can't even tell
     * whether it is there), or it is a file; {@code unusable} for a folder on another computer or reached through a
     * symbolic link, which nothing asks for.
     */
    Problem look(Path folder) {
        if (onNetwork(folder)) {
            return Problem.unusable(NETWORK); // never asked: that would connect to another computer
        }
        String link = throughALink(folder);
        if (link != null) {
            return Problem.unusable(link);
        }
        try {
            return Files.readAttributes(folder, BasicFileAttributes.class).isDirectory() ? null : Problem.NOT_A_FOLDER;
        } catch (AccessDeniedException e) {
            return Problem.DENIED;
        } catch (NoSuchFileException e) {
            return driveThere(folder) ? Problem.MISSING : notThere(folder);
        } catch (IOException | RuntimeException e) {
            if (!driveThere(folder)) {
                return notThere(folder); // "The device is not ready."
            }
            if (!Files.exists(folder) && !Files.notExists(folder)) {
                return Problem.DENIED;
            }
            return failed(e);
        }
    }

    /** A folder whose drive the service can't see: unplugged, or Google Drive's own drive, which only its person sees. */
    private static Problem notThere(Path folder) {
        return onGoogleDrivesOwnDrive(folder) ? Problem.unusable(googleDrive(folder)) : Problem.UNPLUGGED;
    }

    /**
     * Whether a folder is on the drive Google Drive makes for the person signed in to Windows ("Stream files", G: by
     * default): the drive is there only for that person, never for the service, and its folders start with My Drive,
     * Shared drives or Other computers. A disk's own My Drive folder (Google Drive's "Mirror files" may put it
     * anywhere) is on a drive the service sees, so it isn't taken for it.
     */
    static boolean onGoogleDrivesOwnDrive(Path folder) {
        Path root = folder.getRoot();
        return root != null && root.toString().matches("[A-Za-z]:\\\\") && folder.getNameCount() > 0
                && GOOGLE_DRIVE_TOP.contains(folder.getName(0).toString().toLowerCase(java.util.Locale.ROOT))
                && !driveThere(folder);
    }

    static String googleDrive(Path folder) {
        return "Google Drive's " + folder.getRoot().toString().substring(0, 2).toUpperCase(java.util.Locale.ROOT)
                + " drive can't be used for copies. In Google Drive's settings, choose Mirror files, then pick a folder "
                + "inside My Drive (C:\\Users\\<you>\\My Drive)";
    }

    /**
     * Whether a path is on another computer (\\host\share) or is a device (\\.\pipe): its root starts with two
     * backslashes, whichever slashes were typed. Such a path is refused before anything asks for it.
     */
    static boolean onNetwork(Path path) {
        Path root = path.getRoot();
        return root != null && root.toString().startsWith("\\\\");
    }

    private static boolean driveThere(Path folder) {
        Path root = folder.getRoot();
        if (root == null) {
            return true;
        }
        try {
            Files.readAttributes(root, BasicFileAttributes.class);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** {@code null} when PromptBackup may write there: a small test file is written there and deleted at once. */
    Problem probe(Path folder) {
        Problem seen = look(folder);
        if (seen != null) {
            return seen;
        }
        Path test = folder.resolve("promptbackup-write-test-" + UUID.randomUUID() + ".tmp");
        boolean made = false;
        try (FileChannel out = FileChannel.open(test, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                NOFOLLOW)) {
            made = true;
            out.write(ByteBuffer.wrap(TEST_FILE));
            return null;
        } catch (IOException e) {
            return problem(folder, e);
        } finally {
            if (made) {
                try {
                    Files.deleteIfExists(test);
                } catch (IOException e) {
                    log.warn("The test file {} could not be deleted: {}", test, e.getMessage());
                }
            }
        }
    }

    /** Why a copy or the test file couldn't be written, in the page's words. */
    Problem problem(Path folder, Throwable e) {
        if (e instanceof AccessDeniedException) {
            return Problem.DENIED;
        }
        Problem seen = look(folder);
        return seen != null ? seen : failed(e);
    }

    private static Problem failed(Throwable e) {
        if (e instanceof FileSystemException f && f.getReason() != null && !f.getReason().isBlank()) {
            return new Problem("failed", f.getReason().strip());
        }
        String message = e.getMessage();
        return new Problem("failed", message == null || message.isBlank() ? e.getClass().getSimpleName()
                : message.strip().lines().findFirst().orElse(message));
    }

    // ------------------------------------------------------------------ the files this PC wrote there

    /**
     * Temporary files this PC left when the service stopped half way: a copy not finished is deleted; an older copy
     * renamed to be deleted (written down with its size and SHA-256) is put back under its own name, so "Keep only
     * the newest" decides again. Nothing else is ever touched.
     */
    private void removeTemporaryFiles(Path folder, String key) {
        List<Made> temps = jdbc.sql("""
                select name, size, sha256 from backup_copy_file where folder = :folder and temporary""")
                .param("folder", key).query((rs, n) -> new Made(rs.getString(1), rs.getLong(2), rs.getString(3)))
                .list();
        for (Made temp : temps) {
            String name = temp.name();
            try {
                if (BackupCopier.TEMP.matcher(name).matches()) {
                    Path p = folder.resolve(name);
                    if (Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW).isRegularFile()) {
                        if (temp.sha256() == null) {
                            Files.delete(p);
                            log.info("Deleted {}, left by a copy that stopped half way", p);
                        } else {
                            putBack(folder, key, temp);
                        }
                    }
                }
                forget(key, name);
            } catch (NoSuchFileException e) {
                forget(key, name);
            } catch (IOException | RuntimeException e) {
                log.warn("{} in {} could not be deleted yet: {}", name, folder, e.getMessage());
            }
        }
    }

    /** An older copy renamed to be deleted when the service stopped: back under its own name, if that is free. */
    private void putBack(Path folder, String key, Made temp) throws IOException {
        Optional<String> own = jdbc.sql("""
                select name from backup_copy_file
                where folder = :folder and not temporary and size = :size and sha256 = :sha
                order by made_at desc limit 1""")
                .param("folder", key).param("size", temp.size()).param("sha", temp.sha256()).query(String.class)
                .optional();
        Path p = folder.resolve(temp.name());
        if (own.isEmpty() || Files.exists(folder.resolve(own.get()), NOFOLLOW)) {
            log.warn("{} was left by a deletion that stopped half way: it is left as it is", p);
            return;
        }
        Files.move(p, folder.resolve(own.get())); // never replaces a file
        log.info("Put {} back as {}: its deletion stopped half way", p, own.get());
    }

    /**
     * Keep only the newest N copies: older copies this PC made there go (the newest made first are kept, never the
     * copy just made), and only while a file still has the size and SHA-256 written down when it was made. Anything
     * else there (another PC's backups, an export of the same name, other files) is never deleted. Right before each
     * deletion the settings are read again: nothing more is deleted once Stop was pressed, another folder chosen, or
     * "Keep only the newest" changed or turned off since this copy began.
     */
    private void keepOnlyTheNewest(Path folder, String key, int keep, String justMade, long version) {
        List<Made> made;
        try {
            made = jdbc.sql("""
                    select name, size, sha256 from backup_copy_file
                    where folder = :folder and not temporary and name <> :just
                    order by made_at desc, name desc""")
                    .param("folder", key).param("just", justMade)
                    .query((rs, n) -> new Made(rs.getString(1), rs.getLong(2), rs.getString(3))).list();
        } catch (RuntimeException e) {
            log.warn("Older copies in {} could not be listed: {}", folder, e.getMessage());
            return;
        }
        int kept = 1; // the copy just made
        for (Made m : made) {
            try {
                if (!BackupFiles.NAME.matcher(m.name()).matches()) {
                    forget(key, m.name());
                    continue;
                }
                Path p = folder.resolve(m.name());
                BasicFileAttributes a;
                try {
                    a = Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW);
                } catch (NoSuchFileException gone) {
                    forget(key, m.name());
                    continue;
                }
                if (!a.isRegularFile() || a.size() != m.size()) {
                    forget(key, m.name());
                    log.info("{} changed since this PC copied it there: it is left alone", p);
                    continue;
                }
                if (kept < keep) {
                    kept++;
                    continue;
                }
                beforeDeleting.accept(p);
                if (!stillKeeps(key, keep, version)) {
                    log.info("The older copies in {} are left: the copies' settings changed while this copy was made",
                            folder);
                    return;
                }
                String why = overlap(realPath(folder));
                if (why != null) {
                    log.warn("The older copies in {} are left: {}", folder, why);
                    return;
                }
                if (isABackup(p, m.name())) {
                    forget(key, m.name());
                    log.warn("{} is one of the backups themselves: it is left alone", p);
                    continue;
                }
                String left = deleteIfStillOurs(folder, key, m, () -> stillKeeps(key, keep, version)
                        && overlap(realPath(folder)) == null);
                if (left == null) {
                    log.info("Deleted the older copy {} (only the newest {} this PC made are kept there)", p,
                            copies(keep));
                } else {
                    log.info("{} is left alone: {}", p, left);
                }
            } catch (IOException | RuntimeException e) {
                log.warn("The older copy {} in {} could not be deleted: {}", m.name(), folder, e.getMessage());
            }
        }
    }

    /**
     * Deletes an older copy this PC made, only if it still is that copy: it is renamed to a temporary name written
     * down first (with the copy's size and SHA-256, so a stop half way puts it back), checked there, where nobody can
     * swap it any more, and deleted when its size and SHA-256 are what this PC wrote down and {@code stillWanted};
     * otherwise it is renamed back and left alone. {@code null} once deleted, else why it was left.
     */
    private String deleteIfStillOurs(Path folder, String key, Made m, java.util.function.BooleanSupplier stillWanted)
            throws IOException {
        Path p = folder.resolve(m.name());
        String temp = BackupCopier.tempName();
        jdbc.sql("""
                insert into backup_copy_file (folder, name, size, sha256, temporary)
                values (:folder, :name, :size, :sha, true)""")
                .param("folder", key).param("name", temp).param("size", m.size()).param("sha", m.sha256()).update();
        Path t = folder.resolve(temp);
        try {
            Files.move(p, t); // a rename in the same folder, never over a file
        } catch (IOException | RuntimeException e) {
            forget(key, temp);
            throw e;
        }
        Boolean ours; // null: it couldn't be read (a sync app keeps it only online): tried again next time
        String unread = null;
        try {
            ours = BackupCopier.digest(t).equals(new BackupCopier.Digest(m.size(), m.sha256()));
        } catch (IOException e) {
            ours = null;
            unread = e.getMessage();
        }
        if (Boolean.TRUE.equals(ours) && stillWanted.getAsBoolean()) {
            Files.delete(t);
            forget(key, temp);
            forget(key, m.name());
            return null;
        }
        Files.move(t, p); // back under its own name
        forget(key, temp);
        if (Boolean.FALSE.equals(ours)) {
            forget(key, m.name());
        }
        return ours == null ? "it couldn't be read (" + unread + ")"
                : ours ? "the copies' settings changed meanwhile" : "it changed since this PC copied it there";
    }

    /** Whether a file in the folder of the copies is one of the backups themselves (a hard link, or through a link). */
    private boolean isABackup(Path p, String name) {
        try {
            return Files.isSameFile(p, files.directory().resolve(name));
        } catch (IOException | RuntimeException e) {
            return false; // no backup of that name: not the same file
        }
    }

    /** Whether the folder and "Keep only the newest N" are still what they were when the copy began. */
    private boolean stillKeeps(String key, int keep, long version) {
        if (changes.get() != version) {
            return false;
        }
        Optional<Settings> now = load();
        return now.isPresent() && now.get().folder().equals(key) && Objects.equals(now.get().keepNewest(), keep);
    }

    /** The copies this PC made in the folder: name → size. */
    private Map<String, Long> madeHere(String key) {
        Map<String, Long> made = new HashMap<>();
        jdbc.sql("select name, size from backup_copy_file where folder = :folder and not temporary")
                .param("folder", key).query(rs -> {
                    made.put(rs.getString(1), rs.getLong(2));
                });
        return made;
    }

    /** This PC's record of the copy of that name in the folder: its size and SHA-256. */
    private Optional<Made> madeHere(String key, String name) {
        return jdbc.sql("""
                select name, size, sha256 from backup_copy_file
                where folder = :folder and name = :name and not temporary""")
                .param("folder", key).param("name", name)
                .query((rs, n) -> new Made(rs.getString(1), rs.getLong(2), rs.getString(3))).optional();
    }

    private void forget(String key, String name) {
        jdbc.sql("delete from backup_copy_file where folder = :folder and name = :name")
                .param("folder", key).param("name", name).update();
    }

    private static NotFoundException notFound(String name) {
        return new NotFoundException("No backup named \"" + name + "\" in the folder of the copies");
    }

    // ------------------------------------------------------------------ state

    private Status none() {
        return new Status(null, null, null, null, null, false, copying(), null, null, null, null, windows, next.get(),
                refused);
    }

    /** Whether a copy is under way: on the copies' own thread, other than the task asking. */
    private boolean copying() {
        return pending.get() > (Thread.currentThread() == workerThread ? 1 : 0);
    }

    private Status status(Settings s) throws IOException {
        return new Status(s.folder(), s.chosenAt(), s.keepNewest(), s.copiedAs(), s.copiedAt(),
                waiting(s).isPresent(), copying(), s.problem(), s.problemDetail(), s.triedAt(),
                s.problem() == null ? null : nextTryAt(s), windows, next.get(), refused);
    }

    /**
     * Whether the background check tries now: when the newest backup waits, or the folder wasn't there (only a look
     * and a test file, at every check), or after a copy that failed, or a folder not allowed, once; after tries like
     * these in a row, once {@link #nextTryAt} has come (within half a check).
     */
    private boolean due(Settings s) throws IOException {
        if (s.problem() == null) {
            return waiting(s).isPresent();
        }
        if (!in(BACKS_OFF, s.problem()) || s.failures() <= 1) {
            return true;
        }
        return !Instant.now().plus(retry.dividedBy(2)).isBefore(nextTryAt(s));
    }

    /**
     * When the background check tries again: a few minutes after the last try; after copies that failed (or found
     * the folder not allowed) in a row, twice as long for each such try after the first, at most {@link #MAX_BACKOFF}.
     */
    private Instant nextTryAt(Settings s) {
        Instant tried = s.triedAt() == null ? Instant.EPOCH : s.triedAt();
        if (!in(BACKS_OFF, s.problem()) || s.failures() <= 1) {
            return tried.plus(retry);
        }
        Duration backoff = retry.multipliedBy(1L << Math.min(s.failures() - 1, 20));
        return tried.plus(backoff.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff);
    }

    /**
     * The newest backup, when this PC has no copy of it in the folder (none written down with its size and SHA-256).
     * The newest is the one written last (Back up now or the nightly backup), else the one changed last: never the
     * last by name, as a backup written after the clock went back (summer time ending, travel) has an earlier name.
     */
    private Optional<Path> waiting(Settings settings) throws IOException {
        Optional<Path> newest = latest();
        if (newest.isEmpty()) {
            return newest;
        }
        BackupCopier.Digest digest = digestOf(newest.get());
        boolean copied = jdbc.sql("""
                select count(*) from backup_copy_file
                where folder = :folder and not temporary and size = :size and sha256 = :sha""")
                .param("folder", settings.folder()).param("size", digest.size()).param("sha", digest.sha256())
                .query(Long.class).single() > 0;
        return copied ? Optional.empty() : newest;
    }

    /**
     * The newest backup has a checked copy in the folder (one this PC made, its size and SHA-256 written down) that
     * the line doesn't name as the last copy: a folder chosen again (A, then B, then A) has it from before. That copy
     * becomes the last one, with the time it was made.
     */
    private void lastCopyThere(Settings settings) throws IOException {
        Optional<Path> newest = latest();
        if (newest.isEmpty() || newest.get().getFileName().toString().equals(settings.copiedName())) {
            return;
        }
        BackupCopier.Digest digest = digestOf(newest.get());
        jdbc.sql("""
                update backup_copies c set copied_name = :name, copied_as = f.name, copied_at = f.made_at
                from (select name, made_at from backup_copy_file
                      where folder = :folder and not temporary and size = :size and sha256 = :sha
                      order by made_at desc limit 1) f
                where c.id = 1 and c.folder = :folder""")
                .param("name", newest.get().getFileName().toString()).param("folder", settings.folder())
                .param("size", digest.size()).param("sha", digest.sha256()).update();
    }

    /** The backup written last, while it is there; else the one changed last. */
    private Optional<Path> latest() throws IOException {
        String name = lastWritten;
        if (name != null) {
            Path written = files.directory().resolve(name);
            if (Files.isRegularFile(written, NOFOLLOW)) {
                return Optional.of(written);
            }
        }
        return files.newest();
    }

    /**
     * The size and SHA-256 of a backup, read once while it stays the same (the page asks every few seconds); those of
     * a backup just written are known already (see {@link #remember}).
     */
    private BackupCopier.Digest digestOf(Path backup) throws IOException {
        BasicFileAttributes a = Files.readAttributes(backup, BasicFileAttributes.class, NOFOLLOW);
        String key = key(backup, a);
        Digested known = digested;
        if (known != null && known.key().equals(key)) {
            return known.digest();
        }
        BackupCopier.Digest digest = BackupCopier.digest(backup);
        digested = new Digested(key, digest);
        return digest;
    }

    private static String key(Path backup, BasicFileAttributes a) {
        return backup.toAbsolutePath().normalize() + "|" + a.size() + "|" + a.lastModifiedTime().toMillis();
    }

    /** The size and SHA-256 worked out while the backup was written, for as long as it stays as it was then. */
    private void remember(Path backup, BackupCopier.Digest digest) {
        try {
            BasicFileAttributes a = Files.readAttributes(backup, BasicFileAttributes.class, NOFOLLOW);
            if (a.size() == digest.size()) {
                digested = new Digested(key(backup, a), digest);
            }
        } catch (IOException | RuntimeException e) {
            // gone already: nothing to remember
        }
    }

    /** What is known of the backup's size and SHA-256 without reading it; empty once it changed. */
    Optional<BackupCopier.Digest> knownDigest(Path backup) {
        Digested known = digested;
        try {
            BasicFileAttributes a = Files.readAttributes(backup, BasicFileAttributes.class, NOFOLLOW);
            return known != null && known.key().equals(key(backup, a)) ? Optional.of(known.digest()) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /**
     * The outcome of a try that copied nothing; a new or different problem goes in the log once. A try the person
     * asked for ({@code byHand}: Try again now, choosing the folder) doesn't make the background check wait longer.
     */
    private void note(Problem problem, Settings before, boolean byHand) {
        String kind = problem == null ? null : problem.kind();
        String detail = problem == null ? null : problem.detail();
        if (kind != null && !(kind.equals(before.problem()) && Objects.equals(detail, before.problemDetail()))) {
            log.warn("The newest backup can't be copied to {} yet ({}{}): it is tried again later", before.folder(),
                    kind, detail == null ? "" : ": " + detail);
        }
        jdbc.sql("""
                update backup_copies set problem = cast(:kind as text), problem_detail = cast(:detail as text),
                    tried_at = now(),
                    failures = case when cast(:kind as text) is null
                            or cast(:kind as text) not in ('failed', 'denied', 'unusable') then 0
                        when :byHand then failures else failures + 1 end""")
                .param("kind", kind).param("detail", detail).param("byHand", byHand).update();
    }

    private static boolean in(Set<String> kinds, String problem) {
        return problem != null && kinds.contains(problem);
    }

    /** Something unexpected on the copies' thread: a failed try for the line (when a folder is chosen). */
    private void noteUnexpected(Throwable e) {
        try {
            jdbc.sql("""
                    update backup_copies set problem = 'failed', problem_detail = :detail, tried_at = now(),
                        failures = failures + 1""")
                    .param("detail", failed(e).detail()).update();
        } catch (RuntimeException again) {
            log.warn("That could not be noted for the page either: {}", again.getMessage());
        }
    }

    /** "1 copy", "10 copies": for the log. */
    private static String copies(int n) {
        return n == 1 ? "1 copy" : n + " copies";
    }

    private Optional<Settings> load() {
        return jdbc.sql("""
                select folder, chosen_at, keep_newest, copied_name, copied_as, copied_at, problem, problem_detail,
                    tried_at, failures
                from backup_copies where id = 1""").query(BackupCopies::row).optional();
    }

    private static Settings row(ResultSet rs, int n) throws SQLException {
        return new Settings(rs.getString(1), instant(rs.getTimestamp(2)), rs.getObject(3, Integer.class),
                rs.getString(4), rs.getString(5), instant(rs.getTimestamp(6)), rs.getString(7), rs.getString(8),
                instant(rs.getTimestamp(9)), rs.getInt(10));
    }

    private static Instant instant(Timestamp at) {
        return at == null ? null : at.toInstant();
    }
}

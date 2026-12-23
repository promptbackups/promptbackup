package com.kvn.promptstore.chatimport;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The temporary copies Import from VS Code reads session files from, in a folder of this running instance's own inside
 * the temporary folder, held by a lock while it runs. One started later deletes what a stopped one left (its lock is
 * free) and never the copies another running one is reading. Only names made here are ever deleted (a folder: the prefix
 * and digits; in it digits and {@code .tmp}, and the lock; an earlier version's copy: the prefix, digits, {@code .tmp}),
 * and no link with such a name is followed, a Windows junction neither: the temporary folder is shared.
 */
final class TempCopies implements AutoCloseable {

    /** What the folders are called; versions up to 1.27.0 named each copy so, straight in the temporary folder. */
    static final String PREFIX = "promptbackup-copilot-";
    static final String LOCK = "in-use.lock";
    /** A leftover no lock speaks for (an earlier version's copy) waits this long: its owner may still be reading it. */
    static final Duration UNCLAIMED = Duration.ofHours(1);
    /** The names {@link Files#createTempDirectory} and {@link Files#createTempFile} give: digits after the prefix. */
    private static final Pattern FOLDER = Pattern.compile(PREFIX + "\\d+");
    private static final Pattern COPY = Pattern.compile("\\d+\\.tmp");
    private static final Pattern EARLIER_COPY = Pattern.compile(PREFIX + "\\d+\\.tmp");

    private static final Logger log = LoggerFactory.getLogger(TempCopies.class);

    private final Path temp;
    private Path folder;
    private FileChannel lock;

    TempCopies(Path temp) {
        this.temp = temp;
    }

    /** This instance's folder; null until a copy is made. */
    synchronized Path folder() {
        return folder;
    }

    /** A new, empty temporary file for a copy. */
    synchronized Path create() throws IOException {
        if (folder == null || !Files.isDirectory(folder)) {
            open();
        }
        return Files.createTempFile(folder, "", ".tmp");
    }

    private void open() throws IOException {
        close();
        Path made = Files.createTempDirectory(temp, PREFIX);
        lock = FileChannel.open(made.resolve(LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        lock.lock(); // held until the channel closes, or the process ends however it ends
        folder = made;
    }

    /** Deletes what instances that stopped left behind. */
    synchronized void removeLeftovers() {
        try (DirectoryStream<Path> found = Files.newDirectoryStream(temp, PREFIX + "*")) {
            for (Path left : found) {
                BasicFileAttributes is = attributes(left);
                if (is == null || left.equals(folder) || is.isSymbolicLink() || is.isOther()) {
                    continue; // a junction is "other", and also says it is a directory
                }
                if (is.isDirectory()) {
                    if (named(left, FOLDER)) {
                        removeUnused(left, is);
                    }
                } else if (named(left, EARLIER_COPY) && old(is)) {
                    delete(left);
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            log.warn("Could not look for temporary import files left behind: {}", e.getMessage());
        }
    }

    private static void removeUnused(Path dir, BasicFileAttributes is) {
        Path lockFile = dir.resolve(LOCK);
        if (Files.exists(lockFile, LinkOption.NOFOLLOW_LINKS)) {
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                if (channel.tryLock() == null) {
                    return; // another running instance's
                }
            } catch (OverlappingFileLockException e) {
                return; // held in this process
            } catch (IOException e) {
                log.warn("Could not tell whether the temporary import folder {} is in use: {}", dir, e.getMessage());
                return;
            }
        } else if (!old(is)) {
            return; // being made at this moment, perhaps
        }
        empty(dir);
    }

    /** What the path itself is, never what a link there leads to; null when it can't be told. */
    private static BasicFileAttributes attributes(Path path) {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean named(Path path, Pattern name) {
        return name.matcher(String.valueOf(path.getFileName())).matches();
    }

    private static boolean old(BasicFileAttributes is) {
        return is.lastModifiedTime().toInstant().isBefore(Instant.now().minus(UNCLAIMED));
    }

    /** Deletes the copies and the lock of a folder, and the folder if that leaves it empty. */
    private static void empty(Path dir) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
            for (Path file : files) {
                BasicFileAttributes is = attributes(file);
                if (is != null && is.isRegularFile()
                        && (named(file, COPY) || LOCK.equals(String.valueOf(file.getFileName())))) {
                    delete(file);
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            log.warn("Could not empty the temporary import folder {}: {}", dir, e.getMessage());
        }
        try {
            Files.deleteIfExists(dir);
        } catch (DirectoryNotEmptyException e) {
            log.debug("The temporary import folder {} holds other files, and stays", dir);
        } catch (IOException e) {
            log.warn("Could not delete the temporary import folder {}: {}", dir, e.getMessage());
        }
    }

    static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete the temporary import file {}: {}", file, e.getMessage());
        }
    }

    @Override
    public synchronized void close() {
        if (lock == null) {
            return;
        }
        try {
            lock.close();
        } catch (IOException e) {
            log.debug("Could not release the temporary import folder: {}", e.getMessage());
        }
        lock = null;
        empty(folder);
        folder = null;
    }
}

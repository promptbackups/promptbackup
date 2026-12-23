package com.kvn.promptstore.chatimport;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The temporary copies Import from VS Code reads session files from, in a folder of this running instance's own inside
 * the temporary folder, held by a lock while it runs. One started later deletes what a stopped one left (its lock is
 * free) and never the copies another running one is reading.
 */
final class TempCopies implements AutoCloseable {

    /** What the folders are called; versions up to 1.27.0 named each copy so, straight in the temporary folder. */
    static final String PREFIX = "promptbackup-copilot-";
    static final String LOCK = "in-use.lock";
    /** A leftover no lock speaks for (an earlier version's copy) waits this long: its owner may still be reading it. */
    static final Duration UNCLAIMED = Duration.ofHours(1);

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
                if (left.equals(folder)) {
                    continue;
                }
                if (Files.isDirectory(left)) {
                    removeUnused(left);
                } else if (old(left)) {
                    delete(left);
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            log.warn("Could not look for temporary import files left behind: {}", e.getMessage());
        }
    }

    private static void removeUnused(Path dir) {
        Path lockFile = dir.resolve(LOCK);
        if (Files.exists(lockFile)) {
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
                if (channel.tryLock() == null) {
                    return; // another running instance's
                }
            } catch (OverlappingFileLockException e) {
                return; // held in this process
            } catch (IOException e) {
                log.warn("Could not tell whether the temporary import folder {} is in use: {}", dir, e.getMessage());
                return;
            }
        } else if (!old(dir)) {
            return; // being made at this moment, perhaps
        }
        empty(dir);
    }

    private static boolean old(Path path) {
        try {
            return Files.getLastModifiedTime(path).toInstant().isBefore(Instant.now().minus(UNCLAIMED));
        } catch (IOException e) {
            return false;
        }
    }

    /** Deletes a folder of copies and what is in it. */
    private static void empty(Path dir) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
            files.forEach(TempCopies::delete);
        } catch (IOException | DirectoryIteratorException e) {
            log.warn("Could not empty the temporary import folder {}: {}", dir, e.getMessage());
        }
        delete(dir);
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

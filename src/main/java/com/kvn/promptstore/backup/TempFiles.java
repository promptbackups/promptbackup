package com.kvn.promptstore.backup;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.UUID;
import com.kvn.promptstore.web.InsufficientStorageException;

/**
 * Makes the temporary files a restore reads a backup through ({@link TempFile}), in the backups folder. A write that
 * fails there is told apart from a backup that can't be read: the drive being full is said in plain words, never as a
 * damaged backup ({@link #failed}).
 */
final class TempFiles {

    /** How what is written reaches a file: as it is (a test makes the drive "full" here). */
    @FunctionalInterface
    interface Through {
        OutputStream to(Path file, OutputStream channel);
    }

    static final Through AS_IT_IS = (file, channel) -> channel;

    /** A write to a temporary file of the backups folder that failed (the drive full, most likely). */
    static final class WriteFailed extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        WriteFailed(IOException cause) {
            super(cause.getMessage(), cause);
        }

        IOException io() {
            return (IOException) getCause();
        }
    }

    private final Path folder;
    private final Through through;

    TempFiles(Path folder, Through through) {
        this.folder = folder;
        this.through = through;
    }

    Path folder() {
        return folder;
    }

    /** A new file, {@code promptbackup-<kind>-<random>.tmp} (the names {@link BackupFiles#recover} deletes). */
    TempFile create(String kind) throws IOException {
        Files.createDirectories(folder);
        Path file = folder.resolve("promptbackup-" + kind + "-" + UUID.randomUUID() + ".tmp");
        FileChannel channel;
        try {
            channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                    StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE);
        } catch (IOException e) {
            throw failed(new WriteFailed(e));
        }
        return new TempFile(file, channel, through);
    }

    /**
     * What a failed write is answered with: the drive being full in plain words (nothing was restored: a restore is
     * all or nothing); anything else as the failure it was (logged, and answered as unexpected).
     */
    RuntimeException failed(WriteFailed e) {
        if (noSpace(e)) {
            return new InsufficientStorageException("The drive of the backups folder (" + folder + ") is full, so "
                    + "this backup couldn't be restored; nothing was changed. Free some space on it, then try again.");
        }
        return new UncheckedIOException(e.io());
    }

    /** The drive is full, as Windows ("There is not enough space on the disk") or Linux ("No space left") says it. */
    static boolean noSpace(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (t instanceof IOException && (message.contains("not enough space") || message.contains("no space left"))) {
                return true;
            }
        }
        return false;
    }
}

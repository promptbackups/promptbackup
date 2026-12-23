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
 * damaged backup ({@link #failed}). None of them takes the last {@link #RESERVE} of the drive: checked when one is made
 * and every {@link #CHECK_EVERY} written ({@link #keepingReserve}).
 */
final class TempFiles {

    /** What a restore or a backup leaves free on the drive of the backups folder: the database and Windows need it. */
    static final long RESERVE = 256L << 20;
    /** How often the free space is looked at while a file is written. */
    static final long CHECK_EVERY = 8L << 20;

    /** The free space on the drive of the backups folder. */
    @FunctionalInterface
    interface Free {
        long bytes() throws IOException;
    }

    /** What is written would leave less than {@link #RESERVE} on the drive: said as such, never as "full". */
    static final class AlmostFull extends IOException {
        @Serial
        private static final long serialVersionUID = 1L;

        AlmostFull() {
            super("less than " + (RESERVE >> 20) + " MB would be left on the drive");
        }
    }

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
    private final Free free;

    TempFiles(Path folder, Through through, Free free) {
        this.folder = folder;
        this.through = through;
        this.free = free;
    }

    /** An {@link AlmostFull} when less than {@link #RESERVE} is left on the drive of the backups folder. */
    void keepReserve() throws IOException {
        keepReserve(free, 0);
    }

    /** The same, when {@code more} bytes are still to be written. */
    void keepReserve(long more) throws IOException {
        keepReserve(free, more);
    }

    static void keepReserve(Free free, long more) throws IOException {
        if (free.bytes() - more < RESERVE) {
            throw new AlmostFull();
        }
    }

    /**
     * {@code out}, its drive looked at ({@code free}) every {@link #CHECK_EVERY} bytes, before the write that goes
     * past them: what fails the check is never written.
     */
    static OutputStream keepingReserve(OutputStream out, Free free) {
        return new java.io.FilterOutputStream(out) {
            private long sinceChecked;

            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (sinceChecked >= CHECK_EVERY) {
                    keepReserve(free, 0);
                    sinceChecked = 0;
                }
                out.write(b, off, len);
                sinceChecked += len;
            }
        };
    }

    /** {@code e} or one of its causes is an {@link AlmostFull}. */
    static boolean almostFull(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof AlmostFull) {
                return true;
            }
        }
        return false;
    }

    /** What a restore that would take the last {@link #RESERVE} of the drive is answered with. */
    InsufficientStorageException almostFull() {
        return new InsufficientStorageException("The drive of the backups folder (" + folder.toAbsolutePath()
                .normalize() + ") is almost full: this backup would leave less than " + (RESERVE >> 20) + " MB on "
                + "it, so it wasn't restored; nothing was changed. Free some space on it, then try again.");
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
            keepReserve();
            channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                    StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE);
        } catch (IOException e) {
            throw failed(new WriteFailed(e));
        }
        return new TempFile(file, channel, through, free);
    }

    /**
     * What a failed write is answered with: the drive being full in plain words (nothing was restored: a restore is
     * all or nothing); anything else as the failure it was (logged, and answered as unexpected).
     */
    RuntimeException failed(WriteFailed e) {
        if (almostFull(e)) {
            return almostFull();
        }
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

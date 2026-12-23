package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.web.InsufficientStorageException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The temporary copies an import reads a history download through, in the temporary folder. None is made, or goes on
 * growing, once it would leave less than {@link #RESERVE} on the drive: the import then says how much it needs, and
 * no copy stays behind.
 */
@Component
class ImportSpool {

    /** What a copy leaves free on its drive: Windows and, often on the same drive, the database need it. */
    static final long RESERVE = 256L << 20;
    /** How often the free space is looked at while a copy is written. */
    private static final long CHECK_EVERY = 8L << 20;
    private static final Logger log = LoggerFactory.getLogger(ImportSpool.class);

    /** The free space on the drive of a folder. */
    @FunctionalInterface
    interface Free {
        long bytes(Path folder) throws IOException;
    }

    static final Free DISK = folder -> Files.getFileStore(folder).getUsableSpace();

    /** Replaced by tests only. */
    volatile Free free = DISK;

    /** The copy would take the reserve, or the drive is full. */
    private static final class NoRoom extends IOException {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    /**
     * A new temporary file holding all of {@code in}; {@code expected}: how many bytes that is, -1 when not said.
     * With too little room, {@code in} is still read to its end (else the browser sees a broken connection instead of
     * the answer) and an {@link InsufficientStorageException} says how much is needed.
     */
    Path copy(InputStream in, long expected) {
        Path file = null;
        long written = 0;
        boolean kept = false;
        try {
            file = Files.createTempFile("promptbackup-chats-", ".tmp");
            Path folder = file.toAbsolutePath().getParent();
            try (OutputStream out = Files.newOutputStream(file)) {
                need(folder, Math.max(0, expected));
                byte[] buffer = new byte[1 << 16];
                long unchecked = 0;
                for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                    if (unchecked >= CHECK_EVERY) {
                        need(folder, 0);
                        unchecked = 0;
                    }
                    out.write(buffer, 0, n);
                    written += n;
                    unchecked += n;
                }
            }
            kept = true;
            return file;
        } catch (IOException e) {
            if (!(e instanceof NoRoom) && !noSpace(e)) {
                throw new UncheckedIOException(e);
            }
            delete(file); // before the rest is read: the space is free again at once
            throw full(file, Math.max(expected, written), expected >= 0, in);
        } finally {
            if (!kept) {
                delete(file);
            }
        }
    }

    private void need(Path folder, long more) throws IOException {
        if (free.bytes(folder) - more < RESERVE) {
            throw new NoRoom();
        }
    }

    private InsufficientStorageException full(Path file, long size, boolean known, InputStream in) {
        try {
            in.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            log.debug("The rest of the file couldn't be read: {}", e.getMessage());
        }
        Path folder = file == null ? Path.of(System.getProperty("java.io.tmpdir")) : file.toAbsolutePath().getParent();
        String now = "";
        try {
            now = ", and only " + ChatGptMedia.size(free.bytes(folder)) + " is free";
        } catch (IOException e) {
            log.debug("The free space of {} couldn't be read: {}", folder, e.getMessage());
        }
        return new InsufficientStorageException("There isn't enough free space to import this file: PromptBackup needs "
                + (known ? "" : "more than ") + ChatGptMedia.size(size + RESERVE) + " free on the drive of its "
                + "temporary folder (" + folder + "), for a copy of the file while it reads it and " + (RESERVE >> 20)
                + " MB to spare" + now + ". Nothing was imported. Free some space on that drive, then import again.");
    }

    /** The drive is full, as Windows ("There is not enough space on the disk") or Linux ("No space left") says it. */
    private static boolean noSpace(IOException e) {
        String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        return message.contains("not enough space") || message.contains("no space left");
    }

    void delete(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete the temporary import file {}: {}", file, e.getMessage());
        }
    }
}

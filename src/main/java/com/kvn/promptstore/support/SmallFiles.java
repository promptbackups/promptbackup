package com.kvn.promptstore.support;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;

/**
 * Small files the app keeps about itself beside its data (when it started, why the last backup failed). One is written
 * whole under a temporary name and then moved into place, so nobody ever reads half of one, and a link put in its place
 * is replaced, never written through. It is read only when it is a regular file of at most {@link #MAX_BYTES}, and
 * never through a link.
 */
public final class SmallFiles {

    /** The most a small file holds. */
    public static final int MAX_BYTES = 4096;

    private SmallFiles() {
    }

    /** The file's text; empty when there is none. Throws when the name holds something else (a folder, a big file). */
    public static Optional<String> read(Path file) throws IOException {
        BasicFileAttributes found;
        try {
            found = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
        if (!found.isRegularFile() || found.size() > MAX_BYTES) {
            throw new IOException(file + " isn't a file of at most " + MAX_BYTES + " bytes, so it is not read");
        }
        try (FileChannel in = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer text = ByteBuffer.allocate(MAX_BYTES + 1);
            while (text.hasRemaining() && in.read(text) >= 0) {
                // until the end, or one byte past the most it may hold
            }
            if (text.position() > MAX_BYTES) {
                throw new IOException(file + " grew past " + MAX_BYTES + " bytes, so it is not read");
            }
            return Optional.of(new String(text.array(), 0, text.position(), UTF_8));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
    }

    /** Puts the text in the file in one step: written to {@code <file>.tmp}, then moved over it. */
    public static void write(Path file, String text) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.deleteIfExists(temp); // one a stopped app left behind
        try {
            try (FileChannel out = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(UTF_8));
                while (bytes.hasRemaining()) {
                    out.write(bytes);
                }
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp); // only when the move didn't happen
        }
    }
}

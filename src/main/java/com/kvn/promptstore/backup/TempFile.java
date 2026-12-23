package com.kvn.promptstore.backup;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A temporary file in the backups folder that a restore reads a backup through: an upload, one picture, a copy from the
 * folder of the copies ({@link TempFiles#create}). It is one channel, made new (never a file that was there), written,
 * then read from its start as often as needed, and never opened again by its name, so nothing can be swapped in
 * meanwhile. It is deleted when closed, and also when PromptBackup stops (a start deletes any left:
 * {@link BackupFiles#recover}). A write that fails, or would leave the drive almost full ({@link TempFiles#RESERVE}),
 * is a {@link TempFiles.WriteFailed}.
 */
final class TempFile implements Closeable {

    private static final Logger log = LoggerFactory.getLogger(TempFile.class);

    private final Path path;
    private final FileChannel channel;
    private final OutputStream writer;

    TempFile(Path path, FileChannel channel, TempFiles.Through through, TempFiles.Free free) {
        this.path = path;
        this.channel = channel;
        this.writer = new Failing(through.to(path, TempFiles.keepingReserve(new ToChannel(), free)));
    }

    /** Writes at its end; closing it leaves the file open. A failed write is a {@link TempFiles.WriteFailed}. */
    OutputStream writer() {
        return writer;
    }

    /** Its bytes from the start; closing what it gives leaves the file open. */
    InputStream reader() {
        return from(channel);
    }

    long size() throws IOException {
        return channel.size();
    }

    /** Deletes it; a file that can't be closed is logged, never the outcome of what used it. */
    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException | RuntimeException e) {
            log.warn("{} can't be deleted now (PromptBackup deletes it when it starts again): {}", path, e.getMessage());
        }
    }

    /** A channel's bytes from its start, read by position; closing what it gives leaves the channel open. */
    static InputStream from(FileChannel channel) {
        return new InputStream() {
            private long at;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) {
                    return 0;
                }
                int n = channel.read(ByteBuffer.wrap(b, off, len), at);
                if (n > 0) {
                    at += n;
                }
                return n;
            }
        };
    }

    /** What is written, to the channel's end. */
    private final class ToChannel extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            ByteBuffer buffer = ByteBuffer.wrap(b, off, len);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        }
    }

    /** Says a failed write as such: never mistaken for a backup that can't be read. */
    private static final class Failing extends OutputStream {
        private final OutputStream out;

        Failing(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) {
            try {
                out.write(b);
            } catch (IOException e) {
                throw new TempFiles.WriteFailed(e);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) {
            try {
                out.write(b, off, len);
            } catch (IOException e) {
                throw new TempFiles.WriteFailed(e);
            }
        }

        @Override
        public void flush() {
            try {
                out.flush();
            } catch (IOException e) {
                throw new TempFiles.WriteFailed(e);
            }
        }

        @Override
        public void close() {
            try {
                out.close();
            } catch (IOException e) {
                throw new TempFiles.WriteFailed(e);
            }
        }
    }
}

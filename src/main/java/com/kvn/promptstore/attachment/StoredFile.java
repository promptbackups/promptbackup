package com.kvn.promptstore.attachment;

import java.io.IOException;
import java.io.InputStream;
import org.springframework.core.io.AbstractResource;

/**
 * A stored file as a response body: read from the database {@value #CHUNK} bytes at a time as it is sent, never whole,
 * so many large pictures and videos can be served at once in a small heap. Each read of it starts anew; skipping (as
 * a Range request does) reads nothing, so seeking in a video costs one chunk.
 */
final class StoredFile extends AbstractResource {

    /**
     * Bytes asked of the database at a time: 128 KB. The driver may hold them as hex text, twice as long, while it
     * reads them; both stay under half a G1 region of a 512 MB heap (1 MB), so neither is a "humongous" object that goes
     * straight to the old generation (1 MB chunks filled it while a backup was written).
     */
    static final int CHUNK = 1 << 17;

    /** Reads {@code length} bytes from {@code offset}; null when the file is no longer stored. */
    interface Chunks {
        byte[] read(long offset, int length) throws IOException;
    }

    private final Attachment attachment;
    private final Chunks chunks;

    StoredFile(Attachment attachment, Chunks chunks) {
        this.attachment = attachment;
        this.chunks = chunks;
    }

    Attachment attachment() {
        return attachment;
    }

    @Override
    public long contentLength() {
        return attachment.size();
    }

    @Override
    public String getFilename() {
        return attachment.filename();
    }

    @Override
    public String getDescription() {
        return "stored file " + attachment.id();
    }

    @Override
    public boolean exists() {
        return true;
    }

    @Override
    public InputStream getInputStream() {
        return stream(attachment.id(), attachment.size(), chunks);
    }

    /**
     * The {@code size} bytes of stored file {@code id}, read {@value #CHUNK} bytes at a time as they are read (a
     * backup reads every file this way: never one whole).
     */
    static InputStream stream(String id, long size, Chunks chunks) {
        return new InputStream() {

            private long position;
            private byte[] chunk;
            private long chunkStart;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) {
                    return 0;
                }
                if (position >= size) {
                    return -1;
                }
                if (chunk == null || position < chunkStart || position >= chunkStart + chunk.length) {
                    chunkStart = position;
                    chunk = chunks.read(position, (int) Math.min(CHUNK, size - position));
                    if (chunk == null || chunk.length == 0) {
                        chunk = null;
                        throw new IOException("The file " + id + " is no longer stored");
                    }
                }
                int at = (int) (position - chunkStart);
                int n = Math.min(len, chunk.length - at);
                System.arraycopy(chunk, at, b, off, n);
                position += n;
                return n;
            }

            @Override
            public long skip(long n) {
                long skipped = Math.max(0, Math.min(n, size - position));
                position += skipped;
                return skipped;
            }

            @Override
            public int available() {
                return chunk == null ? 0 : (int) Math.max(0, chunkStart + chunk.length - position);
            }

            @Override
            public void close() {
                chunk = null;
            }
        };
    }
}

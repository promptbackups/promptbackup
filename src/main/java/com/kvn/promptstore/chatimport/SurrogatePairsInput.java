package com.kvn.promptstore.chatimport;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads UTF-8 in which a character beyond U+FFFF may be written as its two UTF-16 halves, three bytes each (CESU-8:
 * {@code ED A0-AF xx ED B0-BF xx}), as UTF-8 should write it: one character of four bytes. Some ChatGPT downloads write
 * emoji that way, and the JSON reader refuses the whole file for it. A half without its other half becomes U+FFFD (a
 * text can't hold it); every other byte passes unchanged, so the text stays what the person wrote.
 *
 * <p>It reads {@value #CHUNK} bytes at a time and hands a chunk on as it is unless it holds an {@code ED} byte; the two
 * halves become one character in place (six bytes become four, a lone half three), and the start of one cut at the
 * end of a chunk (at most five bytes) waits for the next.
 */
final class SurrogatePairsInput extends FilterInputStream {

    static final int CHUNK = 64 * 1024;
    private static final int ED = 0xED;
    private static final byte[] REPLACEMENT = {(byte) 0xEF, (byte) 0xBF, (byte) 0xBD};
    /** The bytes each of the first five of a pair (or a half) can be. */
    private static final int[] LOWEST = {ED, 0xA0, 0x80, ED, 0xB0};
    private static final int[] HIGHEST = {ED, 0xBF, 0xBF, ED, 0xBF};

    private final byte[] buf = new byte[CHUNK];
    /** What is ready to be read: {@code buf[pos..end)}. */
    private int pos;
    private int end;
    /** The start of a pair cut at the end of the last chunk, at most five bytes. */
    private final byte[] carry = new byte[5];
    private int carried;
    private boolean ended;

    SurrogatePairsInput(InputStream in) {
        super(in);
    }

    @Override
    public int read() throws IOException {
        if (pos >= end && !fill()) {
            return -1;
        }
        return buf[pos++] & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (off < 0 || len < 0 || len > b.length - off) {
            throw new IndexOutOfBoundsException();
        }
        if (len == 0) {
            return 0;
        }
        if (pos >= end && !fill()) {
            return -1;
        }
        int n = Math.min(len, end - pos);
        System.arraycopy(buf, pos, b, off, n);
        pos += n;
        return n;
    }

    @Override
    public long skip(long n) throws IOException {
        long left = n;
        while (left > 0) {
            if (pos >= end && !fill()) {
                break;
            }
            int step = (int) Math.min(left, end - pos);
            pos += step;
            left -= step;
        }
        return n - left;
    }

    @Override
    public int available() {
        return end - pos;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public synchronized void mark(int readlimit) {
        // not supported
    }

    @Override
    public synchronized void reset() throws IOException {
        throw new IOException("mark/reset not supported");
    }

    /** Reads the next chunk and mends it; false at the end. One read of the stream below unless only a cut pair came. */
    private boolean fill() throws IOException {
        while (true) {
            int n = carried;
            System.arraycopy(carry, 0, buf, 0, n);
            carried = 0;
            if (!ended) {
                int read = in.read(buf, n, buf.length - n);
                if (read < 0) {
                    ended = true;
                } else {
                    n += read;
                }
            }
            pos = 0;
            end = mend(n);
            if (end > 0) {
                return true;
            }
            if (ended && carried == 0) {
                return false;
            }
        }
    }

    /**
     * Mends {@code buf[0..n)} in place and returns how many bytes it holds now; the start of a pair cut at the end
     * goes to {@link #carry} (unless the stream has ended: then it is what it is).
     */
    private int mend(int n) {
        int w = 0;
        int i = 0;
        while (i < n) {
            int clean = i;
            while (clean < n && (buf[clean] & 0xFF) != ED) {
                clean++;
            }
            if (clean > i) {
                if (w != i) {
                    System.arraycopy(buf, i, buf, w, clean - i);
                }
                w += clean - i;
                i = clean;
            }
            if (i >= n) {
                break;
            }
            int left = n - i; // buf[i] is ED
            if (left < 3 && !ended && consistent(i, left)) {
                return cut(w, i, n);
            }
            int second = left > 1 ? buf[i + 1] & 0xFF : -1;
            boolean high = second >= 0xA0 && second <= 0xAF;
            boolean low = second >= 0xB0 && second <= 0xBF;
            if (!(high || low) || left < 3 || !continuation(buf[i + 2] & 0xFF)) {
                buf[w++] = buf[i++]; // ED of another character, or cut short: the JSON reader says what is wrong
                continue;
            }
            int third = buf[i + 2] & 0xFF;
            if (high) {
                if (left < 6 && !ended && consistent(i, left)) {
                    return cut(w, i, n);
                }
                if (left >= 6 && (buf[i + 3] & 0xFF) == ED && (buf[i + 4] & 0xFF) >= 0xB0
                        && (buf[i + 4] & 0xFF) <= 0xBF && continuation(buf[i + 5] & 0xFF)) {
                    int hi = 0xD000 | (second & 0x3F) << 6 | third & 0x3F;
                    int lo = 0xD000 | (buf[i + 4] & 0x3F) << 6 | buf[i + 5] & 0x3F;
                    int cp = 0x10000 + (hi - 0xD800 << 10) + (lo - 0xDC00);
                    buf[w++] = (byte) (0xF0 | cp >> 18);
                    buf[w++] = (byte) (0x80 | cp >> 12 & 0x3F);
                    buf[w++] = (byte) (0x80 | cp >> 6 & 0x3F);
                    buf[w++] = (byte) (0x80 | cp & 0x3F);
                    i += 6;
                    continue;
                }
            }
            System.arraycopy(REPLACEMENT, 0, buf, w, REPLACEMENT.length); // a half without its other half
            w += REPLACEMENT.length;
            i += 3;
        }
        return w;
    }

    /** Whether the {@code left} bytes from {@code buf[i]} (an ED) can still be the start of a pair. */
    private boolean consistent(int i, int left) {
        for (int k = 1; k < left; k++) {
            int b = buf[i + k] & 0xFF;
            if (b < LOWEST[k] || b > HIGHEST[k]) {
                return false;
            }
        }
        return true;
    }

    /** Keeps {@code buf[i..n)} for the next chunk; the mended bytes before it are {@code w}. */
    private int cut(int w, int i, int n) {
        carried = n - i;
        System.arraycopy(buf, i, carry, 0, carried);
        return w;
    }

    private static boolean continuation(int b) {
        return b >= 0x80 && b <= 0xBF;
    }
}

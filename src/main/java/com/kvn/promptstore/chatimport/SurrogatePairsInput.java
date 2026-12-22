package com.kvn.promptstore.chatimport;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;

/**
 * Reads UTF-8 in which a character beyond U+FFFF may be written as its two UTF-16 halves, three bytes each (CESU-8:
 * {@code ED A0-AF xx ED B0-BF xx}), as UTF-8 should write it: one character of four bytes. Some ChatGPT downloads write
 * emoji that way, and the JSON reader refuses the whole file for it. A half without its other half becomes U+FFFD (a
 * text can't hold it); every other byte passes unchanged, so the text stays what the person wrote.
 */
final class SurrogatePairsInput extends FilterInputStream {

    private static final byte[] REPLACEMENT = {(byte) 0xEF, (byte) 0xBF, (byte) 0xBD};

    private final PushbackInputStream source;
    private final byte[] out = new byte[4];
    private int outPos;
    private int outLen;

    SurrogatePairsInput(InputStream in) {
        this(new PushbackInputStream(new BufferedInputStream(in, 64 * 1024), 6));
    }

    private SurrogatePairsInput(PushbackInputStream source) {
        super(source);
        this.source = source;
    }

    @Override
    public int read() throws IOException {
        if (outPos < outLen) {
            return out[outPos++] & 0xFF;
        }
        int b = source.read();
        if (b != 0xED) {
            return b;
        }
        int second = source.read();
        boolean high = second >= 0xA0 && second <= 0xAF;
        boolean low = second >= 0xB0 && second <= 0xBF;
        if (!high && !low) {
            unread(second);
            return b;
        }
        int third = source.read();
        if (!continuation(third)) {
            unread(third);
            unread(second);
            return b; // cut short: the JSON reader says what is wrong
        }
        if (high) {
            int[] next = {source.read(), source.read(), source.read()};
            if (next[0] == 0xED && next[1] >= 0xB0 && next[1] <= 0xBF && continuation(next[2])) {
                int hi = 0xD000 | (second & 0x3F) << 6 | third & 0x3F;
                int lo = 0xD000 | (next[1] & 0x3F) << 6 | next[2] & 0x3F;
                int cp = 0x10000 + (hi - 0xD800 << 10) + (lo - 0xDC00);
                out[0] = (byte) (0xF0 | cp >> 18);
                out[1] = (byte) (0x80 | cp >> 12 & 0x3F);
                out[2] = (byte) (0x80 | cp >> 6 & 0x3F);
                out[3] = (byte) (0x80 | cp & 0x3F);
                outPos = 1;
                outLen = 4;
                return out[0] & 0xFF;
            }
            for (int i = next.length - 1; i >= 0; i--) {
                unread(next[i]);
            }
        }
        System.arraycopy(REPLACEMENT, 0, out, 0, REPLACEMENT.length);
        outPos = 1;
        outLen = REPLACEMENT.length;
        return out[0] & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) {
            return 0;
        }
        int n = 0;
        while (n < len) {
            int c = read();
            if (c < 0) {
                break;
            }
            b[off + n++] = (byte) c;
            if (outPos >= outLen && source.available() == 0) {
                break; // never wait for more than is there
            }
        }
        return n == 0 ? -1 : n;
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = 0;
        while (skipped < n && read() >= 0) {
            skipped++;
        }
        return skipped;
    }

    @Override
    public int available() throws IOException {
        return outLen - outPos + source.available();
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    private void unread(int b) throws IOException {
        if (b >= 0) {
            source.unread(b);
        }
    }

    private static boolean continuation(int b) {
        return b >= 0x80 && b <= 0xBF;
    }
}

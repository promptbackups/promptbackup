package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SurrogatePairsInputTest {

    private static byte[] bytes(int... values) {
        byte[] b = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            b[i] = (byte) values[i];
        }
        return b;
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    private static byte[] read(byte[] in, boolean byByte) throws IOException {
        try (InputStream s = new SurrogatePairsInput(new ByteArrayInputStream(in))) {
            if (!byByte) {
                return s.readAllBytes();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int c; (c = s.read()) >= 0; ) {
                out.write(c);
            }
            return out.toByteArray();
        }
    }

    private static final byte[] LAUGH_CESU = bytes(0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x82); // U+1F602 as two halves
    private static final byte[] LAUGH = bytes(0xF0, 0x9F, 0x98, 0x82);
    private static final byte[] ROFL_CESU = bytes(0xED, 0xA0, 0xBE, 0xED, 0xB4, 0xA3); // U+1F923
    private static final byte[] ROFL = bytes(0xF0, 0x9F, 0xA4, 0xA3);
    private static final byte[] REPLACEMENT = bytes(0xEF, 0xBF, 0xBD);

    @Test
    void joinsTheTwoHalvesOfACharacterIntoOne() throws IOException {
        byte[] in = cat("\"Funny ".getBytes(StandardCharsets.UTF_8), LAUGH_CESU, ROFL_CESU, "\"".getBytes());
        byte[] out = cat("\"Funny ".getBytes(StandardCharsets.UTF_8), LAUGH, ROFL, "\"".getBytes());
        assertThat(read(in, false)).isEqualTo(out);
        assertThat(read(in, true)).isEqualTo(out);
        assertThat(new String(out, StandardCharsets.UTF_8)).isEqualTo("\"Funny \uD83D\uDE02\uD83E\uDD23\"");
    }

    @Test
    void everythingElsePassesUnchanged() throws IOException {
        byte[] text = "plain, caf\u00e9, \ud55c (U+D55C), \uD83D\uDE02 as it should be".getBytes(StandardCharsets.UTF_8);
        assertThat(read(text, false)).isEqualTo(text);
        byte[] hangulEnd = bytes(0xED, 0x9F, 0xBF); // U+D7FF: ED then a byte below A0 is a character of its own
        assertThat(read(hangulEnd, false)).isEqualTo(hangulEnd);
        assertThat(read(new byte[0], false)).isEmpty();
    }

    @Test
    void aHalfWithoutTheOtherBecomesTheReplacementCharacter() throws IOException {
        assertThat(read(cat(bytes(0xED, 0xA0, 0xBD), "x".getBytes()), false)).isEqualTo(cat(REPLACEMENT, "x".getBytes()));
        assertThat(read(bytes(0xED, 0xB8, 0x82, 'y'), false)).isEqualTo(cat(REPLACEMENT, "y".getBytes()));
        assertThat(read(bytes(0xED, 0xA0, 0xBD, 0xED, 0x9F, 0xBF), true)) // a high half, then U+D7FF
                .isEqualTo(cat(REPLACEMENT, bytes(0xED, 0x9F, 0xBF)));
        assertThat(read(bytes(0xED, 0xA0), false)).isEqualTo(bytes(0xED, 0xA0)); // cut short: left for the reader
        assertThat(read(bytes(0xED), false)).isEqualTo(bytes(0xED));
    }

    @Test
    void anyTextReadInAnyPiecesGivesWhatReadingItByteByByteGives() throws IOException {
        Random random = new Random(15);
        int[] likely = {0xED, 0xED, 0xED, 0xA0, 0xAF, 0xB0, 0xBF, 0xBD, 0x80, 0x9F, 0xC0, 'a', '"', 0x00, 0xF0};
        for (int run = 0; run < 2_300; run++) {
            byte[] in = new byte[random.nextInt(0, run < 2_000 ? 40 : 150_000)];
            for (int i = 0; i < in.length; i++) {
                in[i] = (byte) (random.nextInt(3) == 0 ? random.nextInt(256) : likely[random.nextInt(likely.length)]);
            }
            if (random.nextBoolean() && in.length > 12) { // a whole pair or two somewhere
                System.arraycopy(LAUGH_CESU, 0, in, random.nextInt(in.length - 12), 6);
                System.arraycopy(ROFL_CESU, 0, in, random.nextInt(in.length - 6), 6);
            }
            byte[] expected = reference(in);
            int most = 1 + random.nextInt(run % 3 == 0 ? 8 : 70_000);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream s = new SurrogatePairsInput(new Trickle(in, random, most))) {
                byte[] b = new byte[1 + random.nextInt(9_000)];
                for (int n; ; ) {
                    if (random.nextInt(10) == 0) {
                        int c = s.read();
                        if (c < 0) {
                            break;
                        }
                        out.write(c);
                        continue;
                    }
                    int off = random.nextInt(b.length);
                    n = s.read(b, off, random.nextInt(b.length - off + 1));
                    if (n < 0) {
                        break;
                    }
                    out.write(b, off, n);
                }
            }
            byte[] got = out.toByteArray();
            assertThat(got).as("run %d, %d bytes, pieces of at most %d", run, in.length, most).isEqualTo(expected);
            assertThat(ascii(got)).as("run %d: ASCII is never changed", run).isEqualTo(ascii(in));
        }
    }

    @Test
    void fiftyMegabytesAreReadInAFewSeconds() throws IOException {
        byte[] page = cat("{\"text\": \"".getBytes(StandardCharsets.UTF_8),
                "A line of words, caf\u00e9 and \ud55c. ".repeat(40).getBytes(StandardCharsets.UTF_8), LAUGH_CESU,
                "\"},\n".getBytes(StandardCharsets.UTF_8));
        long total = 50L << 20;
        InputStream fifty = new InputStream() {
            long left = total;

            @Override
            public int read() {
                throw new UnsupportedOperationException("read in bulk");
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (left <= 0) {
                    return -1;
                }
                int n = 0;
                while (n < len && left > 0) {
                    int at = (int) ((total - left) % page.length);
                    int step = (int) Math.min(Math.min(len - n, page.length - at), left);
                    System.arraycopy(page, at, b, off + n, step);
                    n += step;
                    left -= step;
                }
                return n;
            }
        };
        long start = System.nanoTime();
        long read = 0;
        try (InputStream s = new SurrogatePairsInput(fifty)) {
            byte[] b = new byte[8_192];
            for (int n; (n = s.read(b)) >= 0; ) {
                read += n;
            }
        }
        assertThat(read).isLessThan(total).isGreaterThan(total - total / 100); // each pair is two bytes shorter
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    /** What the reader gives, worked out byte by byte over the whole text. */
    private static byte[] reference(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < in.length; ) {
            int second = at(in, i + 1);
            boolean high = second >= 0xA0 && second <= 0xAF;
            boolean low = second >= 0xB0 && second <= 0xBF;
            if (at(in, i) != 0xED || !(high || low) || !continuation(at(in, i + 2))) {
                out.write(in[i++]);
                continue;
            }
            if (high && at(in, i + 3) == 0xED && at(in, i + 4) >= 0xB0 && at(in, i + 4) <= 0xBF
                    && continuation(at(in, i + 5))) {
                int hi = 0xD000 | (second & 0x3F) << 6 | at(in, i + 2) & 0x3F;
                int lo = 0xD000 | (at(in, i + 4) & 0x3F) << 6 | at(in, i + 5) & 0x3F;
                out.writeBytes(new String(new char[] {(char) hi, (char) lo}).getBytes(StandardCharsets.UTF_8));
                i += 6;
                continue;
            }
            out.writeBytes(REPLACEMENT);
            i += 3;
        }
        return out.toByteArray();
    }

    private static int at(byte[] in, int i) {
        return i < in.length ? in[i] & 0xFF : -1;
    }

    private static boolean continuation(int b) {
        return b >= 0x80 && b <= 0xBF;
    }

    private static byte[] ascii(byte[] bytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte b : bytes) {
            if (b >= 0) {
                out.write(b);
            }
        }
        return out.toByteArray();
    }

    /** Gives the bytes in pieces of a random size, at most {@code most}, as a network or a .zip may. */
    private static final class Trickle extends ByteArrayInputStream {

        private final Random random;
        private final int most;

        Trickle(byte[] bytes, Random random, int most) {
            super(bytes);
            this.random = random;
            this.most = most;
        }

        @Override
        public synchronized int read(byte[] b, int off, int len) {
            return super.read(b, off, len == 0 ? 0 : 1 + random.nextInt(Math.min(len, most)));
        }
    }
}

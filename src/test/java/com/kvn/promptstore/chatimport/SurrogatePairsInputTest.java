package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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
}

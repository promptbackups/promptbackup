package com.kvn.promptstore.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.springframework.util.StreamUtils;

class StoredFileTest {

    private final List<long[]> asked = new ArrayList<>();

    private StoredFile file(byte[] data) {
        Attachment a = Attachment.of("ab".repeat(32), "video/mp4", "clip.mp4", data.length, null, Instant.EPOCH);
        return new StoredFile(a, (offset, length) -> {
            asked.add(new long[] {offset, length});
            return offset >= data.length ? null : Arrays.copyOfRange(data, (int) offset,
                    (int) Math.min(data.length, offset + length));
        });
    }

    @Test
    void aChunkIsSmallerThanWhatTheHeapTreatsAsHuge() {
        // code review minor 5: in a 512 MB heap G1's regions are 1 MB, and an object of half of one or more is
        // "humongous": it goes straight to the old generation, which 1 MB chunks filled until it ran out
        // (an evacuation failure while a backup was written). The driver may hold a chunk as hex text, twice as long.
        long halfARegion = 512 * 1024;
        assertThat(2L * StoredFile.CHUNK + 2).isLessThan(halfARegion);
    }

    @Test
    void aFileIsReadAChunkAtATimeNeverWhole() throws IOException {
        byte[] data = new byte[3 * StoredFile.CHUNK + 123];
        new Random(2).nextBytes(data);
        StoredFile file = file(data);

        assertThat(file.contentLength()).isEqualTo(data.length);
        try (InputStream in = file.getInputStream()) {
            assertThat(in.readAllBytes()).isEqualTo(data);
        }
        assertThat(asked).hasSize(4).allSatisfy(range -> assertThat(range[1]).isLessThanOrEqualTo(StoredFile.CHUNK));
        assertThat(asked.getLast()).containsExactly(3L * StoredFile.CHUNK, 123);
    }

    @Test
    void aRangeSkipsToItsStartWithoutReadingWhatComesBefore() throws IOException {
        byte[] data = new byte[5 * StoredFile.CHUNK];
        new Random(3).nextBytes(data);
        StoredFile file = file(data);

        long start = 3L * StoredFile.CHUNK + 10;
        try (InputStream in = file.getInputStream()) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            StreamUtils.copyRange(in, out, start, start + 99); // as Spring writes a Range
            assertThat(out.toByteArray()).isEqualTo(Arrays.copyOfRange(data, (int) start, (int) start + 100));
        }
        assertThat(asked).hasSize(1);
        assertThat(asked.getFirst()[0]).isEqualTo(start);
        try (InputStream in = file.getInputStream()) {
            assertThat(in.skip(Long.MAX_VALUE)).isEqualTo(data.length);
            assertThat(in.read()).isEqualTo(-1);
        }
    }

    @Test
    void aFileDeletedWhileItIsSentEndsTheResponseWithAnError() throws IOException {
        StoredFile file = new StoredFile(Attachment.of("cd".repeat(32), "image/png", "p.png", 10, null, Instant.EPOCH),
                (offset, length) -> null);
        try (InputStream in = file.getInputStream()) {
            assertThatThrownBy(in::read).isInstanceOf(IOException.class).hasMessageContaining("no longer stored");
        }
    }
}

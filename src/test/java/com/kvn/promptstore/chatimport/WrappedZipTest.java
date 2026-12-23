package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.web.BadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * The wrapped .zip without ZIP64 ({@link WrappedZip}), made small: its positions wrap past 4,096 bytes here rather
 * than 4 GiB ({@link ChatGptLargeDownloadTest} builds the real size).
 */
@Timeout(30)
class WrappedZipTest {

    private static final long WRAP = 4096;
    private static final String CHATS = "[{\"id\":\"%s\",\"mapping\":{}}]";

    @TempDir
    Path dir;

    @Test
    void everyEntryIsReadByteForByteWhereverItsPositionWrapped() throws IOException {
        byte[] picture = random(9_000);
        Path file = dir.resolve("wrapped.zip");
        try (WrappedZip zip = new WrappedZip(file, WRAP)) {
            zip.deflated("conversations.json", CHATS.formatted("a").getBytes());
            zip.stored("file_one.dat", picture).hole("file_hole.dat", 10_000).deflated("file_two.dat", picture);
            zip.deflated("conversations-001.json", CHATS.formatted("b").getBytes());
        }

        try (ZipArchive zip = ZipArchive.of(file, WRAP)) {
            assertThat(zip).isInstanceOf(WrappedZipArchive.class);
            for (ZipEntry entry : java.util.Collections.list(zip.entries())) {
                try (InputStream in = zip.open(entry)) {
                    byte[] bytes = in.readAllBytes();
                    if (entry.getName().startsWith("file_one") || entry.getName().startsWith("file_two")) {
                        assertThat(bytes).isEqualTo(picture);
                    }
                }
            }
        }
        assertThat(read(file)).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void anOrdinaryZipIsStillReadAsBefore() throws IOException {
        Path file = dir.resolve("plain.zip");
        Files.write(file, ChatGptPicturesApiTest.zip(java.util.Map.of("conversations.json", "[]".getBytes())));

        try (ZipArchive zip = ZipArchive.of(file, WrappedZip.FOUR_GIB)) {
            assertThat(zip).isNotInstanceOf(WrappedZipArchive.class);
        }
    }

    @Test
    void positionsOutsideTheFileOrOntoEachOtherAreRefused() throws IOException {
        Path file = dir.resolve("crafted.zip");
        try (WrappedZip zip = new WrappedZip(file, WRAP)) {
            zip.hole("file_hole.dat", 5_000).stored("conversations.json", "[]".getBytes())
                    .stored("file_x.dat", new byte[10]);
        }
        byte[] good = Files.readAllBytes(file);
        int end = good.length - 22;
        ByteBuffer bytes = ByteBuffer.wrap(good.clone()).order(ByteOrder.LITTLE_ENDIAN);
        int index = end - bytes.getInt(end + 12);

        // the first record's position past the end of the file
        ByteBuffer outside = ByteBuffer.wrap(good.clone()).order(ByteOrder.LITTLE_ENDIAN);
        outside.putInt(index + 42, Integer.MAX_VALUE);
        refused(outside.array());

        // the first record's data runs over the entries after it
        ByteBuffer over = ByteBuffer.wrap(good.clone()).order(ByteOrder.LITTLE_ENDIAN);
        over.putInt(index + 20, 5_100);
        refused(over.array());

        // two records pointing at one entry
        ByteBuffer twice = ByteBuffer.allocate(good.length + 46 + "file_hole.dat".length())
                .order(ByteOrder.LITTLE_ENDIAN);
        int record = 46 + "file_hole.dat".length();
        twice.put(good, 0, index).put(good, index, record).put(good, index, good.length - index);
        twice.putInt(twice.capacity() - 22 + 12, bytes.getInt(end + 12) + record);
        refused(twice.array());
    }

    @Test
    void bytesThatAreNotWhatTheIndexSaysNeverPassForTheFile() throws IOException {
        Path file = dir.resolve("changed.zip");
        try (WrappedZip zip = new WrappedZip(file, WRAP)) {
            zip.hole("file_hole.dat", 5_000).stored("file_x.dat", new byte[100]);
        }
        byte[] changed = Files.readAllBytes(file);
        changed[30 + "file_hole.dat".length() + 7] = 1;
        Files.write(file, changed);

        try (ZipArchive zip = ZipArchive.of(file, WRAP)) {
            assertThatThrownBy(() -> zip.open(zip.entries().nextElement()).readAllBytes())
                    .isInstanceOf(ZipException.class);
        }
    }

    private void refused(byte[] crafted) throws IOException {
        Path file = Files.write(dir.resolve("bad.zip"), crafted);
        assertThatThrownBy(() -> read(file)).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("can't read it");
    }

    private List<String> read(Path file) {
        ChatExportReader reader = new ChatExportReader(JsonMapper.builder().build());
        reader.wrap = WRAP;
        reader.largeFrom = WRAP;
        List<String> ids = new ArrayList<>();
        reader.read(file, (service, conversation) -> ids.add(conversation.path("id").asString()));
        return ids;
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        new Random(length).nextBytes(bytes);
        return bytes;
    }
}

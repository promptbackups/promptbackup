package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.attachment.AttachmentService;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * One import of a ChatGPT download keeps no more than its limits (here 3 MiB and 3 files of pictures and voice clips),
 * and no file that unpacks to far more than its packed size, whatever its size says; each is said plainly.
 */
@TestPropertySource(properties = {"promptstore.import.max-media-bytes=3145728", "promptstore.import.max-media-files=3"})
class ChatGptImportLimitsApiTest extends ApiTestSupport {

    private static final int MIB = 1 << 20;

    @Test
    void aFileThatUnpacksToFarMoreThanItsPackedSizeIsNotKeptWhateverItsSizeSays() throws IOException {
        byte[] zeros = Arrays.copyOf(ChatGptPicturesApiTest.PNG, 2 * MIB); // a PNG start, then 2 MiB of nothing
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", ChatGptPicturesApiTest.utf8(conversation("Packed", "file_zeros",
                "file_liar", "file_ok")));
        entries.put("file_zeros.dat", zeros);
        entries.put("file_liar.dat", zeros.clone());
        entries.put("file_ok.dat", ChatGptPicturesApiTest.PNG);
        byte[] download = sayingSize(ChatGptPicturesApiTest.zip(entries), "file_liar.dat", 16);

        MvcTestResult result = importChats(download);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.tooPacked")).isEqualTo(2);
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(1);
        assertThat(ApiTestSupport.<String>list(result, "$.problems")).contains("Chat \"Packed\": a picture unpacks to far "
                + "more than pictures and sounds usually do, so it wasn't kept");
        assertThat(jdbc.sql("select sha256 from attachment").query(String.class).list())
                .containsExactly(AttachmentService.sha256(ChatGptPicturesApiTest.PNG));
    }

    @Test
    void anImportKeepsNoMoreBytesOfPicturesThanItsLimit() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", ChatGptPicturesApiTest.utf8(conversation("Big", "file_r1", "file_r2",
                "file_r3")));
        entries.put("file_r1.dat", picture(1, 1_200_000));
        entries.put("file_r2.dat", picture(2, 1_200_000));
        entries.put("file_r3.dat", picture(3, 1_200_000)); // 3.6 MB in all: past 3 MiB

        MvcTestResult result = importChats(ChatGptPicturesApiTest.zip(entries));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(2);
        assertThat(readLong(result, "$.pictures.overLimit")).isEqualTo(1);
        assertThat(ApiTestSupport.<String>list(result, "$.problems")).containsExactly("Pictures and voice clips stopped at 3 MB, "
                + "the most one import keeps, so the rest weren't kept. This limit can be raised with the setting "
                + "PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES.");
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void anImportKeepsNoMoreFilesThanItsLimitAndSaysSoOnce() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", ChatGptPicturesApiTest.utf8(conversation("Many", "file_p1", "file_p2",
                "file_p3", "file_p4", "file_p5")));
        for (int i = 1; i <= 5; i++) {
            entries.put("file_p" + i + ".dat", picture(i, 32));
        }

        MvcTestResult result = importChats(ChatGptPicturesApiTest.zip(entries));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(3);
        assertThat(readLong(result, "$.pictures.overLimit")).isEqualTo(2);
        assertThat(ApiTestSupport.<String>list(result, "$.problems")).containsExactly("Pictures and voice clips stopped at 3 "
                + "files, the most one import keeps, so the rest weren't kept. This limit can be raised with the setting "
                + "PROMPTSTORE_IMPORT_MAX_MEDIA_FILES.");
        assertThat(jdbc.sql("select prompt from prompt_entry").query(String.class).single())
                .contains("[image not imported]");
    }

    /**
     * The packed sizes the download's files claim are added up once a file: a file two pointers find (an older
     * download's file-<id>-<name>, by its id and by its whole name) is no reason to doubt the download.
     */
    @Test
    void aFileFoundByTwoPointersCountsItsPackedSizeOnce() throws IOException {
        String id = "file-K1aB2C3dE4fG5hI6jK7lM8";
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", ChatGptPicturesApiTest.utf8(conversation("Twice", id, id + "-kite.png")));
        entries.put(id + "-kite.png", picture(7, 64 * 1024)); // more than half of the whole download, packed
        byte[] download = ChatGptPicturesApiTest.zip(entries);
        assertThat(download.length).isLessThan(2 * 64 * 1024);

        MvcTestResult result = importChats(download);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.tooPacked")).isZero();
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theLimitOfAnImportIsAboutTwiceTheSizeOfTheFileChosen() {
        assertThat(ChatGptMedia.Limits.forUpload(10L * MIB, 1L << 34, 7))
                .isEqualTo(new ChatGptMedia.Limits(20L * MIB + ChatGptMedia.Limits.SLACK, 7, 10L * MIB, false));
        assertThat(ChatGptMedia.Limits.forUpload(10L * MIB, 3L * MIB, 7).bySetting()).isTrue();
        assertThat(ChatGptMedia.Limits.forUpload(20L << 30, 1L << 34, 7).bytes()).isEqualTo(1L << 34);
        assertThat(ChatGptMedia.Limits.forUpload(Long.MAX_VALUE, 1L << 34, 7).bytes()).isEqualTo(1L << 34);
    }

    private MvcTestResult importChats(byte[] download) {
        return mvc.post().uri("/api/import/chats").contentType(MediaType.parseMediaType("application/zip"))
                .content(download).exchange();
    }

    /** A PNG of random bytes: they hardly pack, like a real picture's. */
    private static byte[] picture(int seed, int size) {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        System.arraycopy(ChatGptPicturesApiTest.PNG, 0, bytes, 0, 8);
        return bytes;
    }

    /** One chat whose question shows these pictures. */
    private static String conversation(String title, String... ids) {
        StringBuilder parts = new StringBuilder();
        for (String id : ids) {
            parts.append("{\"content_type\": \"image_asset_pointer\", \"asset_pointer\": \"sediment://").append(id)
                    .append("\"}, ");
        }
        return """
                [{"id": "c-%s", "title": "%s", "current_node": "a", "mapping": {
                  "root": {"id": "root", "parent": null, "message": null},
                  "q": {"id": "q", "parent": "root", "message": {"id": "q", "author": {"role": "user"},
                        "create_time": 1767225600.5, "content": {"content_type": "multimodal_text", "parts": [
                          %s"Look"]}}},
                  "a": {"id": "a", "parent": "q", "message": {"id": "a", "author": {"role": "assistant"},
                        "create_time": 1767225610.5, "content": {"content_type": "text", "parts": ["Ok."]}}}}}]"""
                .formatted(title, title, parts);
    }

    /** The .zip with the size its list of files gives {@code name} changed to {@code size}, as a crafted one would. */
    static byte[] sayingSize(byte[] zip, String name, int size) {
        return saying(zip, name, 24, size);
    }

    /** The .zip with the packed size its list at the end gives {@code name} changed to {@code size}. */
    static byte[] sayingPacked(byte[] zip, String name, int size) {
        return saying(zip, name, 20, size);
    }

    private static byte[] saying(byte[] zip, String name, int offset, int size) {
        byte[] out = zip.clone();
        ByteBuffer buffer = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        byte[] wanted = name.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i + 46 <= out.length; i++) {
            if (buffer.getInt(i) == 0x02014b50) { // a file header of the list at the end
                int length = Short.toUnsignedInt(buffer.getShort(i + 28));
                if (Arrays.equals(out, i + 46, i + 46 + length, wanted, 0, wanted.length)) {
                    buffer.putInt(i + offset, size);
                    return out;
                }
            }
        }
        throw new IllegalArgumentException(name + " isn't in the .zip");
    }
}

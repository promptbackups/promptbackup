package com.kvn.promptstore.chatimport;

import static com.kvn.promptstore.chatimport.ChatGptPicturesApiTest.utf8;
import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.attachment.AttachmentService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Made-up downloads over 4 GB, built as the test runs and deleted after it. They need about 9 GB of free disk and are
 * slow, so they run only when asked for, before a release, with memory capped far below their size:
 * {@code JAVA_TOOL_OPTIONS=-Xmx384m mvn test -Dtest=ChatGptLargeDownloadTest -Dpromptbackup.large=true}
 * (PowerShell: {@code $env:JAVA_TOOL_OPTIONS='-Xmx384m'} first). Not with {@code -DargLine}: the {@code <argLine>} in
 * pom.xml (a Java agent) overrides it, and the tests would run with the default heap.
 */
@EnabledIfSystemProperty(named = "promptbackup.large", matches = "true")
class ChatGptLargeDownloadTest extends ApiTestSupport {

    private static final long FILLER = 2_200_000_000L;

    @TempDir
    Path dir;

    @Test
    void aDownloadOverFourGigabytesWrittenWithoutZip64ComesInByteForByte() throws IOException {
        Path file = dir.resolve("wrapped.zip");
        try (WrappedZip zip = new WrappedZip(file, WrappedZip.FOUR_GIB)) {
            zip.stored("file_before.dat", picture(1));
            zip.hole("file_filler1.dat", FILLER).hole("file_filler2.dat", FILLER);
            zip.stored("file_after.dat", picture(2));
            zip.deflated("file_packed.dat", picture(3));
            zip.deflated("conversations.json", utf8(conversations()));
        }

        importsAll(file);
    }

    @Test
    void aCorrectlyWrittenZip64DownloadOverFourGigabytesComesInToo() throws IOException {
        Path file = dir.resolve("zip64.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.setLevel(Deflater.NO_COMPRESSION);
            entry(zip, "file_before.dat", picture(1));
            zip.putNextEntry(new ZipEntry("file_filler1.dat"));
            byte[] zeros = new byte[1 << 20];
            for (long written = 0; written < 2 * FILLER; written += zeros.length) {
                zip.write(zeros);
            }
            zip.closeEntry();
            entry(zip, "file_after.dat", picture(2));
            entry(zip, "file_packed.dat", picture(3));
            entry(zip, "conversations.json", utf8(conversations()));
        }

        importsAll(file);
    }

    private void importsAll(Path file) throws IOException {
        assertThat(Files.size(file)).isGreaterThan(WrappedZip.FOUR_GIB);
        ChatImportResult result;
        try (InputStream in = Files.newInputStream(file)) {
            result = getBean(ChatImportService.class).importFile(in, Files.size(file), null);
        }

        assertThat(result.added()).isEqualTo(1);
        assertThat(result.pictures().kept()).isEqualTo(3);
        assertThat(jdbc.sql("select sha256 from attachment order by sha256").query(String.class).list())
                .isEqualTo(List.of(AttachmentService.sha256(picture(1)), AttachmentService.sha256(picture(2)),
                        AttachmentService.sha256(picture(3))).stream().sorted().toList());
    }

    private static void entry(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }

    private static byte[] picture(int number) {
        byte[] png = new byte[100_000];
        new Random(number).nextBytes(png);
        System.arraycopy(ChatGptPicturesApiTest.PNG, 0, png, 0, 8);
        return png;
    }

    private static String conversations() {
        StringBuilder parts = new StringBuilder("\"Three pictures\"");
        for (String id : List.of("file_before", "file_after", "file_packed")) {
            parts.append(",{\"content_type\":\"image_asset_pointer\",\"asset_pointer\":\"sediment://").append(id)
                    .append("\"}");
        }
        return "[{\"id\":\"large\",\"title\":\"Large\",\"current_node\":\"q\",\"mapping\":{\"q\":{\"id\":\"q\","
                + "\"parent\":null,\"message\":{\"id\":\"q\",\"author\":{\"role\":\"user\"},\"content\":"
                + "{\"content_type\":\"multimodal_text\",\"parts\":[" + parts + "]}}}}}]";
    }
}

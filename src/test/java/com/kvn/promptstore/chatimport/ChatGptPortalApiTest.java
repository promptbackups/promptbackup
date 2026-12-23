package com.kvn.promptstore.chatimport;

import static com.kvn.promptstore.chatimport.ChatGptPicturesApiTest.utf8;
import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** What OpenAI's Privacy Portal sends: a .zip around the ChatGPT download and files about the account (all made up). */
class ChatGptPortalApiTest extends ApiTestSupport {

    private static final String CHATS = "User Online Activity/Conversations__abc-chatgpt-0001.zip";
    private static final String CHRONICLE = "[{\"id\":\"c1\",\"title\":\"Kites\",\"current_node\":\"a\",\"mapping\":{"
            + "\"u\":{\"id\":\"u\",\"parent\":null,\"message\":{\"id\":\"u\",\"author\":{\"role\":\"user\"},"
            + "\"content\":{\"content_type\":\"multimodal_text\",\"parts\":[\"How do kites fly?\",{\"content_type\":"
            + "\"image_asset_pointer\",\"asset_pointer\":\"sediment://file_kite\"}]}}},"
            + "\"a\":{\"id\":\"a\",\"parent\":\"u\",\"message\":{\"id\":\"a\",\"author\":{\"role\":\"assistant\"},"
            + "\"content\":{\"content_type\":\"text\",\"parts\":[\"With lift.\"]}}}}}]";

    @Test
    void aPortalDownloadImportsAsTheChatGptDownloadInsideItAndNothingBesideItIsStored() throws IOException {
        Map<String, byte[]> outer = new LinkedHashMap<>();
        outer.put("report.html", utf8("SECRET-REPORT"));
        outer.put("Financial/payments.csv", utf8("SECRET-CARD"));
        outer.put("User Profile/user.json", utf8("SECRET-PROFILE"));
        outer.put("Contact Info/contacts.csv", utf8("SECRET-CONTACT"));
        // broken on purpose: opening any of these would fail the import
        outer.put("User Online Activity/Files__abc-files-0001.zip", utf8("PK not a zip SECRET-FILES"));
        outer.put("User Online Activity/Ads__abc-ads-0001.zip", utf8("PK not a zip SECRET-ADS"));
        outer.put("User Online Activity/Authentications__user_authentications-1.csv", utf8("SECRET-SIGNIN"));
        outer.put(CHATS, chatGpt());
        List<Path> before = copies();

        MvcTestResult result = upload(stored(outer));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(1);
        assertThat(jdbc.sql("select prompt || response from prompt_entry").query(String.class).single())
                .contains("How do kites fly?", "/api/attachments/").doesNotContain("SECRET");
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isEqualTo(1);
        assertThat(copies()).isEqualTo(before);
    }

    @Test
    void aZipNestedDeeperIsRefused() throws IOException {
        byte[] deeper = stored(Map.of(CHATS, stored(Map.of(CHATS, chatGpt()))));

        refused(deeper);
    }

    @Test
    void anEntryNamedToPointOutsideTheZipIsRefused() throws IOException {
        refused(stored(Map.of("../../Conversations__abc-chatgpt-0001.zip", chatGpt())));
    }

    @Test
    void anInnerZipThatUnpacksToFarMoreThanItsSizeIsRefused() throws IOException {
        byte[] zeros = new byte[4 << 20];
        zeros[0] = 'P';

        refused(ChatGptPicturesApiTest.zip(Map.of(CHATS, zeros)));
    }

    @Test
    void aDamagedInnerZipStopsWithAPlainMessage() throws IOException {
        MvcTestResult result = upload(stored(Map.of(CHATS, utf8("PK\u0003\u0004 nothing more"))));

        assertThat(result).hasStatus(400);
        assertThat(ApiTestSupport.<String>read(result, "$.detail")).contains("damaged or incomplete");
    }

    @Test
    void damagedBytesOfAnInnerZipStopWithAPlainMessageAndLeaveNoCopy() throws IOException {
        byte[] download = ChatGptPicturesApiTest.zip(Map.of(CHATS, chatGpt()));
        int data = 30 + CHATS.length();
        download[data] = (byte) 0xff; // no deflate block starts like this
        download[data + 1] = (byte) 0xff;
        List<Path> before = copies();

        MvcTestResult result = upload(download);

        assertThat(result).hasStatus(400);
        assertThat(ApiTestSupport.<String>read(result, "$.detail")).contains("damaged or incomplete");
        assertThat(copies()).isEqualTo(before);
    }

    @Test
    void anInnerZipWhoseBytesAreNotTheLengthItSaysIsRefused() throws IOException {
        byte[] inner = chatGpt();
        byte[] download = stored(Map.of(CHATS, inner));

        for (int said : new int[] {inner.length - 10, inner.length + 10}) {
            refused(ChatGptImportLimitsApiTest.sayingSize(download, CHATS, said));
        }
    }

    private void refused(byte[] download) throws IOException {
        List<Path> before = copies();

        MvcTestResult result = upload(download);

        assertThat(result).hasStatus(400);
        assertThat(ApiTestSupport.<String>read(result, "$.detail")).contains("Nothing was imported.");
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
        assertThat(copies()).isEqualTo(before);
    }

    private static byte[] chatGpt() throws IOException {
        return ChatGptPicturesApiTest.zip(Map.of("conversations.json", utf8(CHRONICLE), "file_kite.dat",
                ChatGptPicturesApiTest.PNG));
    }

    /** As the Portal writes its .zip: without compression. */
    private static byte[] stored(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var e : entries.entrySet()) {
                ZipEntry entry = new ZipEntry(e.getKey());
                CRC32 crc = new CRC32();
                crc.update(e.getValue());
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(e.getValue().length);
                entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private MvcTestResult upload(byte[] body) {
        return mvc.post().uri("/api/import/chats").contentType(MediaType.APPLICATION_OCTET_STREAM).content(body)
                .exchange();
    }

    private static List<Path> copies() throws IOException {
        try (Stream<Path> files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(f -> f.getFileName().toString().startsWith("promptbackup-chats-")).sorted().toList();
        }
    }
}

package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** A picture over the size limit for stored files (32 bytes here) is counted and reported, never stored partly. */
@TestPropertySource(properties = "promptstore.attachments.max-bytes=32")
class ChatGptPictureLimitApiTest extends ApiTestSupport {

    private static final String CONVERSATION = """
            [{"id": "big", "title": "Big", "current_node": "a", "mapping": {
              "root": {"id": "root", "parent": null, "message": null},
              "q": {"id": "q", "parent": "root", "message": {"id": "q", "author": {"role": "user"},
                    "create_time": 1767225600.5, "content": {"content_type": "multimodal_text", "parts": [
                      {"content_type": "image_asset_pointer", "asset_pointer": "sediment://file_big"},
                      {"content_type": "image_asset_pointer", "asset_pointer": "sediment://file_small"},
                      "Huge picture"]}}},
              "a": {"id": "a", "parent": "q", "message": {"id": "a", "author": {"role": "assistant"},
                    "create_time": 1767225610.5, "content": {"content_type": "text", "parts": ["Ok."]}}}}}]""";

    @Test
    void aPictureOverTheSizeLimitIsCountedAndNeverStoredPartly() throws IOException {
        byte[] big = Arrays.copyOf(ChatGptPicturesApiTest.PNG, 64);
        byte[] download = ChatGptPicturesApiTest.zip(Map.of("conversations.json",
                ChatGptPicturesApiTest.utf8(CONVERSATION), "file_big.dat", big, "file_small.dat",
                ChatGptPicturesApiTest.PNG));

        MvcTestResult result = mvc.post().uri("/api/import/chats").contentType(MediaType.parseMediaType("application/zip"))
                .content(download).exchange();

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.tooLarge")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.limitBytes")).isEqualTo(32);
        List<String> problems = list(result, "$.problems");
        assertThat(problems).anyMatch(p -> p.startsWith("Chat \"Big\": a picture") && p.contains("larger than"));
        assertThat(jdbc.sql("select sha256 from attachment").query(String.class).list())
                .containsExactly(com.kvn.promptstore.attachment.AttachmentService.sha256(ChatGptPicturesApiTest.PNG));
        assertThat(jdbc.sql("select prompt from prompt_entry").query(String.class).single())
                .startsWith("[image not imported]\n\n![").endsWith(")\n\nHuge picture");
    }

    @Test
    void aPictureLargerThanTheDownloadSaysIsStillCountedAndNeverStoredPartly() throws IOException {
        byte[] big = Arrays.copyOf(ChatGptPicturesApiTest.PNG, 64);
        byte[] download = ChatGptImportLimitsApiTest.sayingSize(ChatGptPicturesApiTest.zip(Map.of("conversations.json",
                ChatGptPicturesApiTest.utf8(CONVERSATION), "file_big.dat", big, "file_small.dat",
                ChatGptPicturesApiTest.PNG)), "file_big.dat", 16); // within the limit, it says

        MvcTestResult result = mvc.post().uri("/api/import/chats").contentType(MediaType.parseMediaType("application/zip"))
                .content(download).exchange();

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.tooLarge")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(1);
        List<String> problems = list(result, "$.problems");
        assertThat(problems).containsExactly("Chat \"Big\": a picture is larger than the 32 bytes limit for stored "
                + "files, so it wasn't kept");
        assertThat(jdbc.sql("select sha256 from attachment").query(String.class).list())
                .containsExactly(com.kvn.promptstore.attachment.AttachmentService.sha256(ChatGptPicturesApiTest.PNG));
    }
}

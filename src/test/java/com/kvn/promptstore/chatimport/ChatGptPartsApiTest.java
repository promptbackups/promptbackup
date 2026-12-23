package com.kvn.promptstore.chatimport;

import static com.kvn.promptstore.chatimport.ChatGptPicturesApiTest.utf8;
import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.attachment.AttachmentService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** A ChatGPT download that came in parts, imported in one go (made-up downloads only). */
class ChatGptPartsApiTest extends ApiTestSupport {

    private static final String PART_1 = "Conversations_abc-chatgpt-0001-part-0001.zip";
    private static final String PART_2 = "Conversations_abc-chatgpt-0001-part-0002.zip";
    private static final String PART_3 = "Conversations_abc-chatgpt-0001-part-0003.zip";

    private static final byte[] PNG_1 = picture(1);
    private static final byte[] PNG_2 = picture(2);

    @Test
    void allThePartsInAnyOrderBringEveryChatWithItsPicturesAndAudio() throws IOException {
        MvcTestResult result = parts(PART_2, second(), PART_1, first());

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(2);
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(2);
        assertThat(readLong(result, "$.pictures.voiceClips")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.notChosen")).isZero();
        assertThat(readLong(result, "$.pictures.missing")).isEqualTo(1); // ChatGPT left this one out
        assertThat(texts()).anyMatch(t -> t.contains(url(PNG_1))).anyMatch(t -> t.contains(url(PNG_2)));
    }

    @Test
    void partOneAloneNamesThePartNotChosenApartFromWhatChatGptLeftOut() throws IOException {
        MvcTestResult result = parts(PART_1, first());

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.notChosen")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.missing")).isEqualTo(1);
        assertThat(ApiTestSupport.<String>list(result, "$.pictures.absentParts")).containsExactly(PART_2);
    }

    @Test
    void aPartThatHoldsOnlyVoiceClipsIsNamedToo() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8("[" + conversation("Voice", turn("q2", "file_one")) + "]"));
        entries.put("export_manifest.json", manifest("conversations.json", "file_one.dat", "file_voice.dat"));
        entries.put("file_one.dat", PNG_1);

        MvcTestResult result = parts(PART_1, zip(entries));

        assertThat(readLong(result, "$.pictures.notChosen")).isZero();
        assertThat(readLong(result, "$.pictures.voiceClipsNotChosen")).isEqualTo(1);
        assertThat(ApiTestSupport.<String>list(result, "$.pictures.absentParts")).containsExactly(PART_2);
    }

    @Test
    void theMissingPartsAddedLaterPutTheirPicturesIntoTheChatsAndNothingIsAddedTwice() throws IOException {
        parts(PART_1, first());

        MvcTestResult result = parts(PART_1, first(), PART_2, second());

        assertThat(readLong(result, "$.added")).isZero();
        assertThat(readLong(result, "$.pictures.filledIn")).isEqualTo(2);
        assertThat(texts()).hasSize(2).anyMatch(t -> t.contains(url(PNG_1)) && t.contains(url(PNG_2)));
        List<String> after = texts();

        // and part 1 alone once more changes nothing and adds nothing
        MvcTestResult again = parts(PART_1, first());
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(texts()).isEqualTo(after);
    }

    @Test
    void laterPartsAloneImportNothingAndAskForPartOneByName() throws IOException {
        MvcTestResult result = parts(PART_2, second());

        assertThat(result).hasStatus(400);
        assertThat(ApiTestSupport.<String>read(result, "$.detail")).contains(PART_1, "Nothing was imported.");
        assertThat(texts()).isEmpty();
    }

    @Test
    void aPartFromAnotherDownloadIsNamedAndSkippedAndTheSamePartTwiceIsReadOnce() throws IOException {
        String other = "Conversations_xyz-chatgpt-0001-part-0002.zip";
        byte[] stray = zip(Map.of("file_other.dat", picture(9)));

        MvcTestResult result = parts(PART_1, first(), other, stray, PART_2, second(), PART_2, second());

        assertThat(result).hasStatusOk();
        assertThat(ApiTestSupport.<String>list(result, "$.problems"))
                .containsExactly(other + " is from another download, so it was skipped.");
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(2);
        assertThat(jdbc.sql("select sha256 from attachment").query(String.class).list())
                .doesNotContain(AttachmentService.sha256(picture(9)));
    }

    @Test
    void twoDownloadsWithChatsAreNotMixed() throws IOException {
        MvcTestResult result = parts(PART_1, first(), "Conversations_xyz-chatgpt-0001-part-0001.zip",
                zip(Map.of("conversations.json", utf8("[]"))));

        assertThat(result).hasStatus(400);
        assertThat(ApiTestSupport.<String>read(result, "$.detail")).contains("two different downloads");
    }

    @Test
    void aMissingPartBelowTheHighestChosenIsNamed() throws IOException {
        MvcTestResult result = parts(PART_1, first(), PART_3, zip(Map.of("file_extra.dat", picture(7))));

        assertThat(ApiTestSupport.<String>list(result, "$.pictures.absentParts")).containsExactly(PART_2);
    }

    @Test
    void twoExchangesWithTheSameWordsAndDifferentPicturesStayTwo() throws IOException {
        String chat = conversation("Again", turn("a", "file_one"), turn("b", "file_two"));
        Map<String, byte[]> one = new LinkedHashMap<>();
        one.put("conversations.json", utf8("[" + chat + "]"));
        one.put("export_manifest.json", manifest("file_one.dat", "file_two.dat"));
        byte[] partOne = zip(one);
        parts(PART_1, partOne);

        parts(PART_1, partOne, PART_2, zip(Map.of("file_one.dat", PNG_1, "file_two.dat", PNG_2)));

        assertThat(texts()).hasSize(2).anyMatch(t -> t.contains(url(PNG_1))).anyMatch(t -> t.contains(url(PNG_2)));
    }

    @Test
    void anUploadCutShortImportsNothing() {
        MvcTestResult result = send(utf8("{\"files\":[{\"name\":\"" + PART_1 + "\",\"size\":500}]}\nshort"));

        assertThat(result).hasStatus(400);
    }

    // ---------------------------------------------------------------- the made-up download

    /** Part 1: two chats, the manifest, one picture. */
    private byte[] first() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8("["
                + conversation("Both", turn("q1", "file_one", "file_two"), turn("q2", "file_gone")) + "]"));
        entries.put("export_manifest.json", manifest("conversations.json", "file_one.dat", "file_two.dat",
                "file_voice.dat"));
        entries.put("file_one.dat", PNG_1);
        return zip(entries);
    }

    /** Part 2: the other picture and the voice clip that the second chat... names. */
    private byte[] second() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("file_two.dat", PNG_2);
        entries.put("file_voice.dat", ChatGptPicturesApiTest.WAV);
        return zip(entries);
    }

    private static byte[] manifest(String... paths) {
        List<String> files = new ArrayList<>();
        for (String path : paths) {
            files.add("{\"path\":\"" + path + "\",\"size_bytes\":1}");
        }
        return utf8("{\"version\":1,\"export_files\":[" + String.join(",", files) + "]}");
    }

    /** A question showing these files and an answer; the second turn's answer also holds a voice clip. */
    private static String turn(String id, String... files) {
        return id + ":" + String.join(",", files);
    }

    private static String conversation(String title, String... turns) {
        StringBuilder mapping = new StringBuilder("\"root\":{\"id\":\"root\",\"parent\":null,\"message\":null}");
        String last = "root";
        int time = 1_767_225_600;
        for (String turn : turns) {
            String id = turn.substring(0, turn.indexOf(':'));
            StringBuilder parts = new StringBuilder("\"Look\"");
            for (String file : turn.substring(turn.indexOf(':') + 1).split(",")) {
                parts.append(",{\"content_type\":\"image_asset_pointer\",\"asset_pointer\":\"sediment://").append(file)
                        .append("\"}");
            }
            String voice = "q2".equals(id) ? ",{\"content_type\":\"audio_asset_pointer\",\"asset_pointer\":"
                    + "\"sediment://file_voice\"}" : "";
            mapping.append(node(id, last, "user", parts.toString(), time += 10));
            mapping.append(node(id + "a", id, "assistant", "\"Seen\"" + voice, time += 10));
            last = id + "a";
        }
        return "{\"id\":\"c-" + title + "\",\"title\":\"" + title + "\",\"current_node\":\"" + last + "\",\"mapping\":{"
                + mapping + "}}";
    }

    private static String node(String id, String parent, String role, String parts, int time) {
        return ",\"" + id + "\":{\"id\":\"" + id + "\",\"parent\":\"" + parent + "\",\"message\":{\"id\":\"" + id
                + "\",\"author\":{\"role\":\"" + role + "\"},\"create_time\":" + time + ",\"recipient\":\"all\","
                + "\"content\":{\"content_type\":\"multimodal_text\",\"parts\":[" + parts + "]},\"metadata\":{}}}";
    }

    private static byte[] picture(int number) {
        byte[] png = ChatGptPicturesApiTest.PNG.clone();
        png[png.length - 1] = (byte) (100 + number);
        return png;
    }

    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        return ChatGptPicturesApiTest.zip(entries);
    }

    private static String url(byte[] picture) {
        return "/api/attachments/" + AttachmentService.sha256(picture);
    }

    private List<String> texts() {
        return jdbc.sql("select prompt || coalesce(response, '') from prompt_entry order by id").query(String.class)
                .list();
    }

    /** Uploads name, bytes pairs as the page does. */
    private MvcTestResult parts(Object... namesAndFiles) throws IOException {
        List<String> header = new ArrayList<>();
        ByteArrayOutputStream files = new ByteArrayOutputStream();
        for (int i = 0; i < namesAndFiles.length; i += 2) {
            byte[] file = (byte[]) namesAndFiles[i + 1];
            header.add("{\"name\":\"" + namesAndFiles[i] + "\",\"size\":" + file.length + "}");
            files.write(file);
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(utf8("{\"files\":[" + String.join(",", header) + "]}\n"));
        files.writeTo(body);
        return send(body.toByteArray());
    }

    private MvcTestResult send(byte[] body) {
        return mvc.post().uri("/api/import/chats/parts").contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(body).exchange();
    }
}

package com.kvn.promptstore.chatimport;

import static com.kvn.promptstore.chatimport.ChatGptPicturesApiTest.utf8;
import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.attachment.AttachmentService;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Importing a ChatGPT download again, or a later one, over the chats already there (made-up downloads only). */
class ChatGptReimportApiTest extends ApiTestSupport {

    @Autowired
    private PromptService prompts;

    private static final String PART_1 = "Conversations_abc-chatgpt-0001-part-0001.zip";
    private static final String PART_2 = "Conversations_abc-chatgpt-0001-part-0002.zip";
    private static final String PART_3 = "Conversations_abc-chatgpt-0001-part-0003.zip";
    private static final byte[] PNG_1 = picture(1);
    private static final byte[] PNG_2 = picture(2);
    private static final byte[] PNG_3 = picture(3);

    // ------------------------------------------------------------ another turn with the same words is another chat

    @Test
    void aNewTurnWithTheSameWordsAndAMissingPictureIsNotTakenForTheOneThatHasIt() throws IOException {
        parts(PART_1, download(List.of(turn(100, "file_one")), "file_one", PNG_1));
        String first = rows().getFirst();

        MvcTestResult result = parts(PART_1, download(List.of(turn(100, "file_one"), turn(200, "file_later")),
                "file_one", PNG_1));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(rows()).hasSize(2).startsWith(first).last().asString().contains("[image not imported]");
    }

    @Test
    void aNewTurnWithTheSameWordsAndAPictureNeverRewritesTheTurnThatLacksIt() throws IOException {
        for (boolean split : new boolean[] {true, false}) {
            jdbc.sql("TRUNCATE prompt_entry CASCADE").update();
            byte[] before = download(List.of(turn(100, "file_gone")));
            byte[] after = download(List.of(turn(100, "file_gone"), turn(200, "file_one")), "file_one", PNG_1);
            upload(split, before);
            String first = rows().getFirst();

            MvcTestResult result = upload(split, after);

            assertThat(readLong(result, "$.added")).as("split " + split).isEqualTo(1);
            assertThat(readLong(result, "$.pictures.filledIn")).isZero();
            assertThat(rows()).as("split " + split).hasSize(2).startsWith(first).last().asString().contains(url(PNG_1));
        }
    }

    @Test
    void aNewTurnWhoseVoiceClipIsMissingIsNotTakenForTheOneThatHasIt() throws IOException {
        parts(PART_1, download(List.of(turn(100, "voice:file_voice")), "file_voice", ChatGptPicturesApiTest.WAV));

        MvcTestResult result = parts(PART_1, download(List.of(turn(100, "voice:file_voice"),
                turn(200, "voice:file_later")), "file_voice", ChatGptPicturesApiTest.WAV));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(rows()).hasSize(2);
    }

    // ------------------------------------------------------------ what the user changed stays

    @Test
    void aReimportNeverBringsBackAVoiceLineTheUserDeleted() throws IOException {
        byte[] download = download(List.of(turn(100, "voice:file_voice")), "file_voice", ChatGptPicturesApiTest.WAV);
        upload(false, download);
        long id = jdbc.sql("select id from prompt_entry").query(Long.class).single();
        edit(id, "Look", "Seen", List.of());
        String edited = rows().getFirst();

        MvcTestResult result = upload(false, download);

        assertThat(readLong(result, "$.added")).isZero();
        assertThat(readLong(result, "$.pictures.filledIn")).isZero();
        assertThat(rows()).containsExactly(edited);
    }

    @Test
    void aChatEditedSinceItsImportIsNotRewrittenWhenItsPicturesArrive() throws IOException {
        parts(PART_1, download(List.of(turn(100, "file_one"))));
        long id = jdbc.sql("select id from prompt_entry").query(Long.class).single();
        edit(id, "Look\n[image not imported]", "Seen", List.of("mine")); // only a tag, saved in the editor
        String edited = rows().getFirst();

        MvcTestResult result = parts(PART_1, download(List.of(turn(100, "file_one"))), PART_2,
                zip(Map.of("file_one.dat", PNG_1)));

        assertThat(readLong(result, "$.added")).isZero();
        assertThat(readLong(result, "$.pictures.filledIn")).isZero();
        assertThat(rows()).containsExactly(edited);
    }

    @Test
    void aChatTaggedWithTagSelectedIsStillFilledIn() throws IOException {
        parts(PART_1, download(List.of(turn(100, "file_one"))));
        long id = jdbc.sql("select id from prompt_entry").query(Long.class).single();
        assertThat(postJson("/api/prompts/tags", Map.of("ids", List.of(id), "add", List.of("mine")))).hasStatusOk();

        MvcTestResult result = parts(PART_1, download(List.of(turn(100, "file_one"))), PART_2,
                zip(Map.of("file_one.dat", PNG_1)));

        assertThat(readLong(result, "$.pictures.filledIn")).isEqualTo(1);
        assertThat(rows()).singleElement().asString().contains(url(PNG_1), "mine");
    }

    @Test
    void blankLinesAndLineEndsTheUserChangedAreNotOverwritten() throws IOException {
        for (String edited : List.of("Look\n\n[image not imported]", "Look\r\n[image not imported]")) {
            jdbc.sql("TRUNCATE prompt_entry CASCADE").update();
            parts(PART_1, download(List.of(turn(100, "file_one"))));
            edit(jdbc.sql("select id from prompt_entry").query(Long.class).single(), edited, "Seen", List.of());

            parts(PART_1, download(List.of(turn(100, "file_one"))), PART_2, zip(Map.of("file_one.dat", PNG_1)));

            assertThat(jdbc.sql("select prompt from prompt_entry order by id limit 1").query(String.class).single())
                    .isEqualTo(edited);
        }
    }

    @Test
    void aReimportNeverShowsOnePictureTwiceForOneTheDownloadLacks() throws IOException {
        byte[] download = chartsLackingTheFirst();
        // as 1.26.0 left it: saved before pictures were kept, then filled in from this download
        prompts.backup(new PromptInput("ChatGPT", null, "Plot", "Done", null, "chatgpt-export", List.of(), "c1",
                Instant.ofEpochSecond(1_767_225_700), null, null), "chatgpt-export");
        upload(false, download);
        List<String> filled = rows();
        assertThat(filled).singleElement().asString().containsOnlyOnce("![").contains(url(PNG_1));

        MvcTestResult result = upload(false, download);

        assertThat(readLong(result, "$.added")).isZero();
        assertThat(readLong(result, "$.pictures.filledIn")).isZero();
        assertThat(rows()).isEqualTo(filled);
    }

    // ------------------------------------------------------------ the same turn is completed, not added again

    @Test
    void aLaterDownloadInOnePieceCompletesTheChatsFirstImportedFromParts() throws IOException {
        parts(PART_1, download(List.of(turn(100, "file_one", "file_two"), turn(200, "voice:file_voice")),
                "file_one", PNG_1));

        MvcTestResult result = upload(false, download(List.of(turn(100, "file_one", "file_two"),
                turn(200, "voice:file_voice"), turn(300)), "file_one", PNG_1, "file_two", PNG_2, "file_voice",
                ChatGptPicturesApiTest.WAV));

        assertThat(readLong(result, "$.added")).isEqualTo(1); // only the new turn
        assertThat(readLong(result, "$.pictures.filledIn")).isEqualTo(2);
        assertThat(rows()).hasSize(3);
        assertThat(rows().get(0)).contains(url(PNG_1), url(PNG_2));
        assertThat(rows().get(1)).contains("Your voice message");
    }

    @Test
    void differentPartsChosenEachTimeAddUp() throws IOException {
        byte[] first = download(List.of(turn(100, "file_one", "file_two", "file_three")), "file_one", PNG_1);
        parts(PART_1, first, PART_3, zip(Map.of("file_three.dat", PNG_3)));

        MvcTestResult result = parts(PART_1, first, PART_2, zip(Map.of("file_two.dat", PNG_2)));

        assertThat(readLong(result, "$.added")).isZero();
        assertThat(rows()).singleElement().asString().contains(url(PNG_1), url(PNG_2), url(PNG_3));
    }

    @Test
    void theTimeOfATurnHoldsAcrossDownloads() throws IOException {
        // a fraction of a second finer than the database keeps, and a turn that has no time of its own
        String timed = turn(1_767_225_700.123456789, "file_one");
        String untimed = turn(0, "file_two").replace("Look", "And this");
        parts(PART_1, download(List.of(timed, untimed)));

        MvcTestResult result = parts(PART_1, download(List.of(timed, untimed, turn(1_767_999_999, "file_new"))),
                PART_2, zip(Map.of("file_one.dat", PNG_1, "file_two.dat", PNG_2)));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.filledIn")).isEqualTo(2);
        assertThat(rows()).hasSize(3);
    }

    // ------------------------------------------------------------ the made-up download

    /**
     * One turn: the words "Look" and "Seen", with these files shown by the question ("voice:" for a voice clip), asked
     * {@code at} (0: without a time of its own).
     */
    private static String turn(double at, String... files) {
        StringBuilder parts = new StringBuilder("\"Look\"");
        for (String file : files) {
            boolean voice = file.startsWith("voice:");
            parts.append(",{\"content_type\":\"").append(voice ? "audio_asset_pointer" : "image_asset_pointer")
                    .append("\",\"asset_pointer\":\"sediment://").append(voice ? file.substring(6) : file)
                    .append("\"}");
        }
        return (at == 0 ? "" : String.valueOf(new java.math.BigDecimal(at))) + "|" + parts;
    }

    /** A download of one conversation with these turns, listing every file they name, holding {@code files}. */
    private static byte[] download(List<String> turns, Object... files) throws IOException {
        StringBuilder mapping = new StringBuilder("\"root\":{\"id\":\"root\",\"parent\":null,\"message\":null}");
        String last = "root";
        List<String> named = new ArrayList<>();
        for (int i = 0; i < turns.size(); i++) {
            String[] turn = turns.get(i).split("\\|", 2);
            mapping.append(node("q" + i, last, "user", turn[1], turn[0]));
            mapping.append(node("a" + i, "q" + i, "assistant", "\"Seen\"", ""));
            last = "a" + i;
            var ids = java.util.regex.Pattern.compile("sediment://(\\w+)").matcher(turn[1]);
            while (ids.find()) {
                named.add("{\"path\":\"" + ids.group(1) + ".dat\"}");
            }
        }
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8("[{\"id\":\"c1\",\"title\":\"T\",\"create_time\":1767225600,"
                + "\"current_node\":\"" + last + "\",\"mapping\":{" + mapping + "}}]"));
        entries.put("export_manifest.json", utf8("{\"export_files\":[" + String.join(",", named) + "]}"));
        for (int i = 0; i < files.length; i += 2) {
            entries.put(files[i] + ".dat", (byte[]) files[i + 1]);
        }
        return zip(entries);
    }

    /** A question answered with two charts the code drew, no words between them; only the second is downloaded. */
    private static byte[] chartsLackingTheFirst() throws IOException {
        String tool = ",\"t\":{\"id\":\"t\",\"parent\":\"q\",\"message\":{\"id\":\"t\",\"author\":{\"role\":\"tool\"},"
                + "\"content\":{\"content_type\":\"execution_output\",\"text\":\"\"},\"metadata\":{\"aggregate_result\":"
                + "{\"messages\":[{\"message_type\":\"image\",\"image_url\":\"sediment://file_lacking\"},"
                + "{\"message_type\":\"image\",\"image_url\":\"sediment://file_chart\"}]}}}}";
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8("[{\"id\":\"c1\",\"title\":\"T\",\"create_time\":1767225600,"
                + "\"current_node\":\"a\",\"mapping\":{\"root\":{\"id\":\"root\",\"parent\":null,\"message\":null}"
                + node("q", "root", "user", "\"Plot\"", "1767225700") + tool
                + node("a", "t", "assistant", "\"Done\"", "") + "}}]"));
        entries.put("export_manifest.json", utf8("{\"export_files\":[{\"path\":\"file_lacking.dat\"},"
                + "{\"path\":\"file_chart.dat\"}]}"));
        entries.put("file_chart.dat", PNG_1);
        return zip(entries);
    }

    private static String node(String id, String parent, String role, String parts, String at) {
        return ",\"" + id + "\":{\"id\":\"" + id + "\",\"parent\":\"" + parent + "\",\"message\":{\"id\":\"" + id
                + "\",\"author\":{\"role\":\"" + role + "\"}," + (at.isEmpty() ? "" : "\"create_time\":" + at + ",")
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

    private static String url(byte[] file) {
        return "/api/attachments/" + AttachmentService.sha256(file);
    }

    private List<String> rows() {
        return jdbc.sql("""
                select id || ' ' || created_at || ' ' || updated_at || E'\\n' || prompt || E'\\n' || response
                       || array_to_string(tags, ',')
                from prompt_entry order by created_at, id""").query(String.class).list();
    }

    private void edit(long id, String prompt, String response, List<String> tags) {
        assertThat(putJson("/api/prompts/" + id, Map.of("workspace", "ChatGPT", "prompt", prompt, "response",
                response, "source", "chatgpt-export", "conversationId", "c1", "tags", tags))).hasStatusOk();
    }

    /** As the first part of a split download, or as a download in one piece. */
    private MvcTestResult upload(boolean split, byte[] download) throws IOException {
        if (split) {
            return parts(PART_1, download);
        }
        return mvc.post().uri("/api/import/chats").contentType(MediaType.APPLICATION_OCTET_STREAM).content(download)
                .exchange();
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
        return mvc.post().uri("/api/import/chats/parts").contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(body.toByteArray()).exchange();
    }
}

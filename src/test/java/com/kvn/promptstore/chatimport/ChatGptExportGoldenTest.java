package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The EARLIER version of every exchange is exactly what imports wrote before pictures were kept
 * ({@link ChatGptExportBeforePictures}, main's parser): otherwise a chat imported then is not found again, and a new
 * import saves it twice instead of filling in its pictures.
 */
class ChatGptExportGoldenTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String IMG = "{\"content_type\": \"image_asset_pointer\", \"asset_pointer\": \"sediment://file_1\"}";
    private static final String SAID = "{\"content_type\": \"audio_transcription\", \"text\": \"hello\"}";
    private static final String REC = "{\"content_type\": \"real_time_user_audio_video_asset_pointer\", "
            + "\"audio_asset_pointer\": {\"content_type\": \"audio_asset_pointer\", \"asset_pointer\": \"sediment://file_v\"}}";
    private static final String SPOKEN = "{\"content_type\": \"audio_asset_pointer\", \"asset_pointer\": \"sediment://file_w\"}";
    private static final String ATTACHED = "\"metadata\": {\"attachments\": [{\"id\": \"file_1\", \"name\": \"a.png\"}, "
            + "{\"id\": \"file_2\", \"name\": \"r.pdf\"}]}, ";
    private static final String CHART = "\"metadata\": {\"aggregate_result\": {\"messages\": [{\"message_type\": \"image\", "
            + "\"image_url\": \"file-service://file-C\"}]}}, ";

    @Test
    void theShapesReviewedGiveWhatImportsWroteBefore() {
        same(conversation("a",
                node("q", "root", "user", ATTACHED, multimodal(IMG, "\"what?\"")),
                node("a", "q", "assistant", "", text("A kite."))));
        same(conversation("a",
                node("q", "root", "user", ATTACHED.replace("file_1", "file_9"), text("")),
                node("a", "q", "assistant", "", text("Ok."))));
        same(conversation("a2",
                node("q", "root", "user", "", multimodal(SAID, REC)),
                node("a1", "q", "assistant", "", multimodal(SPOKEN)),
                node("a2", "a1", "assistant", "", multimodal("{\"content_type\": \"audio_transcription\", \"text\": "
                        + "\"hi\"}", SPOKEN.replace("file_w", "file_x")))));
        same(conversation("a",
                node("q0", "root", "user", "", text("first")),
                node("q", "q0", "user", "", multimodal(REC)),
                node("a", "q", "assistant", "", text("answer"))));
        same(conversation("a",
                node("q", "root", "user", "", text("Draw")),
                node("call", "q", "assistant", "\"recipient\": \"dalle.text2im\", ", text("{\\\"prompt\\\": \\\"a cat\\\"}")),
                node("t", "call", "tool", "", multimodal(IMG)),
                node("x", "t", "tool", CHART, "{\"content_type\": \"execution_output\", \"text\": \"\"}"),
                node("c", "x", "assistant", "\"channel\": \"commentary\", ", text("thinking aloud")),
                node("a", "c", "assistant", "", text("Here."))));
        same(conversation("c",
                node("q", "root", "user", "", text("Plot")),
                node("x", "q", "tool", CHART, "{\"content_type\": \"execution_output\", \"text\": \"\"}"),
                node("c", "x", "assistant", "\"channel\": \"commentary\", ", text("only commentary"))));
        same(conversation("c",
                node("q", "root", "user", "", text("Talk")),
                node("a1", "q", "assistant", "", multimodal(SPOKEN)),
                node("c", "a1", "assistant", "\"channel\": \"commentary\", ", text("side words"))));
    }

    @Test
    void anyChatOfTheseMessagesGivesWhatImportsWroteBefore() {
        Random random = new Random(15);
        String[][] kinds = {
                {"user", "", text("A question")},
                {"user", "", multimodal(IMG, "\"What is this?\"")},
                {"user", ATTACHED, multimodal(IMG, "\"And this?\"")},
                {"user", ATTACHED, text("")},
                {"user", "", multimodal(SAID, REC)},
                {"user", "", multimodal(REC)},
                {"user", "", multimodal(IMG)},
                {"assistant", "", text("An answer.")},
                {"assistant", "", text("")},
                {"assistant", "", multimodal(SPOKEN)},
                {"assistant", "", multimodal("{\"content_type\": \"audio_transcription\", \"text\": \"said\"}", SPOKEN)},
                {"assistant", "\"channel\": \"commentary\", ", text("aside")},
                {"assistant", "\"recipient\": \"dalle.text2im\", ", text("{\\\"prompt\\\": \\\"a fox\\\"}")},
                {"assistant", "\"metadata\": {\"is_visually_hidden_from_conversation\": true}, ", text("hidden")},
                {"tool", "", multimodal(IMG)},
                {"tool", CHART, "{\"content_type\": \"execution_output\", \"text\": \"\"}"},
                {"system", "", text("You are ChatGPT")}};
        for (int run = 0; run < 2_000; run++) {
            List<String> nodes = new ArrayList<>();
            String parent = "root";
            int count = random.nextInt(1, 12);
            for (int i = 0; i < count; i++) {
                String[] kind = kinds[random.nextInt(kinds.length)];
                String id = "n" + i;
                nodes.add(node(id, parent, kind[0], kind[1], kind[2]));
                if (random.nextInt(6) == 0 && i > 0) { // a branch not shown
                    nodes.add(node(id + "b", parent, kind[0], "", text("another branch")));
                }
                parent = id;
            }
            JsonNode chat = conversation(parent, nodes.toArray(String[]::new));
            same(chat);
        }
    }

    private static void same(JsonNode conversation) {
        List<ChatExchange> before = ChatGptExportBeforePictures.exchanges(conversation);
        ChatGptFiles files = ChatGptFiles.of(Map.of(), Map.of(), List.of());
        List<ChatExchange> earlier = ChatGptExport.read(conversation, files).stream()
                .map(e -> e.render(ChatGptExport.Version.EARLIER, m -> "![x](/api/attachments/x)")).toList();
        assertThat(earlier).as("%s", conversation).extracting(ChatExchange::prompt)
                .isEqualTo(before.stream().map(ChatExchange::prompt).toList());
        assertThat(earlier).as("%s", conversation).extracting(ChatExchange::response)
                .isEqualTo(before.stream().map(ChatExchange::response).toList());
    }

    private static String text(String words) {
        return "{\"content_type\": \"text\", \"parts\": [\"" + words + "\"]}";
    }

    private static String multimodal(String... parts) {
        return "{\"content_type\": \"multimodal_text\", \"parts\": [" + String.join(", ", parts) + "]}";
    }

    private static String node(String id, String parent, String role, String extra, String content) {
        return "\"" + id + "\": {\"id\": \"" + id + "\", \"parent\": \"" + parent + "\", \"message\": {\"id\": \"" + id
                + "\", \"author\": {\"role\": \"" + role + "\"}, \"create_time\": 1767225600, " + extra + "\"content\": "
                + content + "}}";
    }

    private static JsonNode conversation(String current, String... nodes) {
        return JSON.readTree("{\"id\": \"c\", \"title\": \"T\", \"current_node\": \"" + current + "\", \"mapping\": {"
                + "\"root\": {\"id\": \"root\", \"parent\": null, \"message\": null}, " + String.join(", ", nodes)
                + "}}");
    }
}

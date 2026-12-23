package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Which saved chat is an exchange with some of its pictures and voice clips, and what it becomes. */
class SplitChatTest {

    private static final String ONE = url('1', "one.png");
    private static final String TWO = url('2', "two.png");
    private static final String VOICE = url('3', "voice.wav");
    private static final String ADDED = "![Picture you added](";
    private static final String ADDED_BY_CHATGPT = "![" + ChatGptExport.MADE + "](";
    private static final String SAID = "![Your voice message](";
    private static final String CHART = "![" + ChatGptExport.MADE + "](";

    @Test
    void aMarkerIsCompletedByThePictureAndAVoiceClipByItsOwnParagraph() {
        var exchange = exchange("\"Look\"," + picture("a") + "," + clip("v"), "\"Seen\"");

        assertThat(completed("Look\n[image not imported]", "Seen", exchange, Map.of("a", ONE, "v", VOICE)))
                .contains("Look\n\n" + ADDED + ONE + ")\n\n" + SAID + VOICE + ")");
        assertThat(completed("Look\n\n" + ADDED + ONE + ")", "Seen", exchange, Map.of("a", ONE, "v", VOICE)))
                .contains("Look\n\n" + ADDED + ONE + ")\n\n" + SAID + VOICE + ")");
    }

    @Test
    void whatTheSavedChatShowsOfFilesNotAtHandStays() {
        var exchange = exchange("\"Look\"," + picture("a") + "," + picture("b"), "\"Seen\"");
        String both = "Look\n\n" + ADDED + ONE + ")\n\n" + ADDED + TWO + ")";

        assertThat(completed(both, "Seen", exchange, Map.of())).contains(both);
        assertThat(completed(both, "Seen", exchange, Map.of("a", ONE))).contains(both);
        assertThat(completed("Look\n[image not imported]\n\n" + ADDED + TWO + ")", "Seen", exchange,
                Map.of("a", ONE))).contains(both);
        assertThat(completed("Look\n\n" + ADDED + TWO + ")\n\n[image not imported]", "Seen", exchange, Map.of()))
                .as("which of two alike was kept is read from the text").isPresent();
    }

    @Test
    void theSamePictureAddedTwiceAndKeptOnceIsStillFound() {
        var exchange = exchange("\"Look\"," + picture("a") + "," + picture("b"), "\"Seen\"");

        assertThat(completed("Look\n\n" + ADDED + ONE + ")\n\n[image not imported]", "Seen", exchange,
                Map.of("a", ONE, "b", ONE))).contains("Look\n\n" + ADDED + ONE + ")\n\n" + ADDED + ONE + ")");
    }

    @Test
    void aChatOfOtherWordsBlankLinesOrLineEndsIsNotTheExchange() {
        var exchange = exchange("\"Look\"," + picture("a"), "\"Seen\"");

        for (String prompt : List.of("Look\n\n[image not imported]", "Look\r\n[image not imported]",
                "Look\n[image not imported]\n", " Look\n[image not imported]", "Look",
                "Look\n\n" + ADDED + ONE + ")\n")) {
            assertThat(completed(prompt, "Seen", exchange, Map.of("a", ONE))).as(prompt).isEmpty();
        }
        assertThat(completed("Look\n[image not imported]", "Seen ", exchange, Map.of("a", ONE))).isEmpty();
        assertThat(completed("Look\n[image not imported]", "Seen", exchange, Map.of("a", ONE))).isPresent();
    }

    @Test
    void aPictureEditedToAnotherIsNotTheExchange() {
        var exchange = exchange("\"Look\"," + picture("a"), "\"Seen\"");

        assertThat(completed("Look\n\n" + ADDED + TWO + ")", "Seen", exchange, Map.of("a", ONE))).isEmpty();
        assertThat(completed("Look\n\n![mine](" + ONE + ")", "Seen", exchange, Map.of("a", ONE))).isEmpty();
    }

    @Test
    void aLaterTurnMissingItsPictureIsWrittenOnlyAsItsOwnMarker() {
        var later = exchange("\"Look\"," + picture("gone"), "\"Seen\"");

        // the earlier turn's chat, with its picture: it can't be told from this turn by words alone, which is why
        // the import asks only the chats of this turn's own time
        assertThat(completed("Look\n\n" + ADDED + ONE + ")", "Seen", later, Map.of()))
                .contains("Look\n\n" + ADDED + ONE + ")");
        assertThat(completed("Look\n\nAdded since\n\n" + ADDED + ONE + ")", "Seen", later, Map.of())).isEmpty();
    }

    @Test
    void manyPicturesNotAtHandAreFoundInTurn() {
        List<String> parts = new ArrayList<>(List.of("\"Look\""));
        StringBuilder saved = new StringBuilder("Look");
        for (int i = 0; i < 30; i++) {
            parts.add(picture("p" + i));
            saved.append("\n\n").append(ADDED).append(url((char) ('a' + i % 6), i + ".png")).append(')');
        }

        assertThat(completed(saved.toString(), "Seen", exchange(String.join(",", parts), "\"Seen\""), Map.of()))
                .contains(saved.toString());
    }

    @Test
    void aPictureAtHandIsNeverShownTwiceForOneThatIsMissing() {
        String saved = CHART + TWO + ")\n\nDone";

        assertThat(SplitChat.completed("Plot", saved, charts("a", "b"), media -> media.id().equals("b") ? TWO : null)
                .map(ChatExchange::response)).contains(saved);
    }

    @Test
    void twoFilesOfTheSameBytesShowBoth() {
        String saved = CHART + TWO + ")\n\n" + CHART + TWO + ")\n\nDone";

        for (Map<String, String> now : List.of(Map.<String, String>of(), Map.of("a", TWO), Map.of("b", TWO),
                Map.of("a", TWO, "b", TWO))) {
            assertThat(SplitChat.completed("Plot", saved, charts("a", "b"), media -> now.get(media.id()))
                    .map(ChatExchange::response)).as("at hand: %s", now.keySet()).contains(saved);
        }
    }

    @Test
    void manyPicturesAlikeKeptSomeBeforeAndSomeNowAddUp() {
        List<String> parts = new ArrayList<>(List.of("\"Look\""));
        for (int i = 0; i < 200; i++) {
            parts.add(picture("p" + i));
        }
        var exchange = exchange(String.join(",", parts), "\"Seen\"");
        String before = written(exchange, i -> i % 2 == 0);
        String after = written(exchange, i -> i % 2 == 0 || i % 3 == 0);
        Map<String, String> now = new java.util.HashMap<>();
        for (int i = 0; i < 200; i += 3) {
            now.put("p" + i, url('a', i + ".png"));
        }

        assertThat(completed(before, "Seen", exchange, now)).contains(after);
        assertThat(completed(after, "Seen", exchange, now)).contains(after);
        assertThat(completed(after, "Seen", exchange, Map.of())).contains(after);
        assertThat(completed(after + "!", "Seen", exchange, now)).isEmpty();
        assertThat(completed(after, "Seen!", exchange, Map.of())).isEmpty();
    }

    @Test
    void aPictureInTheAnswerAloneIsFound() {
        var exchange = exchange("\"Look\"", picture("a"));

        assertThat(SplitChat.completed("Look", "[image not imported]", exchange, media -> ONE)
                .map(ChatExchange::response)).contains(ADDED_BY_CHATGPT + ONE + ")");
        assertThat(SplitChat.completed("Look", ADDED_BY_CHATGPT + ONE + ")", exchange, media -> null)
                .map(ChatExchange::response)).contains(ADDED_BY_CHATGPT + ONE + ")");
    }

    private static String written(ChatGptExport.Exchange exchange, java.util.function.IntPredicate shows) {
        return exchange.render(ChatGptExport.Version.FULL, media -> {
            int i = Integer.parseInt(media.id().substring(1));
            return shows.test(i) ? SplitChat.markdown(media, url('a', i + ".png")) : null;
        }).prompt();
    }

    // ----------------------------------------------------------------

    private static Optional<String> completed(String prompt, String response, ChatGptExport.Exchange exchange,
            Map<String, String> urls) {
        return SplitChat.completed(prompt, response, exchange, media -> urls.get(media.id()))
                .map(ChatExchange::prompt);
    }

    private static String url(char hash, String name) {
        return "/api/attachments/" + String.valueOf(hash).repeat(64) + "/" + name;
    }

    private static String picture(String id) {
        return "{\"content_type\":\"image_asset_pointer\",\"asset_pointer\":\"sediment://" + id + "\"}";
    }

    private static String clip(String id) {
        return "{\"content_type\":\"audio_asset_pointer\",\"asset_pointer\":\"sediment://" + id + "\"}";
    }

    private static ChatGptExport.Exchange exchange(String question, String answer) {
        String conversation = "{\"id\":\"c\",\"current_node\":\"a\",\"mapping\":{"
                + node("q", null, "user", question) + "," + node("a", "q", "assistant", answer) + "}}";
        return ChatGptExport.read(JsonMapper.builder().build().readTree(conversation), ChatGptFiles.NONE).getFirst();
    }

    /** An exchange answered with charts the code drew, with no words between them: they have no marker lines. */
    private static ChatGptExport.Exchange charts(String... ids) {
        List<String> drawn = new ArrayList<>();
        for (String id : ids) {
            drawn.add("{\"message_type\":\"image\",\"image_url\":\"sediment://" + id + "\"}");
        }
        String tool = "\"t\":{\"id\":\"t\",\"parent\":\"q\",\"message\":{\"id\":\"t\",\"author\":{\"role\":\"tool\"},"
                + "\"content\":{\"content_type\":\"execution_output\",\"text\":\"\"},\"metadata\":{\"aggregate_result\":"
                + "{\"messages\":[" + String.join(",", drawn) + "]}}}}";
        String conversation = "{\"id\":\"c\",\"current_node\":\"a\",\"mapping\":{" + node("q", null, "user", "\"Plot\"")
                + "," + tool + "," + node("a", "t", "assistant", "\"Done\"") + "}}";
        return ChatGptExport.read(JsonMapper.builder().build().readTree(conversation), ChatGptFiles.NONE).getFirst();
    }

    private static String node(String id, String parent, String role, String parts) {
        return "\"" + id + "\":{\"id\":\"" + id + "\",\"parent\":" + (parent == null ? null : "\"" + parent + "\"")
                + ",\"message\":{\"id\":\"" + id + "\",\"author\":{\"role\":\"" + role + "\"},\"content\":"
                + "{\"content_type\":\"multimodal_text\",\"parts\":[" + parts + "]}}}";
    }
}

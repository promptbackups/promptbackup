package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** What a chat saved from parts of a split download shows and waits for, and what a later upload makes of it. */
class SplitChatTest {

    private static final String ONE = url('1', "one.png");
    private static final String TWO = url('2', "two.png");
    private static final String VOICE = url('3', "voice.wav");
    private static final String ADDED = "![Picture you added](";
    private static final String SAID = "![Your voice message](";

    @Test
    void theRecordSaysWhatTheChatShowsAndWaitsForAndReadsBack() {
        var exchange = exchange("\"Look\"," + picture("a") + "," + picture("b") + "," + picture("out"), "\"Seen\"");

        SplitChat record = record(exchange, Map.of("a", ONE), "b");

        assertThat(record.shown()).containsExactly(Map.entry("a", ADDED + ONE + ")"));
        assertThat(record.waiting()).containsExactly("b");
        assertThat(SplitChat.read(record.json())).isEqualTo(record);
    }

    @Test
    void whatItWaitedForIsPutInWhereItBelongs() {
        var exchange = exchange("\"Look\"," + clip("a") + "," + clip("b") + "," + clip("c"), "\"Seen\"");
        SplitChat record = record(exchange, Map.of("c", VOICE), "a", "b");

        var filled = with(record, "Look\n\n" + SAID + VOICE + ")", exchange, Map.of("b", TWO), "a", "c");

        assertThat(filled.map(f -> f.after().prompt()))
                .contains("Look\n\n" + SAID + TWO + ")\n\n" + SAID + VOICE + ")");
        assertThat(filled.map(f -> f.then().waiting())).contains(Set.of("a"));
        assertThat(filled.map(f -> f.then().shown().keySet())).contains(Set.of("c", "b"));
    }

    @Test
    void aChatThatHoldsEverythingOfTheUploadStaysAsItIs() {
        var exchange = exchange("\"Look\"," + picture("a") + "," + picture("b"), "\"Seen\"");
        SplitChat record = record(exchange, Map.of("a", ONE, "b", TWO));
        String saved = "Look\n\n" + ADDED + ONE + ")\n\n" + ADDED + TWO + ")";

        for (Map<String, String> fewer : List.of(Map.<String, String>of(), Map.of("a", ONE), Map.of("b", TWO))) {
            var same = with(record, saved, exchange, fewer, "a", "b");
            assertThat(same.map(f -> f.after().prompt())).contains(saved);
            assertThat(same.map(SplitChat.Filled::then)).contains(record);
        }
        // lacking one for another reason than its part not chosen, the upload is of another download
        assertThat(with(record, saved, exchange, Map.of("a", ONE))).isEmpty();
    }

    @Test
    void aFileItNeverWaitedForOrOtherBytesMakeItAnotherChat() {
        var exchange = exchange("\"Look\"," + picture("a") + "," + picture("b"), "\"Seen\"");
        SplitChat record = record(exchange, Map.of("a", ONE)); // b: ChatGPT left it out
        String saved = "Look\n\n" + ADDED + ONE + ")\n\n[image not imported]";

        assertThat(with(record, saved, exchange, Map.of("a", ONE, "b", TWO))).isEmpty();
        assertThat(with(record, saved, exchange, Map.of("a", TWO))).isEmpty();
        assertThat(with(record, saved, exchange, Map.of("a", ONE))).isPresent();
    }

    @Test
    void otherWordsBlankLinesOrLineEndsAreAnotherChat() {
        var exchange = exchange("\"Look\"," + picture("a"), "\"Seen\"");
        SplitChat record = record(exchange, Map.of(), "a");

        for (String prompt : List.of("Look\n\n[image not imported]", "Look\r\n[image not imported]",
                "Look\n[image not imported]\n", " Look\n[image not imported]", "Look")) {
            assertThat(with(record, prompt, exchange, Map.of("a", ONE))).as(prompt).isEmpty();
        }
        assertThat(record.with("Look\n[image not imported]", "Seen ", exchange, m -> ONE, m -> false)).isEmpty();
        assertThat(with(record, "Look\n[image not imported]", exchange, Map.of("a", ONE))).isPresent();
    }

    @Test
    void theRecordOfAnotherTurnWithTheSameWordsDoesNotFit() {
        var earlier = exchange("\"Look\"," + picture("a"), "\"Seen\"");
        var later = exchange("\"Look\"," + picture("gone"), "\"Seen\"");

        assertThat(with(record(earlier, Map.of("a", ONE)), "Look\n\n" + ADDED + ONE + ")", later, Map.of(), "gone"))
                .isEmpty();
    }

    @Test
    void twoFilesOfTheSameBytesAreEachShown() {
        var exchange = exchange("\"Look\"," + picture("a") + "," + picture("b"), "\"Seen\"");
        SplitChat record = record(exchange, Map.of("a", ONE), "b");

        var filled = with(record, "Look\n\n" + ADDED + ONE + ")\n\n[image not imported]", exchange,
                Map.of("b", ONE), "a");

        assertThat(filled.map(f -> f.after().prompt()))
                .contains("Look\n\n" + ADDED + ONE + ")\n\n" + ADDED + ONE + ")");
    }

    @Test
    void manyPicturesAlikeKeptSomeBeforeAndSomeNowAddUp() {
        List<String> parts = new ArrayList<>(List.of("\"Look\""));
        for (int i = 0; i < 200; i++) {
            parts.add(picture("p" + i));
        }
        var exchange = exchange(String.join(",", parts), "\"Seen\"");
        Map<String, String> before = pictures(i -> i % 2 == 0);
        Map<String, String> now = pictures(i -> i % 3 == 0);
        Map<String, String> both = pictures(i -> i % 2 == 0 || i % 3 == 0);
        SplitChat record = record(exchange, before, pictures(i -> i % 2 != 0).keySet().toArray(String[]::new));

        var filled = with(record, written(exchange, before), exchange, now,
                pictures(i -> i % 3 != 0).keySet().toArray(String[]::new));

        assertThat(filled.map(f -> f.after().prompt())).contains(written(exchange, both));
    }

    // ----------------------------------------------------------------

    private static SplitChat record(ChatGptExport.Exchange exchange, Map<String, String> urls, String... notChosen) {
        return SplitChat.of(exchange, media -> urls.get(media.id()),
                media -> List.of(notChosen).contains(media.id()));
    }

    private static Optional<SplitChat.Filled> with(SplitChat record, String prompt, ChatGptExport.Exchange exchange,
            Map<String, String> urls, String... notChosen) {
        return record.with(prompt, "Seen", exchange, media -> urls.get(media.id()),
                media -> List.of(notChosen).contains(media.id()));
    }

    private static Map<String, String> pictures(IntPredicate chosen) {
        Map<String, String> urls = new LinkedHashMap<>();
        for (int i = 0; i < 200; i++) {
            if (chosen.test(i)) {
                urls.put("p" + i, url('a', i + ".png"));
            }
        }
        return urls;
    }

    private static String written(ChatGptExport.Exchange exchange, Map<String, String> urls) {
        return exchange.render(ChatGptExport.Version.FULL, media -> urls.containsKey(media.id())
                ? ChatGptMedia.markdown(media, urls.get(media.id())) : null).prompt();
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

    private static String node(String id, String parent, String role, String parts) {
        return "\"" + id + "\":{\"id\":\"" + id + "\",\"parent\":" + (parent == null ? null : "\"" + parent + "\"")
                + ",\"message\":{\"id\":\"" + id + "\",\"author\":{\"role\":\"" + role + "\"},\"content\":"
                + "{\"content_type\":\"multimodal_text\",\"parts\":[" + parts + "]}}}";
    }
}

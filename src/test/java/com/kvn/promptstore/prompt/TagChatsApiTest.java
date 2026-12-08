package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.tagging.Tagging;

/** Tag selected: tags added to many chats at once, or taken off, as a person editing each one would. */
class TagChatsApiTest extends ApiTestSupport {

    private long chat(String workspace, String prompt, List<String> tags) {
        Map<String, Object> body = new HashMap<>(Map.of("workspace", workspace, "prompt", prompt, "response", "a"));
        body.put("tags", tags);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private long chatIn(String conversationId, String prompt) {
        Map<String, Object> body = new HashMap<>(Map.of("workspace", "alpha", "prompt", prompt, "response", "a",
                "conversationId", conversationId));
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private MvcTestResult tag(List<Long> ids, List<String> add, List<String> remove) {
        return postJson("/api/prompts/tags", Map.of("ids", ids, "add", add, "remove", remove));
    }

    private List<String> tags(long id) {
        return list(get("/api/prompts/{id}", id), "$.tags");
    }

    private static List<Long> longs(List<Object> values) {
        return values.stream().map(v -> ((Number) v).longValue()).toList();
    }

    @Test
    void addsATagToEveryChatThatLacksItAndSaysWhichGotIt() {
        long a = chat("alpha", "first question", List.of("draft"));
        long b = chat("beta", "second question", List.of("sherlock"));

        var result = tag(List.of(a, b), List.of(" Sherlock "), List.of());
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.changed")).isEqualTo(1);
        assertThat(longs(list(result, "$.added.sherlock"))).containsExactly(a);
        assertThat(tags(a)).containsExactly("draft", "sherlock");
        assertThat(tags(b)).containsExactly("sherlock");
    }

    @Test
    void takesATagOffAndSaysWhichLostIt() {
        long a = chat("alpha", "q1", List.of("draft", "kafka"));
        long b = chat("alpha", "q2", List.of("kafka"));

        var result = tag(List.of(a, b), List.of(), List.of("draft"));
        assertThat(readLong(result, "$.changed")).isEqualTo(1);
        assertThat(longs(list(result, "$.removed.draft"))).containsExactly(a);
        assertThat(tags(a)).containsExactly("kafka");
        assertThat(tags(b)).containsExactly("kafka");
    }

    @Test
    void addsAndTakesOffInOneGoAcrossWorkspaces() {
        long a = chat("alpha", "q1", List.of("draft"));
        long b = chat("beta", "q2", List.of("draft", "old"));

        var result = tag(List.of(a, b), List.of("sherlock", "case-12"), List.of("draft"));
        assertThat(readLong(result, "$.changed")).isEqualTo(2);
        assertThat(tags(a)).containsExactly("sherlock", "case-12");
        assertThat(tags(b)).containsExactly("old", "sherlock", "case-12");
        // found by the tag filter and by full-text search, as tags always are
        assertThat(longs(list(get("/api/prompts/search?tags=sherlock"), "$.items[*].id"))).containsExactlyInAnyOrder(a, b);
        assertThat(longs(list(get("/api/prompts/search?q=sherlock"), "$.items[*].id"))).containsExactlyInAnyOrder(a, b);
    }

    @Test
    void changedTagsAreChosenByHandFromNowOnAndUnchangedChatsStayAsTheyWere() {
        long a = chat("alpha", "How do I retry failed Kafka messages in Spring Boot?", List.of());
        long b = chat("alpha", "Kafka consumer lag explained", List.of("sherlock"));
        short before = jdbc.sql("select tagged_version from prompt_entry where id = ?").param(b).query(Short.class).single();

        tag(List.of(a, b), List.of("sherlock"), List.of());

        var row = jdbc.sql("select cardinality(auto_tags) as auto, tagged_version from prompt_entry where id = ?").param(a)
                .query().singleRow();
        assertThat(((Number) row.get("auto")).intValue()).as("the tags it had stay, all of them chosen now").isZero();
        assertThat(((Number) row.get("tagged_version")).shortValue()).isEqualTo(Tagging.CHOSEN);
        assertThat(tags(a)).contains("sherlock");
        assertThat(jdbc.sql("select tagged_version from prompt_entry where id = ?").param(b).query(Short.class).single())
                .as("a chat that already had the tag isn't touched").isEqualTo(before);
    }

    @Test
    void undoIsTheSameCallTheOtherWayRound() {
        long a = chat("alpha", "q1", List.of("draft"));
        long b = chat("alpha", "q2", List.of("sherlock"));
        List<String> beforeA = tags(a);
        List<String> beforeB = tags(b);

        var done = tag(List.of(a, b), List.of("sherlock"), List.of("draft"));
        tag(longs(list(done, "$.added.sherlock")), List.of(), List.of("sherlock"));
        tag(longs(list(done, "$.removed.draft")), List.of("draft"), List.of());

        assertThat(tags(a)).containsExactlyInAnyOrderElementsOf(beforeA);
        assertThat(tags(b)).containsExactlyInAnyOrderElementsOf(beforeB);
    }

    @Test
    void countsTheTagsOfExactlyTheChatsGivenTheMostUsedFirst() {
        long a = chat("alpha", "q1", List.of("draft", "kafka"));
        long b = chat("alpha", "q2", List.of("kafka"));
        chat("alpha", "q3", List.of("other")); // not given

        var summary = postJson("/api/prompts/tags/summary", Map.of("ids", List.of(a, b)));
        assertThat(summary).hasStatusOk();
        assertThat(list(summary, "$[*].tag")).containsExactly("kafka", "draft");
        assertThat(list(summary, "$[*].count")).containsExactly(2, 1);
        assertThat(postJson("/api/prompts/tags/summary", Map.of("ids", List.of()))).hasStatus(400);
        List<Long> many = new ArrayList<>(LongStream.rangeClosed(1, PromptService.MAX_MATCHING + 1).boxed().toList());
        assertThat(postJson("/api/prompts/tags/summary", Map.of("ids", many))).hasStatus(400);
    }

    @Test
    void aWholeConversationIsTaggedFromAnyOfItsChats() {
        long a = chatIn("conv-9", "first question");
        long b = chatIn("conv-9", "second question");
        long other = chat("alpha", "a chat of its own", List.of());

        var result = postJson("/api/prompts/tags", Map.of("ids", List.of(a), "wholeThread", true,
                "add", List.of("case-9"), "remove", List.of()));
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.changed")).isEqualTo(2);
        assertThat(longs(list(result, "$.added.case-9"))).containsExactlyInAnyOrder(a, b);
        assertThat(tags(other)).doesNotContain("case-9");

        var summary = postJson("/api/prompts/tags/summary", Map.of("ids", List.of(b), "wholeThread", true));
        assertThat(list(summary, "$[?(@.tag == 'case-9')].count")).containsExactly(2);
    }

    @Test
    void chatsThatAreGoneAreLeftOut() {
        long a = chat("alpha", "q1", List.of());
        var result = tag(List.of(a, 99_999L), List.of("sherlock"), List.of());
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.changed")).isEqualTo(1);
    }

    @Test
    void saysWhatIsMissingOrTooMuch() {
        long a = chat("alpha", "q1", List.of());
        assertThat(tag(List.of(), List.of("x"), List.of())).hasStatus(400);
        var none = tag(List.of(a), List.of(" "), List.of());
        assertThat(none).hasStatus(400);
        assertThat((String) read(none, "$.detail")).contains("tag");
        var both = tag(List.of(a), List.of("x"), List.of("X"));
        assertThat(both).hasStatus(400);
        assertThat((String) read(both, "$.detail")).contains("\"x\"");
        List<Long> many = new ArrayList<>(LongStream.rangeClosed(1, PromptTagger.MAX_CHATS + 1).boxed().toList());
        var tooMany = tag(many, List.of("x"), List.of());
        assertThat(tooMany).hasStatus(400);
        assertThat((String) read(tooMany, "$.detail")).contains("1,000");
    }
}

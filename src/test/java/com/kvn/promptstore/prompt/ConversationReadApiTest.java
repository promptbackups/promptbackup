package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.support.Text;

/**
 * Reading a whole conversation on one page: its questions and answers word for word, part by part from any of its
 * chats, forward from a question or back from one, and its outline: every question, numbered, to jump to.
 */
class ConversationReadApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String response, String source, String conversationId,
            String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("source", source);
        body.put("conversationId", conversationId);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult part(long id, String params) {
        return get("/api/prompts/{id}/conversation" + params, id);
    }

    private MvcTestResult outline(long id) {
        return get("/api/prompts/{id}/conversation/outline", id);
    }

    private static List<Integer> ids(long... ids) {
        return java.util.Arrays.stream(ids).mapToObj(id -> (int) id).toList();
    }

    /** A conversation of five questions saved out of time order, each answer 400 characters, and two look-alikes. */
    private long[] conversation() {
        long third = backup("alpha", "Question 3", "c".repeat(400), "chatgpt-import", "c1", "2026-12-01T10:20:00Z");
        long first = backup("alpha", "Question 1\n\n  indented", "a".repeat(399) + "😀", "chatgpt-import", "c1",
                "2026-12-01T10:00:00Z");
        long fifth = backup("alpha", "Question 5", "e".repeat(400), "chatgpt-import", "c1", "2026-12-02T09:00:00Z");
        long second = backup("alpha", "Question 2", "b".repeat(400), "chatgpt-import", "c1", "2026-12-01T10:10:00Z");
        long fourth = backup("alpha", "Question 4", "d".repeat(400), "chatgpt-import", "c1", "2026-12-01T10:30:00Z");
        backup("alpha", "Another conversation", "x".repeat(400), "chatgpt-import", "c2", "2026-12-01T10:15:00Z");
        backup("beta", "Same id, another workspace", "y".repeat(400), "chatgpt-import", "c1", "2026-12-01T10:16:00Z");
        return new long[] {first, second, third, fourth, fifth};
    }

    @Test
    void readsTheWholeConversationWordForWordFromAnyOfItsChats() {
        long[] c = conversation();

        var all = part(c[2], "");
        assertThat(all).hasStatusOk();
        assertThat((String) read(all, "$.kind")).isEqualTo("conversation");
        assertThat(readLong(all, "$.questions")).isEqualTo(5);
        assertThat(list(all, "$.items[*].id")).isEqualTo(ids(c));
        assertThat(list(all, "$.items[*].position")).containsExactly(1, 2, 3, 4, 5);
        assertThat(readLong(all, "$.from")).isEqualTo(1);
        assertThat(readLong(all, "$.to")).isEqualTo(5);
        assertThat(value(all, "$.next")).isNull();
        assertThat((String) read(all, "$.items[0].prompt")).isEqualTo("Question 1\n\n  indented");
        assertThat((String) read(all, "$.items[0].response")).isEqualTo("a".repeat(399) + "😀");
        assertThat(list(all, "$.items[*].responseCut")).containsOnly(0);
    }

    @Test
    void aLongConversationComesInPartsThatFollowOnFromOneAnother() {
        long[] c = conversation();

        var first = part(c[4], "?maxChars=1000");
        assertThat(list(first, "$.items[*].position")).containsExactly(1, 2);
        assertThat(readLong(first, "$.next")).isEqualTo(3);
        var second = part(c[4], "?from=3&maxChars=1000");
        assertThat(list(second, "$.items[*].id")).isEqualTo(ids(c[2], c[3]));
        assertThat(readLong(second, "$.next")).isEqualTo(5);
        var last = part(c[4], "?from=5&maxChars=1000");
        assertThat(list(last, "$.items[*].position")).containsExactly(5);
        assertThat(value(last, "$.next")).isNull();
    }

    @Test
    void beforeReadsTheQuestionsJustBeforeOneAsManyAsFitInTheirOrder() {
        long[] c = conversation();

        var middle = part(c[0], "?before=5&maxChars=1000");
        assertThat(middle).hasStatusOk();
        assertThat(list(middle, "$.items[*].id")).isEqualTo(ids(c[2], c[3]));
        assertThat(readLong(middle, "$.from")).isEqualTo(3);
        assertThat(readLong(middle, "$.to")).isEqualTo(4);
        assertThat(readLong(middle, "$.next")).isEqualTo(5);
        var end = part(c[0], "?before=6&maxChars=1000"); // past the last question: the last ones
        assertThat(list(end, "$.items[*].position")).containsExactly(4, 5);
        assertThat(value(end, "$.next")).isNull();
        var start = part(c[0], "?before=2&maxChars=1000");
        assertThat(list(start, "$.items[*].position")).containsExactly(1);
        assertThat(readLong(start, "$.from")).isEqualTo(1);
        assertThat(readLong(start, "$.next")).isEqualTo(2);
        var whole = part(c[0], "?before=6");
        assertThat(list(whole, "$.items[*].position")).containsExactly(1, 2, 3, 4, 5);
    }

    @Test
    void theQuestionJustBeforeIsAlwaysInEvenWhenItAloneIsLongerThanThePart() {
        long first = backup("alpha", "Short", "s".repeat(100), "claude-code-mcp", "long", "2026-12-01T10:00:00Z");
        long big = backup("alpha", "Big", "b".repeat(3_000), "claude-code-mcp", "long", "2026-12-01T10:01:00Z");
        long after = backup("alpha", "After", "t".repeat(100), "claude-code-mcp", "long", "2026-12-01T10:02:00Z");

        var back = part(after, "?before=3&maxChars=1000");
        assertThat(list(back, "$.items[*].id")).isEqualTo(ids(big));
        assertThat((String) read(back, "$.items[0].response")).isEqualTo("b".repeat(997));
        assertThat(readLong(back, "$.items[0].responseCut")).isEqualTo(2_003);
        assertThat(readLong(back, "$.from")).isEqualTo(2);
        var further = part(after, "?before=2&maxChars=1000");
        assertThat(list(further, "$.items[*].id")).isEqualTo(ids(first));
    }

    @Test
    void theOutlineListsEveryQuestionNumberedWithThePlaceOfTheChatItWasAskedFrom() {
        long[] c = conversation();
        mvc.put().uri("/api/prompts/{id}/star", c[1]).exchange();

        var toc = outline(c[3]);
        assertThat(toc).hasStatusOk();
        assertThat(readLong(toc, "$.total")).isEqualTo(5);
        assertThat(readLong(toc, "$.position")).isEqualTo(4);
        assertThat(list(toc, "$.items[*].id")).isEqualTo(ids(c));
        assertThat(list(toc, "$.items[*].position")).containsExactly(1, 2, 3, 4, 5);
        assertThat((String) read(toc, "$.items[0].prompt")).isEqualTo("Question 1\n\n  indented");
        assertThat((String) read(toc, "$.items[0].createdAt")).startsWith("2026-12-01T10:00");
        assertThat((String) read(toc, "$.items[4].createdAt")).startsWith("2026-12-02T09:00");
        assertThat(value(toc, "$.items[0].starredAt")).isNull();
        assertThat((String) read(toc, "$.items[1].starredAt")).isNotBlank();
        assertThat(readLong(outline(c[0]), "$.position")).isEqualTo(1);
    }

    @Test
    void theOutlineHoldsAWholeLongConversationUpToItsLimitAndSaysHowManyThereAre() {
        long ws = readLong(postJson("/api/workspaces", Map.of("name", "long")), "$.id");
        int many = PromptService.CONVERSATION_OUTLINE_MOST + 3;
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, source, conversation_id, created_at)
                select ?, 'Question ' || g, 'Answer ' || g, 'long-' || g, 'chatgpt-import', 'long-chat',
                       timestamptz '2026-11-01 08:00:00+00' + g * interval '1 minute'
                from generate_series(1, ?) g""").params(ws, many).update();
        long last = jdbc.sql("select id from prompt_entry where content_hash = ?").param("long-" + many)
                .query(Long.class).single();

        var toc = outline(last);
        assertThat(readLong(toc, "$.total")).isEqualTo(many);
        assertThat(readLong(toc, "$.position")).isEqualTo(many);
        assertThat((Integer) read(toc, "$.items.length()")).isEqualTo(PromptService.CONVERSATION_OUTLINE_MOST);
        assertThat((Integer) read(toc, "$.items[600].position")).isEqualTo(601); // past the thread bar's reach
        assertThat((String) read(toc, "$.items[600].prompt")).isEqualTo("Question 601");
    }

    @Test
    void aSessionIsReadAndOutlinedLikeAConversationAndAChatAloneIsOneQuestion() {
        long first = backup("alpha", "Session question 1", "One", "copilot-mcp", null, "2026-12-03T08:00:00Z");
        long second = backup("alpha", "Session question 2" + " and more".repeat(40), "Two", "copilot-mcp", null,
                "2026-12-03T08:40:00Z");
        long alone = backup("alpha", "On its own", "Alone", "copilot-mcp", null, "2026-12-03T15:00:00Z");

        var session = part(second, "?before=3");
        assertThat((String) read(session, "$.kind")).isEqualTo("session");
        assertThat(list(session, "$.items[*].id")).isEqualTo(ids(first, second));
        var toc = outline(first);
        assertThat(list(toc, "$.items[*].id")).isEqualTo(ids(first, second));
        assertThat((String) read(toc, "$.items[1].prompt")).startsWith("Session question 2 and more")
                .hasSize(PromptRepository.THREAD_PREVIEW + Text.ELLIPSIS.length()).endsWith(Text.ELLIPSIS);
        assertThat((String) read(part(alone, ""), "$.kind")).isEqualTo("single");
        var single = outline(alone);
        assertThat(readLong(single, "$.total")).isEqualTo(1);
        assertThat(list(single, "$.items[*].id")).isEqualTo(ids(alone));
    }

    @Test
    void readingPastTheEndOrFromAndBeforeTogetherIsRefusedWithAReason() {
        long[] c = conversation();

        var both = part(c[0], "?from=2&before=4");
        assertThat(both).hasStatus(400);
        assertThat((String) read(both, "$.detail")).contains("from", "before");
        for (String before : List.of("1", "7", "-1")) {
            var wrong = part(c[0], "?before=" + before);
            assertThat(wrong).hasStatus(400);
            assertThat((String) read(wrong, "$.detail")).contains("5 questions", "before can be 2 to 6");
        }
        assertThat(part(c[0], "?from=6")).hasStatus(400);
        assertThat(part(999_999, "")).hasStatus(404);
        assertThat(outline(999_999)).hasStatus(404);
    }
}

package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.search.SearchCriteria;

/**
 * Find in this conversation: the exchanges of an open chat's thread (its conversation, or its session) whose question
 * or answer holds every word looked for, in the order they were asked, numbered as in the whole thread, however long.
 */
class ThreadFindApiTest extends ApiTestSupport {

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

    private MvcTestResult find(long id, String q) {
        return get("/api/prompts/{id}/thread/find?q={q}", id, q);
    }

    private static List<Integer> ids(long... ids) {
        return java.util.Arrays.stream(ids).mapToObj(id -> (int) id).toList();
    }

    /** A conversation of four exchanges, another conversation in the same workspace, and the same id elsewhere. */
    private long[] kafkaConversation() {
        long first = backup("alpha", "How do I retry a Kafka consumer?", "Use a retry topic with a backoff.",
                "chatgpt-import", "c1", "2026-12-01T10:00:00Z");
        long second = backup("alpha", "And with a delay?", "Kafka has no delay queue; use a BACKOFF topic per delay.",
                "chatgpt-import", "c1", "2026-12-01T10:05:00Z");
        long third = backup("alpha", "Show the dead-letter part", "Send it to the DLT after the last attempt, at 100% "
                + "of the retries.", "chatgpt-import", "c1", "2026-12-01T10:09:00Z");
        long fourth = backup("alpha", "What about backoff in Kafka Streams?", "Streams retries internally.",
                "chatgpt-import", "c1", "2026-12-01T10:12:00Z");
        backup("alpha", "Kafka backoff, another chat", "Kafka backoff elsewhere", "chatgpt-import", "c2",
                "2026-12-01T10:06:00Z");
        backup("beta", "Kafka backoff, same id in another workspace", "Kafka backoff there", "chatgpt-import", "c1",
                "2026-12-01T10:07:00Z");
        return new long[] {first, second, third, fourth};
    }

    @Test
    void findsTheExchangesOfTheConversationWithEveryWordInTheQuestionOrTheAnswer() {
        long[] c = kafkaConversation();
        mvc.put().uri("/api/prompts/{id}/star", c[3]).exchange();

        var found = find(c[2], "kafka BACKOFF");
        assertThat(found).hasStatusOk();
        assertThat(list(found, "$.terms")).containsExactly("kafka", "BACKOFF");
        assertThat(readLong(found, "$.matches")).isEqualTo(3);
        assertThat(list(found, "$.items[*].id")).isEqualTo(ids(c[0], c[1], c[3]));
        assertThat(list(found, "$.items[*].position")).containsExactly(1, 2, 4);
        assertThat((String) read(found, "$.items[0].prompt")).isEqualTo("How do I retry a Kafka consumer?");
        assertThat((String) read(found, "$.items[0].createdAt")).startsWith("2026-12-01T10:00");
        assertThat(value(found, "$.items[0].starredAt")).isNull();
        assertThat((String) read(found, "$.items[2].starredAt")).isNotBlank();
    }

    @Test
    void theAnswerGivesTheSnippetWithTheWordsMarkedUnlessOnlyTheQuestionHasThem() {
        long[] c = kafkaConversation();

        var found = find(c[0], "kafka backoff");
        assertThat((String) read(found, "$.items[1].snippet"))
                .isEqualTo("[[HL]]Kafka[[/HL]] has no delay queue; use a [[HL]]BACKOFF[[/HL]] topic per delay.");
        assertThat((String) read(found, "$.items[0].snippet")).isEqualTo("Use a retry topic with a [[HL]]backoff[[/HL]].");
        assertThat(value(found, "$.items[2].snippet")).isNull(); // "Streams retries internally." has neither word
        var phrase = find(c[0], "backoff \"backoff topic\"");
        assertThat(list(phrase, "$.items[*].id")).isEqualTo(ids(c[1]));
        assertThat((String) read(phrase, "$.items[0].snippet"))
                .isEqualTo("Kafka has no delay queue; use a [[HL]]BACKOFF topic[[/HL]] per delay."); // a phrase marked whole
    }

    @Test
    void aPhraseInQuotesStaysTogetherAndNothingInAWordIsSpecial() {
        long[] c = kafkaConversation();

        assertThat(list(find(c[0], "backoff topic"), "$.items[*].id")).isEqualTo(ids(c[0], c[1]));
        assertThat(list(find(c[0], "\"backoff topic\""), "$.items[*].id")).isEqualTo(ids(c[1]));
        assertThat(list(find(c[0], "100%"), "$.items[*].id")).isEqualTo(ids(c[2]));
        assertThat(list(find(c[0], "d_t"), "$.items")).isEmpty(); // _ is no wildcard: DLT doesn't match
    }

    @Test
    void theWholeConversationIsSearchedNotOnlyTheTurnsTheBarLoads() {
        long ws = readLong(postJson("/api/workspaces", Map.of("name", "long")), "$.id");
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, source, conversation_id, created_at)
                select ?, 'Question ' || g, case when g in (1, 600) then 'the needle is here' else 'hay ' || g end,
                       'long-' || g, 'chatgpt-import', 'long-chat', timestamptz '2026-11-01 08:00:00+00' + g * interval '1 minute'
                from generate_series(1, 600) g""").param(ws).update();
        long first = jdbc.sql("select id from prompt_entry where content_hash = 'long-1'").query(Long.class).single();
        long last = jdbc.sql("select id from prompt_entry where content_hash = 'long-600'").query(Long.class).single();

        assertThat((Integer) read(get("/api/prompts/{id}/thread", first), "$.items.length()"))
                .isEqualTo(PromptRepository.THREAD_REACH + 1);
        var found = find(first, "needle");
        assertThat(readLong(found, "$.matches")).isEqualTo(2);
        assertThat(list(found, "$.items[*].id")).isEqualTo(ids(first, last));
        assertThat(list(found, "$.items[*].position")).containsExactly(1, 600);
    }

    @Test
    void theListStopsAtItsLimitButCountsEveryMatch() {
        long ws = readLong(postJson("/api/workspaces", Map.of("name", "many")), "$.id");
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, source, conversation_id, created_at)
                select ?, 'Question ' || g, 'the same word ' || g, 'many-' || g, 'chatgpt-import', 'many-chat',
                       timestamptz '2026-11-01 08:00:00+00' + g * interval '1 minute'
                from generate_series(1, ?) g""").params(ws, PromptService.FIND_LIMIT + 5).update();
        long first = jdbc.sql("select id from prompt_entry where content_hash = 'many-1'").query(Long.class).single();

        var found = find(first, "word");
        assertThat(readLong(found, "$.matches")).isEqualTo(PromptService.FIND_LIMIT + 5);
        assertThat(list(found, "$.items")).hasSize(PromptService.FIND_LIMIT);
        assertThat((Integer) read(found, "$.items[0].position")).isEqualTo(1);
    }

    @Test
    void aChatWithoutAConversationIsSearchedWithItsSession() {
        long a = backup("w", "Set up the project", "Done: the parser is in place.", "claude-code-mcp", null,
                "2026-12-01T10:00:00Z");
        long b = backup("w", "Now add tests", "Added tests for the parser.", "claude-code-mcp", null,
                "2026-12-01T10:40:00Z");
        long c = backup("w", "Fix the failing one", "The parser test passes now.", "claude-code-mcp", null,
                "2026-12-01T11:35:00Z");
        backup("w", "Copilot, same time", "parser", "copilot-mcp", null, "2026-12-01T10:30:00Z"); // another tool
        backup("w", "Next morning", "parser again", "claude-code-mcp", null, "2026-12-02T09:00:00Z"); // another session
        backup("w", "From an import", "parser", "claude-code-mcp", "c9", "2026-12-01T10:20:00Z"); // its own conversation

        assertThat(list(find(b, "parser"), "$.items[*].id")).isEqualTo(ids(a, b, c));
        assertThat(list(find(b, "parser tests"), "$.items[*].id")).isEqualTo(ids(b));
    }

    @Test
    void noWordsOrNoMatchFindNothing() {
        long[] c = kafkaConversation();

        var blank = find(c[0], "   ");
        assertThat(blank).hasStatusOk();
        assertThat(list(blank, "$.terms")).isEmpty();
        assertThat(readLong(blank, "$.matches")).isZero();
        assertThat(list(blank, "$.items")).isEmpty();
        assertThat(readLong(get("/api/prompts/{id}/thread/find", c[0]), "$.matches")).isZero();
        var none = find(c[0], "zookeeper");
        assertThat(readLong(none, "$.matches")).isZero();
        assertThat(list(none, "$.items")).isEmpty();
    }

    @Test
    void aChatThatDoesNotExistHasNothingToSearchAndATooLongSearchIsRefused() {
        long[] c = kafkaConversation();

        assertThat(find(999_999, "kafka")).hasStatus(404);
        var tooLong = find(c[0], "a".repeat(SearchCriteria.MAX_QUERY + 1));
        assertThat(tooLong).hasStatus(400);
        assertThat((String) read(tooLong, "$.detail")).contains("too long (2001 characters)", "at most 2000");
    }

    @Test
    void aPictureInAnAnswerFoundIsItsWordsNotItsAddress() {
        String sha = "ef".repeat(32);
        long id = backup("find-pictures", "Draw a kite", "Here is your kite: ![A red kite](/api/attachments/" + sha
                + "/kite.png)", "chatgpt-export", "c-kite", "2026-12-01T10:00:00Z");
        MvcTestResult found = find(id, "red kite");
        assertThat((String) read(found, "$.items[0].snippet"))
                .isEqualTo("Here is your [[HL]]kite[[/HL]]: [A [[HL]]red[[/HL]] [[HL]]kite[[/HL]]]");
    }
}

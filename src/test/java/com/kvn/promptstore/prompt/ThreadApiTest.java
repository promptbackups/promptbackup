package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Threads: the exchanges of one conversation in order, so the follow-up questions are one click away. A conversation
 * is the exchanges with the same conversation id in a workspace; exchanges without one (AI tools that send none)
 * follow their session: the same tool in the same workspace, less than an hour apart.
 */
class ThreadApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String source, String conversationId, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "answer to " + prompt);
        body.put("source", source);
        body.put("conversationId", conversationId);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult thread(long id) {
        return get("/api/prompts/{id}/thread", id);
    }

    @Test
    void aConversationIsItsExchangesInTheOrderTheyWereAsked() {
        long second = backup("alpha", "And with a delay?", "chatgpt-import", "c1", "2026-12-01T10:05:00Z");
        long first = backup("alpha", "How do I retry a Kafka consumer?", "chatgpt-import", "c1", "2026-12-01T10:00:00Z");
        long third = backup("alpha", "Show the dead-letter part", "chatgpt-import", "c1", "2026-12-01T10:09:00Z");
        backup("alpha", "Another chat", "chatgpt-import", "c2", "2026-12-01T10:06:00Z");
        backup("beta", "Same id, other workspace", "chatgpt-import", "c1", "2026-12-01T10:07:00Z");
        mvc.put().uri("/api/prompts/{id}/star", third).exchange();

        var found = thread(second);
        assertThat(found).hasStatusOk();
        assertThat((String) read(found, "$.kind")).isEqualTo("conversation");
        assertThat((String) read(found, "$.conversationId")).isEqualTo("c1");
        assertThat((Integer) read(found, "$.total")).isEqualTo(3);
        assertThat((Integer) read(found, "$.position")).isEqualTo(2);
        assertThat((List<Integer>) read(found, "$.items[*].id")).containsExactly((int) first, (int) second, (int) third);
        assertThat((String) read(found, "$.items[0].prompt")).isEqualTo("How do I retry a Kafka consumer?");
        assertThat((String) read(found, "$.items[2].starredAt")).isNotBlank();
    }

    @Test
    void exchangesWithoutAConversationFollowTheirSession() {
        long a = backup("w", "Set up the project", "claude-code-mcp", null, "2026-12-01T10:00:00Z");
        long b = backup("w", "Now add tests", "claude-code-mcp", null, "2026-12-01T10:40:00Z");
        long c = backup("w", "Fix the failing one", "claude-code-mcp", null, "2026-12-01T11:35:00Z");
        backup("w", "Copilot, same time", "copilot-mcp", null, "2026-12-01T10:30:00Z"); // another tool
        backup("w", "Next morning", "claude-code-mcp", null, "2026-12-02T09:00:00Z"); // more than an hour later
        backup("w", "From an import", "claude-code-mcp", "c9", "2026-12-01T10:20:00Z"); // has its own conversation

        var found = thread(b);
        assertThat((String) read(found, "$.kind")).isEqualTo("session");
        assertThat((Object) read(found, "$.conversationId")).isNull();
        assertThat((List<Integer>) read(found, "$.items[*].id")).containsExactly((int) a, (int) b, (int) c);
        assertThat((Integer) read(found, "$.position")).isEqualTo(2);
    }

    @Test
    void anExchangeOnItsOwnIsAThreadOfOne() {
        long alone = backup("w", "A lone question", "manual", null, "2026-12-01T10:00:00Z");
        backup("w", "Much later", "manual", null, "2026-12-01T15:00:00Z");

        var found = thread(alone);
        assertThat((String) read(found, "$.kind")).isEqualTo("single");
        assertThat((Integer) read(found, "$.total")).isEqualTo(1);
        assertThat((List<Integer>) read(found, "$.items[*].id")).containsExactly((int) alone);
    }

    @Test
    void anExchangeThatDoesNotExistHasNoThread() {
        assertThat(thread(999)).hasStatus(404);
    }

    @Test
    void relatedAnswersLeaveOutTheRestOfTheSameConversation() {
        long source = backup("alpha", "How do I retry a Kafka consumer without blocking?", "chatgpt-import", "c1",
                "2026-12-01T10:00:00Z");
        backup("alpha", "Kafka consumer retry with a delay topic", "chatgpt-import", "c1", "2026-12-01T10:05:00Z");
        long elsewhere = backup("alpha", "Kafka consumer retry with exponential backoff", "chatgpt-import", "c2",
                "2026-12-01T11:00:00Z");

        assertThat((List<Integer>) read(get("/api/prompts/{id}/related", source), "$[*].id"))
                .containsExactly((int) elsewhere);
    }
}

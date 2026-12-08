package com.kvn.promptstore.highlight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * What was marked in a whole conversation, from any of its chats: what "Continue in a new chat" carries over word for
 * word, also from the questions left out of the message. In the conversation's order (the chat asked first first; in a
 * chat, the question's passages before the answer's), each with its chat, so the message can say where it came from.
 */
class ConversationHighlightsApiTest extends ApiTestSupport {

    private long chat(String workspace, String conversation, String prompt, String response, String capturedAt) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("conversationId", conversation);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "gpt-5.5");
        body.put("source", "chatgpt-export");
        body.put("capturedAt", capturedAt);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private long added(long chatId, String field, String quote, int position, String note, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", field);
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("note", note);
        body.put("kind", kind);
        MvcTestResult result = postJson("/api/prompts/" + chatId + "/highlights", body);
        assertThat(result).hasStatus(201);
        return readLong(result, "$.id");
    }

    private MvcTestResult marks(long chatId, String... params) {
        var request = mvc.get().uri("/api/prompts/" + chatId + "/thread/highlights");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return request.exchange();
    }

    private static List<Long> ids(MvcTestResult result) {
        List<Number> ids = list(result, "$.items[*].id");
        return ids.stream().map(Number::longValue).toList();
    }

    @Test
    void aConversationsDecisionsAndOpenQuestionsComeFromAnyOfItsChatsInItsOrder() {
        long first = chat("shop", "rollout", "Should we roll out to every store at once?",
                "No: start with 5% of the stores.", "2026-12-01T09:00:00Z");
        long second = chat("shop", "rollout", "Who owns refunds while it rolls out? Payments or support?",
                "Support, with a payments engineer on call.", "2026-12-01T09:30:00Z");
        long third = chat("shop", "rollout", "When do we go to 25%?", "After a week without errors.",
                "2026-12-01T10:00:00Z");
        long elsewhere = chat("shop", "pricing", "Monthly or yearly plans?", "Both.", "2026-12-01T11:00:00Z");
        // marked in another order than the conversation's
        long later = added(third, "response", "After a week without errors.", 0, null, "decision");
        long open = added(second, "prompt", "Payments or support?", 37, "Ask Dana", "question");
        long plain = added(second, "response", "a payments engineer on call", 14, null, null);
        long start = added(first, "response", "start with 5% of the stores", 4, null, "decision");
        added(elsewhere, "response", "Both.", 0, null, "decision");

        MvcTestResult result = marks(third, "kind", "decision,question");

        assertThat(result).hasStatus(200);
        assertThat(ids(result)).containsExactly(start, open, later);
        assertThat(readLong(result, "$.chats")).isEqualTo(3);
        assertThat((String) read(result, "$.items[1].kind")).isEqualTo("question");
        assertThat((String) read(result, "$.items[1].field")).isEqualTo("prompt");
        assertThat((String) read(result, "$.items[1].note")).isEqualTo("Ask Dana");
        assertThat((String) read(result, "$.items[1].promptPreview"))
                .isEqualTo("Who owns refunds while it rolls out? Payments or support?");
        assertThat((String) read(result, "$.items[1].workspace")).isEqualTo("shop");
        assertThat((String) read(result, "$.items[1].source")).isEqualTo("chatgpt-export");
        assertThat((String) read(result, "$.items[0].promptCreatedAt")).isEqualTo("2026-12-01T09:00:00Z");

        // the same from any chat of it; without a kind, every highlight of it, the plain ones too
        assertThat(ids(marks(first, "kind", "decision,question"))).containsExactly(start, open, later);
        assertThat(ids(marks(second, "kind", "decision"))).containsExactly(start, later);
        MvcTestResult every = marks(second);
        assertThat(ids(every)).containsExactly(start, open, plain, later);
        assertThat(readLong(every, "$.chats")).isEqualTo(3);
    }

    @Test
    void aChatOnItsOwnGivesItsOwnAndAConversationWithNoneGivesNone() {
        long alone = chat("blog", null, "A title for the post?", "Ten lessons from a year of retries.",
                "2026-12-02T09:00:00Z");
        long title = added(alone, "response", "Ten lessons from a year of retries.", 0, null, "decision");
        long quiet = chat("shop", "quiet", "Anything to decide?", "Not yet.", "2026-12-02T10:00:00Z");

        assertThat(ids(marks(alone, "kind", "decision,question"))).containsExactly(title);
        MvcTestResult none = marks(quiet, "kind", "decision,question");
        assertThat(none).hasStatus(200);
        assertThat(ids(none)).isEmpty();
        assertThat(readLong(none, "$.chats")).isZero();
    }

    @Test
    void anUnknownChatIsNotFoundAndAnUnknownKindIsRefused() {
        long id = chat("shop", "rollout", "Q", "A", "2026-12-01T09:00:00Z");

        MvcTestResult missing = marks(999_999);
        assertThat(missing).hasStatus(404);
        assertThat((String) read(missing, "$.detail")).contains("#999999");
        MvcTestResult wrong = marks(id, "kind", "idea");
        assertThat(wrong).hasStatus(400);
        assertThat((String) read(wrong, "$.detail")).contains("\"decision\"", "\"question\"", "idea");
    }
}

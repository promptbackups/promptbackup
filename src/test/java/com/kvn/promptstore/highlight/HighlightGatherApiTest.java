package com.kvn.promptstore.highlight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Every highlight the Highlights list finds, gathered for one note: in the order of their chats (the chat asked first
 * first), and in a chat in the order of its text (the question's before the answer's). Each comes with its chat's
 * question, when it was asked, its AI tool and its conversation's name, so the note can say where it came from.
 */
class HighlightGatherApiTest extends ApiTestSupport {

    private long chat(String workspace, String prompt, String response, String capturedAt) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "gpt-5.5");
        body.put("source", "chatgpt-export");
        body.put("capturedAt", capturedAt);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private long added(long chatId, String field, String quote, int position, String note) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", field);
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("note", note);
        MvcTestResult result = postJson("/api/prompts/" + chatId + "/highlights", body);
        assertThat(result).hasStatus(201);
        return readLong(result, "$.id");
    }

    private MvcTestResult gather(String... params) {
        var request = mvc.get().uri("/api/highlights/gather");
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
    void everyHighlightComesInTheOrderOfItsChatsAndOfTheirText() {
        // asked second, saved first: its id is the lower one
        long later = chat("study", "What is a star connection?",
                "In a star connection each winding joins a line to the neutral point.", "2026-11-02T09:00:00Z");
        long earlier = chat("study", "What is three-phase power?", "Three currents, each a third of a turn apart.",
                "2026-11-01T09:00:00Z");
        long laterEnd = added(later, "response", "the neutral point", 49, "where the zero is");
        long laterQuestion = added(later, "prompt", "star connection", 10, null);
        // starts before the question's passage does: the question still comes first
        long laterStart = added(later, "response", "In a star connection", 0, null);
        long earlierOne = added(earlier, "response", "a third of a turn apart", 22, "120 degrees");

        var all = gather();
        assertThat(all).hasStatusOk();
        assertThat(ids(all)).as("the chat asked first first; in a chat, the question, then the answer by place")
                .containsExactly(earlierOne, laterQuestion, laterStart, laterEnd);
        assertThat(readLong(all, "$.chats")).isEqualTo(2);
        assertThat((String) read(all, "$.items[0].quote")).isEqualTo("a third of a turn apart");
        assertThat((String) read(all, "$.items[0].note")).isEqualTo("120 degrees");
        assertThat((String) read(all, "$.items[0].field")).isEqualTo("response");
        assertThat(readLong(all, "$.items[0].promptId")).isEqualTo(earlier);
        assertThat((String) read(all, "$.items[0].promptPreview")).isEqualTo("What is three-phase power?");
        assertThat((String) read(all, "$.items[0].promptCreatedAt")).isEqualTo("2026-11-01T09:00:00Z");
        assertThat((String) read(all, "$.items[0].source")).isEqualTo("chatgpt-export");
        assertThat((String) read(all, "$.items[0].model")).isEqualTo("gpt-5.5");
        assertThat((String) read(all, "$.items[0].workspace")).isEqualTo("study");
        assertThat((String) read(all, "$.items[1].field")).isEqualTo("prompt");
    }

    @Test
    void eachComesWithItsConversationsName() {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "study");
        body.put("prompt", "Which nodes first?");
        body.put("response", "The workers, one at a time.");
        body.put("conversationId", "k8s-1");
        body.put("conversationTitle", "Kubernetes upgrade");
        long upgrade = readLong(postJson("/api/prompts", body), "$.id");
        long single = chat("study", "Renew the certificate", "Run certbot renew.", "2026-11-03T09:00:00Z");
        added(upgrade, "response", "one at a time", 12, null);
        added(single, "response", "certbot renew", 4, null);

        var all = gather();
        assertThat((String) read(all, "$.items[0].conversationTitle")).isNull();
        assertThat((String) read(all, "$.items[1].conversationTitle")).isEqualTo("Kubernetes upgrade");
        assertThat((String) read(gather("q", "one at a time"), "$.items[0].conversationTitle"))
                .isEqualTo("Kubernetes upgrade");
    }

    @Test
    void theWordsAndTheWorkspaceOfTheListNarrowThemDown() {
        long work = chat("work", "Kafka retries?", "Use a dead letter topic for messages that keep failing.",
                "2026-11-01T09:00:00Z");
        long home = chat("home", "Sourdough?", "Feed the starter twice a day.", "2026-11-02T09:00:00Z");
        long topic = added(work, "response", "dead letter topic", 6, null);
        long failing = added(work, "response", "keep failing", 42, "as we do at WORK");
        long starter = added(home, "response", "Feed the starter", 0, "work in progress");

        assertThat(ids(gather("q", "DEAD letter"))).as("words of the passage, any case").containsExactly(topic);
        assertThat(ids(gather("q", "work"))).as("or of the note").containsExactly(failing, starter);
        long workspace = readLong(get("/api/prompts/{id}", work), "$.workspaceId");
        assertThat(ids(gather("workspaceId", String.valueOf(workspace)))).containsExactly(topic, failing);
        assertThat(ids(gather("workspaceId", String.valueOf(workspace), "q", "work"))).containsExactly(failing);

        var none = gather("q", "nothing like this");
        assertThat(none).hasStatusOk();
        assertThat(ids(none)).isEmpty();
        assertThat(readLong(none, "$.chats")).isZero();
    }

    @Test
    void moreThanOneNoteHoldsAreRefusedWithWhatToDo() {
        long id = chat("study", "Long lecture", "x".repeat(2_000), "2026-11-01T09:00:00Z");
        jdbc.sql("insert into highlight(prompt_id, field, quote, position) "
                + "select ?, 'response', 'x', g from generate_series(1, ?) g")
                .params(id, HighlightService.MOST_GATHERED + 1).update();

        var tooMany = gather();
        assertThat(tooMany).hasStatus(400);
        assertThat((String) read(tooMany, "$.detail")).contains("1,001 highlights").contains("1,000")
                .contains("Add words or pick a workspace")
                // the same words for a note of them and for "Continue in new chat" over the list
                .contains("more than can be gathered at once").doesNotContain("note");

        jdbc.sql("delete from highlight where id = (select max(id) from highlight)").update();
        assertThat(ids(gather())).hasSize(HighlightService.MOST_GATHERED);

        assertThat(gather("q", "x".repeat(10_000))).hasStatus(400);
    }
}

package com.kvn.promptstore.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The conversations list: every conversation once, the way people know their history from an AI tool's sidebar, with
 * its name (or its first question), how many questions it has, the AI tool, when it started and when it was last used.
 * Chats saved without a conversation id are grouped into sessions the way the thread bar groups them: the same AI tool
 * in the same workspace, each less than an hour after the one before.
 */
class ConversationListApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String source, String conversationId, String title,
            String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "answer to " + prompt);
        body.put("source", source);
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private long backupTagged(String prompt, String conversationId, List<String> tags) {
        Map<String, Object> body = new HashMap<>(Map.of("workspace", "w", "prompt", prompt, "response", "a"));
        body.put("conversationId", conversationId);
        body.put("tags", tags);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult conversations(String query) {
        return get("/api/conversations" + query);
    }

    private MvcTestResult find(String q) {
        return get("/api/conversations?q={q}", q);
    }

    private long workspaceOf(long chat) {
        return readLong(get("/api/prompts/{id}", chat), "$.workspaceId");
    }

    private static Instant at(MvcTestResult result, String path) {
        return Instant.parse(read(result, path));
    }

    @Test
    void listsEveryConversationAndSessionOnceTheMostRecentlyUsedFirst() {
        // saved in another order than asked: first and last go by time
        long third = backup("alpha", "Show the dead-letter part", "chatgpt-export", "c1", null,
                "2026-12-01T10:09:00Z");
        backup("alpha", "And with a delay?", "chatgpt-export", "c1", null, "2026-12-01T10:05:00Z");
        long first = backup("alpha", "How do I retry a Kafka consumer?", "chatgpt-export", "c1",
                "Kafka retry strategies", "2026-12-01T10:00:00Z");
        mvc.put().uri("/api/prompts/{id}/star", third).exchange();
        long setUp = backup("alpha", "Set up the project", "claude-code-mcp", null, null, "2026-12-02T09:00:00Z");
        backup("alpha", "Now add tests", "claude-code-mcp", null, null, "2026-12-02T09:40:00Z");
        long fix = backup("alpha", "Fix the failing one", "claude-code-mcp", null, null, "2026-12-02T10:35:00Z");
        long copilot = backup("alpha", "Copilot, the same morning", "copilot-mcp", null, null, "2026-12-02T09:30:00Z");
        long later = backup("alpha", "After lunch", "claude-code-mcp", null, null, "2026-12-02T12:00:00Z");

        var found = conversations("");
        assertThat(found).hasStatusOk();
        assertThat(readLong(found, "$.total")).isEqualTo(4);
        assertThat(list(found, "$.items[*].firstId"))
                .containsExactly((int) later, (int) setUp, (int) copilot, (int) first);
        // the conversation: its name, its first question, its size and its times
        assertThat((String) read(found, "$.items[3].kind")).isEqualTo("conversation");
        assertThat((String) read(found, "$.items[3].title")).isEqualTo("Kafka retry strategies");
        assertThat((String) read(found, "$.items[3].question")).isEqualTo("How do I retry a Kafka consumer?");
        assertThat(readLong(found, "$.items[3].lastId")).isEqualTo(third);
        assertThat((Integer) read(found, "$.items[3].questions")).isEqualTo(3);
        assertThat((Integer) read(found, "$.items[3].starred")).isEqualTo(1);
        assertThat((String) read(found, "$.items[3].source")).isEqualTo("chatgpt-export");
        assertThat((String) read(found, "$.items[3].workspace")).isEqualTo("alpha");
        assertThat(readLong(found, "$.items[3].workspaceId")).isEqualTo(workspaceOf(first));
        assertThat(at(found, "$.items[3].startedAt")).isEqualTo(Instant.parse("2026-12-01T10:00:00Z"));
        assertThat(at(found, "$.items[3].lastAt")).isEqualTo(Instant.parse("2026-12-01T10:09:00Z"));
        // a session: no name, its first question, the same tool each time less than an hour after the one before
        assertThat((String) read(found, "$.items[1].kind")).isEqualTo("session");
        assertThat(value(found, "$.items[1].title")).isNull();
        assertThat((String) read(found, "$.items[1].question")).isEqualTo("Set up the project");
        assertThat(readLong(found, "$.items[1].lastId")).isEqualTo(fix);
        assertThat((Integer) read(found, "$.items[1].questions")).isEqualTo(3);
        assertThat((Integer) read(found, "$.items[1].starred")).isZero();
        assertThat((String) read(found, "$.items[1].source")).isEqualTo("claude-code-mcp");
        assertThat(at(found, "$.items[1].startedAt")).isEqualTo(Instant.parse("2026-12-02T09:00:00Z"));
        assertThat(at(found, "$.items[1].lastAt")).isEqualTo(Instant.parse("2026-12-02T10:35:00Z"));
        // a question on its own, as the thread bar sees it
        assertThat((String) read(found, "$.items[0].kind")).isEqualTo("single");
        assertThat((Integer) read(found, "$.items[0].questions")).isEqualTo(1);
        assertThat(readLong(found, "$.items[0].lastId")).isEqualTo(later);
    }

    @Test
    void anotherToolsChatInBetweenDoesNotJoinTwoSessions() {
        long morning = backup("w", "Morning question", "claude-code-mcp", null, null, "2026-12-02T10:00:00Z");
        long copilot = backup("w", "Copilot in between", "copilot-mcp", null, null, "2026-12-02T10:45:00Z");
        long later = backup("w", "Ninety minutes later", "claude-code-mcp", null, null, "2026-12-02T11:30:00Z");

        var found = conversations("");
        assertThat(list(found, "$.items[*].firstId")).containsExactly((int) later, (int) copilot, (int) morning);
        assertThat(list(found, "$.items[*].questions")).containsExactly(1, 1, 1);
    }

    @Test
    void conversationsAndSessionsStayInTheirWorkspaceAndOneWorkspaceCanBeListedAlone() {
        long alpha = backup("alpha", "Kafka question", "chatgpt-export", "c1", "Kafka", "2026-12-01T10:00:00Z");
        long beta = backup("beta", "Kafka question too", "chatgpt-export", "c1", "Kafka", "2026-12-01T10:01:00Z");
        long alphaSession = backup("alpha", "Set up", "claude-code-mcp", null, null, "2026-12-02T09:00:00Z");
        long betaSession = backup("beta", "Set up too", "claude-code-mcp", null, null, "2026-12-02T09:01:00Z");

        assertThat(list(conversations(""), "$.items[*].firstId"))
                .containsExactly((int) betaSession, (int) alphaSession, (int) beta, (int) alpha);
        var one = conversations("?workspaceId=" + workspaceOf(alpha));
        assertThat(readLong(one, "$.total")).isEqualTo(2);
        assertThat(list(one, "$.items[*].firstId")).containsExactly((int) alphaSession, (int) alpha);
    }

    @Test
    void findsAConversationByEveryWordOfItsNameOrItsFirstQuestionInAnyCase() {
        long kafka = backup("w", "How do I retry a consumer?", "chatgpt-export", "c1", "Kafka retry strategies",
                "2026-12-01T10:00:00Z");
        backup("w", "And with a delay?", "chatgpt-export", "c1", null, "2026-12-01T10:05:00Z");
        long budget = backup("w", "Plan the budget for the trip", "chatgpt-export", "c2", null,
                "2026-12-01T11:00:00Z");
        long project = backup("w", "Set up the Kafka project", "claude-code-mcp", null, null, "2026-12-02T09:00:00Z");

        assertThat(list(find("KAFKA"), "$.items[*].firstId")).containsExactly((int) project, (int) kafka);
        assertThat(list(find("retry consumer"), "$.items[*].firstId")).containsExactly((int) kafka);
        assertThat(list(find("\"kafka project\""), "$.items[*].firstId")).containsExactly((int) project);
        assertThat(list(find("budget"), "$.items[*].firstId")).containsExactly((int) budget);
        var later = find("delay"); // only in a later question
        assertThat(readLong(later, "$.total")).isZero();
        assertThat(list(later, "$.items")).isEmpty();
    }

    @Test
    void sortsByLastUseByStartByNumberOfQuestionsOrByName() {
        long budget = backup("w", "Plan the trip", "chatgpt-export", "c1", "Budget", "2026-12-01T08:00:00Z");
        backup("w", "Cheaper hotels?", "chatgpt-export", "c1", null, "2026-12-03T08:00:00Z");
        long kafka = backup("w", "kafka consumer retries", "chatgpt-export", "c2", null, "2026-12-01T09:00:00Z");
        backup("w", "With a delay?", "chatgpt-export", "c2", null, "2026-12-01T09:05:00Z");
        backup("w", "Dead letters?", "chatgpt-export", "c2", null, "2026-12-01T09:10:00Z");
        long zebra = backup("w", "Draw a zebra", "chatgpt-export", "c3", "Zebra", "2026-12-02T08:00:00Z");

        assertThat(list(conversations(""), "$.items[*].firstId"))
                .containsExactly((int) budget, (int) zebra, (int) kafka);
        assertThat(list(conversations("?sort=recent"), "$.items[*].firstId"))
                .containsExactly((int) budget, (int) zebra, (int) kafka);
        assertThat(list(conversations("?sort=started"), "$.items[*].firstId"))
                .containsExactly((int) zebra, (int) kafka, (int) budget);
        assertThat(list(conversations("?sort=questions"), "$.items[*].firstId"))
                .containsExactly((int) kafka, (int) budget, (int) zebra);
        // by name in any case; one without a name goes by its first question
        assertThat(list(conversations("?sort=name"), "$.items[*].firstId"))
                .containsExactly((int) budget, (int) kafka, (int) zebra);
    }

    @Test
    void theNewestNameOfAConversationIsTheOneShown() {
        backup("w", "First", "chatgpt-export", "c1", "Old name", "2026-12-01T10:00:00Z");
        backup("w", "Second", "chatgpt-export", "c1", "New name", "2026-12-01T10:05:00Z");
        backup("w", "Third", "chatgpt-export", "c1", null, "2026-12-01T10:09:00Z");

        assertThat((String) read(conversations(""), "$.items[0].title")).isEqualTo("New name");
    }

    @Test
    void aDeletedChatLeavesItsConversation() {
        long first = backup("w", "First", "chatgpt-export", "c1", "Kept", "2026-12-01T10:00:00Z");
        long second = backup("w", "Second", "chatgpt-export", "c1", null, "2026-12-01T10:05:00Z");
        assertThat(mvc.delete().uri("/api/prompts/{id}", second).exchange()).hasStatus2xxSuccessful();

        var found = conversations("");
        assertThat((Integer) read(found, "$.items[0].questions")).isEqualTo(1);
        assertThat(readLong(found, "$.items[0].lastId")).isEqualTo(first);
    }

    @Test
    void eachConversationCarriesTheTagsOfItsChatsTheMostUsedFirstAtMostFive() {
        backupTagged("q1", "conv-1", List.of("zookeeper", "retry"));
        backupTagged("q2", "conv-1", List.of("zookeeper"));
        backupTagged("q3", "conv-1", List.of("a1", "a2", "a3", "a4"));

        var list = conversations("");
        // the five most used, then A to Z: the most used is in even though it comes last in A to Z
        assertThat(list(list, "$.items[0].tags")).containsExactly("zookeeper", "a1", "a2", "a3", "a4");
    }

    @Test
    void aConversationWithoutTagsHasAnEmptyList() {
        backupTagged("q1", "conv-2", List.of());
        assertThat(list(conversations(""), "$.items[0].tags")).isEmpty();
    }

    @Test
    void pagesThroughTheListAndKeepsTheTotalPastTheEnd() {
        Instant start = Instant.parse("2026-11-01T10:00:00Z");
        for (int i = 0; i < 25; i++) {
            backup("w", "Question " + i, "manual", null, null, start.plus(Duration.ofHours(2L * i)).toString());
        }

        var page = conversations("?size=10&page=2");
        assertThat(readLong(page, "$.total")).isEqualTo(25);
        assertThat((Integer) read(page, "$.page")).isEqualTo(2);
        assertThat((Integer) read(page, "$.size")).isEqualTo(10);
        assertThat(list(page, "$.items[*].question")).containsExactly("Question 4", "Question 3", "Question 2",
                "Question 1", "Question 0");
        var past = conversations("?size=10&page=7");
        assertThat(readLong(past, "$.total")).isEqualTo(25);
        assertThat(list(past, "$.items")).isEmpty();
    }

    @Test
    void refusesSearchTextThatIsTooLongAndAnOrderItDoesNotKnow() {
        var tooLong = find("x".repeat(2001));
        assertThat(tooLong).hasStatus(400);
        assertThat((String) read(tooLong, "$.detail")).contains("too long (2001 characters)", "at most 2000");
        var unknown = conversations("?sort=size");
        assertThat(unknown).hasStatus(400);
        assertThat((String) read(unknown, "$.detail")).contains("size", "recent", "started", "questions", "name");
    }
}

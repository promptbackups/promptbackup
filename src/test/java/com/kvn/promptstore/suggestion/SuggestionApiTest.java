package com.kvn.promptstore.suggestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Suggestions: changes an AI tool proposes for the person's chats (move them to a workspace, name a conversation,
 * delete chats). A suggestion changes nothing: it waits under Suggestions until the person applies it (leaving out
 * any chats they untick) or dismisses it.
 */
class SuggestionApiTest extends ApiTestSupport {

    private long chat(String workspace, String prompt, String conversationId, String title, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "An answer to: " + prompt);
        body.put("model", "gpt-5");
        body.put("source", "chatgpt-import");
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private long chat(String workspace, String prompt, String at) {
        return chat(workspace, prompt, null, null, at);
    }

    private static Map<String, Object> suggestion(String action, List<Long> ids, String workspace, String name,
            String why) {
        Map<String, Object> body = new HashMap<>();
        body.put("action", action);
        body.put("ids", ids);
        body.put("workspace", workspace);
        body.put("name", name);
        body.put("why", why);
        body.put("source", "claude-code-mcp");
        return body;
    }

    private MvcTestResult suggest(Map<String, Object> body) {
        return postJson("/api/suggestions", body);
    }

    private long suggested(Map<String, Object> body) {
        MvcTestResult result = suggest(body);
        assertThat(result).hasStatusOk();
        return readLong(result, "$.id");
    }

    private MvcTestResult apply(long id, List<Long> except) {
        Map<String, Object> body = new HashMap<>();
        body.put("except", except);
        return postJson("/api/suggestions/" + id + "/apply", body);
    }

    private String workspaceOf(long chat) {
        return read(get("/api/prompts/{id}", chat), "$.workspace");
    }

    private long waiting() {
        return readLong(get("/api/suggestions/summary"), "$.count");
    }

    private static String detail(MvcTestResult result) {
        assertThat(result).hasStatus(400);
        return read(result, "$.detail");
    }

    @Test
    void aMoveWaitsUntilItIsAppliedAndThenMovesTheTickedChats() {
        long first = chat("default", "How do I roll out a Deployment?", "2026-12-01T10:00:00Z");
        long second = chat("default", "What is a Kubernetes Service?", "2026-12-02T10:00:00Z");
        long third = chat("default", "Helm or Kustomize?", "2026-12-03T10:00:00Z");

        MvcTestResult created = suggest(suggestion("move", List.of(first, second, third), "k8s", null,
                "These three are about Kubernetes."));
        assertThat(created).hasStatusOk();
        long id = readLong(created, "$.id");
        assertThat((String) read(created, "$.action")).isEqualTo("move");
        assertThat((Integer) read(created, "$.chats")).isEqualTo(3);
        assertThat((Boolean) read(created, "$.newWorkspace")).isTrue();
        assertThat((Boolean) read(created, "$.duplicate")).isFalse();
        assertThat(workspaceOf(first)).as("a suggestion changes nothing").isEqualTo("default");
        assertThat(waiting()).isEqualTo(1);

        MvcTestResult listed = get("/api/suggestions");
        assertThat(readLong(listed, "$.total")).isEqualTo(1);
        assertThat(readLong(listed, "$.items[0].id")).isEqualTo(id);
        assertThat((String) read(listed, "$.items[0].workspace")).isEqualTo("k8s");
        assertThat(value(listed, "$.items[0].workspaceId")).as("k8s doesn't exist yet").isNull();
        assertThat((String) read(listed, "$.items[0].reason")).isEqualTo("These three are about Kubernetes.");
        assertThat((String) read(listed, "$.items[0].source")).isEqualTo("claude-code-mcp");
        assertThat((Integer) read(listed, "$.items[0].count")).isEqualTo(3);
        assertThat((Integer) read(listed, "$.items[0].missing")).isZero();
        assertThat(JsonIds.of(list(listed, "$.items[0].chats[*].id"))).as("newest first")
                .containsExactly(third, second, first);
        assertThat((String) read(listed, "$.items[0].chats[0].prompt")).isEqualTo("Helm or Kustomize?");
        assertThat((String) read(listed, "$.items[0].chats[0].workspace")).isEqualTo("default");

        MvcTestResult applied = apply(id, List.of(second));
        assertThat(applied).hasStatusOk();
        assertThat((String) read(applied, "$.move.workspace")).isEqualTo("k8s");
        assertThat(JsonIds.of(list(applied, "$.move.moved[*].id"))).containsExactly(first, third);
        assertThat(workspaceOf(first)).isEqualTo("k8s");
        assertThat(workspaceOf(third)).isEqualTo("k8s");
        assertThat(workspaceOf(second)).as("left out by its user").isEqualTo("default");
        assertThat(waiting()).as("applied: no longer waiting").isZero();
        assertThat(apply(id, List.of())).as("applied once").hasStatus(404);
    }

    @Test
    void aMoveToAWorkspaceThatExistsSaysWhichOne() {
        long kafka = readLong(postJson("/api/workspaces", Map.of("name", "Kafka")), "$.id");
        long chat = chat("default", "Kafka retry topics", "2026-12-01T10:00:00Z");

        MvcTestResult created = suggest(suggestion("move", List.of(chat), "kafka", null, null));
        assertThat((Boolean) read(created, "$.newWorkspace")).as("names match in any case").isFalse();
        assertThat((String) read(created, "$.workspace")).as("the workspace's own name").isEqualTo("Kafka");
        assertThat(readLong(get("/api/suggestions"), "$.items[0].workspaceId")).isEqualTo(kafka);
        assertThat((String) read(get("/api/suggestions"), "$.items[0].workspace")).isEqualTo("Kafka");
    }

    @Test
    void aLongSuggestionListsItsNewestHundredChatsAndCountsThemAll() {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            ids.add(chat("default", "Question " + i, String.format("2026-11-01T10:%02d:00Z", i % 60)
                    .replace("T10:", i < 60 ? "T10:" : "T11:")));
        }
        suggested(suggestion("delete", ids, null, null, null));

        MvcTestResult listed = get("/api/suggestions");
        assertThat((Integer) read(listed, "$.items[0].count")).isEqualTo(101);
        assertThat(list(listed, "$.items[0].chats")).hasSize(SuggestionService.CHATS_SHOWN);
        assertThat(readLong(listed, "$.items[0].chats[0].id")).as("the newest first").isEqualTo(ids.getLast());
    }

    @Test
    void aDeleteMovesTheTickedChatsToRecentlyDeleted() {
        long old = chat("default", "test", "2026-12-01T10:00:00Z");
        long keep = chat("default", "hello?", "2026-12-02T10:00:00Z");
        long other = chat("default", "asdf", "2026-12-03T10:00:00Z");
        long id = suggested(suggestion("delete", List.of(old, keep, other), null, null, "Test messages."));
        assertThat(get("/api/prompts/{id}", old)).as("nothing deleted yet").hasStatusOk();

        MvcTestResult applied = apply(id, List.of(keep));
        assertThat(applied).hasStatusOk();
        assertThat(JsonIds.of(list(applied, "$.deleted"))).containsExactlyInAnyOrder(old, other);
        assertThat(get("/api/prompts/{id}", old)).hasStatus(404);
        assertThat(get("/api/prompts/{id}", other)).hasStatus(404);
        assertThat(get("/api/prompts/{id}", keep)).hasStatusOk();
        assertThat(JsonIds.of(list(get("/api/trash"), "$.items[*].id"))).as("they wait in Recently deleted")
                .containsExactlyInAnyOrder(old, other);
    }

    @Test
    void aRenameNamesTheWholeConversationAndSaysItsNameBefore() {
        long first = chat("default", "How do I parse CSV in Python?", "c1", "New chat", "2026-12-01T10:00:00Z");
        long second = chat("default", "And with quoted commas?", "c1", null, "2026-12-01T10:05:00Z");

        long id = suggested(suggestion("rename", List.of(second), null, "  CSV parsing in Python ", null));
        MvcTestResult listed = get("/api/suggestions");
        assertThat((String) read(listed, "$.items[0].title")).isEqualTo("CSV parsing in Python");
        assertThat((String) read(listed, "$.items[0].previousTitle")).isEqualTo("New chat");
        assertThat((Integer) read(listed, "$.items[0].questions")).isEqualTo(2);
        assertThat(readLong(listed, "$.items[0].chats[0].id")).isEqualTo(second);

        MvcTestResult applied = apply(id, null);
        assertThat(applied).hasStatusOk();
        assertThat((String) read(applied, "$.title")).isEqualTo("CSV parsing in Python");
        assertThat((String) read(applied, "$.previousTitle")).isEqualTo("New chat");
        assertThat(readLong(applied, "$.chatId")).isEqualTo(second);
        assertThat((String) read(get("/api/prompts/{id}", first), "$.conversationTitle"))
                .isEqualTo("CSV parsing in Python");
    }

    @Test
    void aSuggestionThatCannotBeDoneIsRefusedWithWhatToDo() {
        long chat = chat("default", "How do I parse CSV?", "2026-12-01T10:00:00Z");
        long named = chat("default", "Kafka retries", "c2", "Kafka", "2026-12-01T11:00:00Z");
        long other = chat("default", "Kafka consumers", "c3", null, "2026-12-01T12:00:00Z");

        assertThat(detail(suggest(suggestion("archive", List.of(chat), null, null, null))))
                .contains("move", "rename", "delete");
        assertThat(detail(suggest(suggestion("delete", List.of(), null, null, null)))).contains("ids");
        assertThat(detail(suggest(suggestion("delete", List.of(chat, 999_998L, 999_999L), null, null, null))))
                .contains("#999998", "#999999");
        List<Long> tooMany = new ArrayList<>(LongStream.rangeClosed(1, 1001).boxed().toList());
        assertThat(detail(suggest(suggestion("delete", tooMany, null, null, null)))).contains("1,000");
        assertThat(detail(suggest(suggestion("move", List.of(chat), " ", null, null)))).contains("workspace");
        assertThat(detail(suggest(suggestion("move", List.of(chat), "DEFAULT", null, null)))).contains("already");
        assertThat(detail(suggest(suggestion("move", List.of(chat), "x".repeat(256), null, null)))).contains("255");
        assertThat(detail(suggest(suggestion("rename", List.of(named, other), null, "Kafka", null))))
                .contains("one conversation");
        assertThat(detail(suggest(suggestion("rename", List.of(other), null, " ", null)))).contains("name");
        assertThat(detail(suggest(suggestion("rename", List.of(other), null, "x".repeat(201), null)))).contains("200");
        assertThat(detail(suggest(suggestion("rename", List.of(chat), null, "CSV", null))))
                .contains("#" + chat, "without a conversation");
        assertThat(detail(suggest(suggestion("rename", List.of(named), null, "Kafka", null)))).contains("already");
        assertThat(detail(suggest(suggestion("delete", List.of(chat), null, null, "y".repeat(1001))))).contains("1,000");
        assertThat(waiting()).isZero();
    }

    @Test
    void theSameSuggestionTwiceWaitsOnceAndOnlySoManyWait() {
        long a = chat("default", "first", "2026-12-01T10:00:00Z");
        long b = chat("default", "second", "2026-12-01T11:00:00Z");
        long id = suggested(suggestion("move", List.of(a, b), "notes", null, "why"));

        MvcTestResult again = suggest(suggestion("move", List.of(b, a), "Notes", null, "other words"));
        assertThat(readLong(again, "$.id")).isEqualTo(id);
        assertThat((Boolean) read(again, "$.duplicate")).isTrue();
        assertThat(waiting()).isEqualTo(1);

        jdbc.sql("insert into suggestion (action, chat_ids) select 'delete', array[?]::bigint[] "
                + "from generate_series(1, 199)").param(a).update();
        assertThat(waiting()).isEqualTo(200);
        assertThat(detail(suggest(suggestion("delete", List.of(b), null, null, null)))).contains("200");
    }

    @Test
    void theListIsInTheOrderTheyCameAndWordsFindThem() {
        long a = chat("default", "Kafka retry topics", "2026-12-01T10:00:00Z");
        long b = chat("default", "CSV in Python", "c1", null, "2026-12-01T11:00:00Z");
        long c = chat("default", "gone soon", "2026-12-01T12:00:00Z");
        long move = suggested(suggestion("move", List.of(a, c), "streaming", null, "About Kafka."));
        long rename = suggested(suggestion("rename", List.of(b), null, "Parsing CSV", null));
        long delete = suggested(suggestion("delete", List.of(c), null, null, "A test."));
        assertThat(mvc.delete().uri("/api/prompts/{id}", c).exchange()).hasStatus(204);

        MvcTestResult all = get("/api/suggestions");
        assertThat(JsonIds.of(list(all, "$.items[*].id"))).containsExactly(move, rename, delete);
        assertThat((Integer) read(all, "$.items[0].count")).isEqualTo(1);
        assertThat((Integer) read(all, "$.items[0].missing")).as("deleted meanwhile").isEqualTo(1);
        assertThat((Integer) read(all, "$.items[2].count")).isZero();
        assertThat(list(all, "$.items[2].chats")).isEmpty();

        assertThat(JsonIds.of(list(get("/api/suggestions?q={q}", "kafka"), "$.items[*].id"))).containsExactly(move);
        assertThat(JsonIds.of(list(get("/api/suggestions?q={q}", "STREAMING"), "$.items[*].id"))).containsExactly(move);
        assertThat(JsonIds.of(list(get("/api/suggestions?q={q}", "parsing csv"), "$.items[*].id")))
                .containsExactly(rename);
        assertThat(readLong(get("/api/suggestions?q={q}", "nothing like it"), "$.total")).isZero();
    }

    @Test
    void dismissingLeavesTheChatsAsTheyAre() {
        long a = chat("default", "first", "2026-12-01T10:00:00Z");
        long b = chat("default", "second", "2026-12-01T11:00:00Z");
        long one = suggested(suggestion("delete", List.of(a), null, null, null));
        long two = suggested(suggestion("delete", List.of(b), null, null, null));
        long three = suggested(suggestion("move", List.of(a, b), "elsewhere", null, null));

        assertThat(mvc.delete().uri("/api/suggestions/{id}", one).exchange()).hasStatus(204);
        assertThat(mvc.delete().uri("/api/suggestions/{id}", one).exchange()).as("again: fine").hasStatus(204);
        assertThat(apply(one, null)).hasStatus(404);
        assertThat(get("/api/prompts/{id}", a)).hasStatusOk();

        MvcTestResult many = postJson("/api/suggestions/dismiss", Map.of("ids", List.of(two, three, 999_999L)));
        assertThat(many).hasStatusOk();
        assertThat((Integer) read(many, "$.dismissed")).isEqualTo(2);
        assertThat(waiting()).isZero();
        assertThat(workspaceOf(a)).isEqualTo("default");
        assertThat(get("/api/prompts/{id}", b)).hasStatusOk();
    }

    @Test
    void applyingNeedsATickedChatThatIsStillThere() {
        long a = chat("default", "first", "2026-12-01T10:00:00Z");
        long id = suggested(suggestion("move", List.of(a), "elsewhere", null, null));

        assertThat(detail(apply(id, List.of(a)))).contains("Tick");
        assertThat(waiting()).as("still waiting").isEqualTo(1);
        assertThat(mvc.delete().uri("/api/prompts/{id}", a).exchange()).hasStatus(204);
        MvcTestResult gone = apply(id, null);
        assertThat(gone).hasStatusOk();
        assertThat(JsonIds.of(list(gone, "$.move.missing"))).containsExactly(a);
    }

    /** JSON numbers come back as Integer or Long: compare them as longs. */
    private static final class JsonIds {
        static List<Long> of(List<Object> values) {
            return values.stream().map(v -> ((Number) v).longValue()).toList();
        }
    }
}

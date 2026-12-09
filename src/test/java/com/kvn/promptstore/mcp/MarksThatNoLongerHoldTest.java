package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * A mark its user said no longer holds (a decision replaced or reversed, an open question answered, a dead end worth
 * trying again) goes to AI tools as history, not as the current state: a chat found or read carries it with
 * {@code outdatedAt}, so the AI doesn't build on it; the project's record (search_highlights) leaves it out unless the
 * AI asks how things changed.
 */
class MarksThatNoLongerHoldTest extends ApiTestSupport {

    static final String ANSWER = "Use Redis for the queue. Then move it to Postgres with SKIP LOCKED. Shard by tenant?";

    @LocalServerPort
    int port;

    McpSyncClient client;
    McpSchema.InitializeResult init;

    long queue;
    long redis;
    long postgres;
    long shard;

    @BeforeEach
    void connectAndSave() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp");
        client = McpClient.sync(transport.build()).requestTimeout(Duration.ofSeconds(30)).build();
        init = client.initialize();
        queue = chat("shop-api", "Where should the job queue live?", ANSWER, "c-1");
        redis = mark(queue, "Use Redis for the queue.", "decision", "Agreed with ops in May");
        postgres = mark(queue, "move it to Postgres with SKIP LOCKED", "decision", null);
        shard = mark(queue, "Shard by tenant?", "question", null);
        noLongerHolds(redis);
        noLongerHolds(shard);
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    private long chat(String workspace, String prompt, String response, String conversationId) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "source", "claude-code-mcp", "conversationId", conversationId)), "$.id");
    }

    private long mark(long chat, String quote, String kind, String note) {
        String response = (String) read(get("/api/prompts/{id}", chat), "$.response");
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", Math.max(0, response.indexOf(quote)));
        body.put("kind", kind);
        body.put("note", note);
        MvcTestResult made = postJson("/api/prompts/" + chat + "/highlights", body);
        assertThat(made).hasStatus(201);
        return readLong(made, "$.id");
    }

    private void noLongerHolds(long mark) {
        assertThat(putJson("/api/highlights/" + mark + "/outdated", Map.of("outdated", true))).hasStatusOk();
    }

    private String call(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(McpSchema.CallToolRequest.builder(tool).arguments(args)
                .build());
        assertThat(result.isError()).as("tool error: %s", result.content()).isNotEqualTo(Boolean.TRUE);
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    @Test
    void aChatFoundOrReadSaysWhichOfItsMarksNoLongerHold() {
        String found = call("search_prompts", Map.of("query", "queue"));
        List<Map<String, Object>> marks = JsonPath.read(found, "$.items[?(@.id == " + queue + ")].marks[*]");
        assertThat(marks).extracting(m -> m.get("quote")).containsExactly("Use Redis for the queue.",
                "move it to Postgres with SKIP LOCKED", "Shard by tenant?"); // in the order of the text
        assertThat(marks.get(0)).containsKey("outdatedAt").containsEntry("note", "Agreed with ops in May");
        assertThat(marks.get(1)).doesNotContainKey("outdatedAt"); // the decision that holds
        assertThat(marks.get(2)).containsKey("outdatedAt").containsEntry("kind", "question");

        String chat = call("get_prompt", Map.of("id", queue));
        assertThat(JsonPath.<String>read(chat, "$.marks[0].outdatedAt")).isNotBlank();
        assertThat(JsonPath.<Map<String, Object>>read(chat, "$.marks[1]")).doesNotContainKey("outdatedAt");
        String conversation = call("get_conversation", Map.of("id", queue));
        assertThat(JsonPath.<List<Object>>read(conversation, "$.items[0].marks[*].outdatedAt")).hasSize(2);

        // said to hold again, it goes as what holds
        assertThat(putJson("/api/highlights/" + redis + "/outdated", Map.of("outdated", false))).hasStatusOk();
        assertThat(JsonPath.<Map<String, Object>>read(call("get_prompt", Map.of("id", queue)), "$.marks[0]"))
                .doesNotContainKey("outdatedAt");
    }

    @Test
    void theProjectsRecordLeavesOutWhatNoLongerHoldsUnlessTheHistoryIsAskedFor() {
        String record = call("search_highlights", Map.of("kind", "decision,question,dead_end"));
        assertThat(JsonPath.<Integer>read(record, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<List<String>>read(record, "$.items[*].quote"))
                .containsExactly("move it to Postgres with SKIP LOCKED");
        assertThat(JsonPath.<Map<String, Object>>read(record, "$.items[0]")).doesNotContainKey("outdatedAt");
        assertThat(JsonPath.<Integer>read(call("search_highlights", Map.of()), "$.total")).isEqualTo(1);

        String history = call("search_highlights", Map.of("kind", "decision,question,dead_end", "outdated", true));
        assertThat(JsonPath.<Integer>read(history, "$.total")).isEqualTo(3);
        assertThat(JsonPath.<List<String>>read(history, "$.items[*].quote")).first() // what holds comes first
                .isEqualTo("move it to Postgres with SKIP LOCKED");
        assertThat(JsonPath.<List<Object>>read(history, "$.items[?(@.outdatedAt)].quote"))
                .containsExactlyInAnyOrder("Use Redis for the queue.", "Shard by tenant?");
        assertThat(JsonPath.<Integer>read(call("search_highlights", Map.of("outdated", false)), "$.total"))
                .isEqualTo(1);
    }

    @Test
    void aSearchGivesWhatStillHoldsBeforeWhatNoLongerHoldsBeforePlainHighlights() {
        long docker = chat("blog", "How do I run postgres in docker?", "docker run -p 5432:5432 postgres", "c-2");
        for (int i = 0; i < 3; i++) {
            mark(docker, "docker " + i, null, null); // plain ones, at the start of the text
        }
        for (int i = 0; i < 4; i++) {
            noLongerHolds(mark(docker, "old " + i, "decision", null)); // at the start too, before what holds
        }
        mark(docker, "5432", "dead_end", "Use the managed one");
        mark(docker, "postgres", "dead_end", null);

        String found = call("search_prompts", Map.of("query", "docker"));
        List<Map<String, Object>> marks = JsonPath.read(found, "$.items[?(@.id == " + docker + ")].marks[*]");
        assertThat(marks).hasSize(PromptBackupTools.MARKS_IN_RESULTS);
        assertThat(marks).extracting(m -> m.get("quote")) // in the order of the text: both that hold, then 3 old
                .containsExactly("old 0", "old 1", "old 2", "5432", "postgres");
        assertThat(marks).filteredOn(m -> m.containsKey("outdatedAt")).hasSize(3);
        assertThat(JsonPath.<List<Integer>>read(found, "$.items[?(@.id == " + docker + ")].marksMore"))
                .containsExactly(4);
    }

    @Test
    void theToolsTellTheAiThatAMarkThatNoLongerHoldsIsHistory() {
        Map<String, McpSchema.Tool> tools = new HashMap<>();
        client.listTools().tools().forEach(t -> tools.put(t.name(), t));
        for (String name : List.of("search_prompts", "get_prompt", "get_conversation")) {
            assertThat(tools.get(name).description()).as(name).contains("outdatedAt", "no longer holds",
                    "don't build on it");
        }
        McpSchema.Tool highlights = tools.get("search_highlights");
        assertThat(highlights.description()).contains("no longer hold", "outdated");
        assertThat(JsonPath.<Map<String, Object>>read(highlights.inputSchema(), "$.properties"))
                .containsKey("outdated");
        assertThat(init.instructions()).contains("outdatedAt", "no longer holds");
    }
}

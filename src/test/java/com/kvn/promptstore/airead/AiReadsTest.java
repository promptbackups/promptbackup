package com.kvn.promptstore.airead;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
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
 * What AI tools read, as their user sees it: each time an AI tool connected over MCP searches or reads chats, notes,
 * marks or workspaces, the list says when, which tool (by the name it gives when it connects), what it asked and which
 * chats and notes it was given. Saving and changing are not reads; a read that is refused gives nothing, so it is not
 * there either. The list keeps 30 days, can be searched and can be cleared.
 */
class AiReadsTest extends ApiTestSupport {

    static final String CLAUDE_CODE = "claude-cli/2.1.331 (external, cli)";

    @LocalServerPort
    int port;

    McpSyncClient client;

    long first;
    long second;
    long third;
    long docker;
    long note;

    @BeforeEach
    void connectAndSave() {
        client = connect(CLAUDE_CODE);
        first = chat("shop-api", "How do I retry kafka consumers?",
                "Use a dead letter topic.\n\n```java\nconsumer.retry(kafka);\n```\n", "c-1", "Payment retries");
        second = chat("shop-api", "And the kafka backoff?", "Exponential, capped at a minute.", "c-1", null);
        third = chat("shop-api", "Is kafka ordering per key?", "Per partition, so per key.", "c-2", null);
        docker = chat("blog", "How do I run postgres in docker?", "docker run -p 5432:5432 postgres", "c-3", null);
        note = readLong(postJson("/api/notes", Map.of("workspace", "shop-api", "notebook", "Ops", "title",
                "kafka runbook", "content", "Restart the consumers one at a time.")), "$.id");
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    /** An AI tool connected over /mcp that calls itself {@code userAgent} (null: what Java's HTTP client says). */
    private McpSyncClient connect(String userAgent) {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp");
        if (userAgent != null) {
            transport.addHttpRequestCustomizer((request, method, uri, body, context) -> request.setHeader("User-Agent",
                    userAgent));
        }
        McpSyncClient connected = McpClient.sync(transport.build()).requestTimeout(Duration.ofSeconds(30)).build();
        connected.initialize();
        return connected;
    }

    private long chat(String workspace, String prompt, String response, String conversationId, String title) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("source", "chatgpt-export");
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private static String call(McpSyncClient by, String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = by.callTool(McpSchema.CallToolRequest.builder(tool).arguments(args).build());
        assertThat(result.isError()).as("tool error: %s", result.content()).isNotEqualTo(Boolean.TRUE);
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private String call(String tool, Map<String, Object> args) {
        return call(client, tool, args);
    }

    private void refused(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(args).build());
        assertThat(result.isError()).as("expected %s to be refused", tool).isTrue();
    }

    private MvcTestResult reads() {
        MvcTestResult reads = get("/api/ai-reads?size=50");
        assertThat(reads).hasStatusOk();
        return reads;
    }

    private static List<Long> ids(String json, String path) {
        return JsonPath.<List<Number>>read(json, path).stream().map(Number::longValue).toList();
    }

    private static List<Long> ids(MvcTestResult result, String path) {
        return JsonPath.<List<Number>>read(body(result), path).stream().map(Number::longValue).toList();
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aSearchIsListedWithTheToolWhatItAskedAndTheChatsItWasGiven() {
        String found = call("search_prompts", Map.of("query", "kafka", "workspace", "shop-api", "limit", 2));
        List<Long> given = ids(found, "$.items[*].id");
        assertThat(given).hasSize(2);

        MvcTestResult reads = reads();
        assertThat(readLong(reads, "$.total")).isEqualTo(1);
        assertThat(value(reads, "$.keepDays")).isEqualTo(30);
        assertThat(value(reads, "$.items[0].tool")).isEqualTo("search_prompts");
        assertThat(value(reads, "$.items[0].client")).isEqualTo("Claude Code");
        assertThat(value(reads, "$.items[0].userAgent")).isEqualTo(CLAUDE_CODE);
        assertThat(value(reads, "$.items[0].asked")).isEqualTo(Map.of("query", "kafka", "workspace", "shop-api",
                "limit", 2));
        assertThat(value(reads, "$.items[0].found")).isEqualTo(3);
        assertThat(value(reads, "$.items[0].given")).isEqualTo(2);
        assertThat(value(reads, "$.items[0].gone")).isEqualTo(0);
        assertThat(value(reads, "$.items[0].readAt")).isNotNull();
        assertThat(ids(reads, "$.items[0].chats[*].id")).isEqualTo(given); // in the order the tool was given them
        assertThat(list(reads, "$.items[0].chats[*].workspace")).containsOnly("shop-api");
        assertThat(list(reads, "$.items[0].notes")).isEmpty();
    }

    @Test
    void aChatIsShownByItsConversationsNameAndItsQuestion() {
        call("get_prompt", Map.of("id", second));

        MvcTestResult reads = reads();
        assertThat(ids(reads, "$.items[0].chats[*].id")).containsExactly(second);
        assertThat(value(reads, "$.items[0].chats[0].title")).isEqualTo("Payment retries");
        assertThat(value(reads, "$.items[0].chats[0].question")).isEqualTo("And the kafka backoff?");
        assertThat(value(reads, "$.items[0].chats[0].workspace")).isEqualTo("shop-api");
    }

    @Test
    void everyToolThatReadsIsListedTheNewestFirst() {
        Map<String, Object> mark = new HashMap<>();
        mark.put("field", "response");
        mark.put("quote", "Use a dead letter topic.");
        mark.put("prefix", "");
        mark.put("suffix", "");
        mark.put("position", 0);
        mark.put("kind", "decision");
        assertThat(postJson("/api/prompts/" + first + "/highlights", mark)).hasStatus(201);
        mark.put("quote", "consumer.retry(kafka);");
        mark.put("position", 34);
        mark.put("kind", "dead_end");
        assertThat(postJson("/api/prompts/" + first + "/highlights", mark)).hasStatus(201); // two marks, one chat

        call("search_prompts", Map.of("query", "kafka"));
        call("search_code", Map.of("query", "retry"));
        call("search_highlights", Map.of("kind", "decision,question,dead_end"));
        call("search_notes", Map.of("query", "runbook"));
        String conversations = call("list_conversations", Map.of("workspace", "shop-api"));
        call("get_prompt", Map.of("id", third));
        call("get_conversation", Map.of("id", second));
        call("get_note", Map.of("id", note));
        call("list_workspaces", Map.of());
        String notebooks = call("list_notebooks", Map.of("workspace", "shop-api"));

        MvcTestResult reads = reads();
        assertThat(list(reads, "$.items[*].tool")).containsExactly("list_notebooks", "list_workspaces", "get_note",
                "get_conversation", "get_prompt", "list_conversations", "search_notes", "search_highlights",
                "search_code", "search_prompts");
        assertThat(list(reads, "$.items[*].client")).containsOnly("Claude Code");
        assertThat(value(reads, "$.items[0].found")).isEqualTo(JsonPath.<List<?>>read(notebooks, "$").size());
        assertThat(value(reads, "$.items[0].asked")).isEqualTo(Map.of("workspace", "shop-api"));
        assertThat(value(reads, "$.items[1].found")).isEqualTo(2); // shop-api and blog: their names and counts
        assertThat(list(reads, "$.items[1].chats")).isEmpty();
        assertThat(ids(reads, "$.items[2].notes[*].id")).containsExactly(note);
        assertThat(value(reads, "$.items[2].notes[0].title")).isEqualTo("kafka runbook");
        assertThat(value(reads, "$.items[2].notes[0].workspace")).isEqualTo("shop-api");
        assertThat(ids(reads, "$.items[3].chats[*].id")).containsExactly(first, second); // the whole conversation
        assertThat(value(reads, "$.items[3].found")).isEqualTo(2);
        assertThat(ids(reads, "$.items[4].chats[*].id")).containsExactly(third);
        assertThat(ids(reads, "$.items[5].chats[*].id")).isEqualTo(ids(conversations, "$.items[*].id"));
        assertThat(ids(reads, "$.items[6].notes[*].id")).containsExactly(note);
        assertThat(ids(reads, "$.items[7].chats[*].id")).containsExactly(first); // its two marks: the chat once
        assertThat(value(reads, "$.items[7].found")).isEqualTo(2);
        assertThat(value(reads, "$.items[7].given")).isEqualTo(1);
        assertThat(value(reads, "$.items[7].asked")).isEqualTo(Map.of("kind", "decision,question,dead_end"));
        assertThat(ids(reads, "$.items[8].chats[*].id")).containsExactly(first);
        assertThat(ids(reads, "$.items[9].chats[*].id")).containsExactlyInAnyOrder(first, second, third);
    }

    @Test
    void savingAndChangingAreNotReads() {
        call("backup_prompt", Map.of("workspace", "shop-api", "prompt", "One more?", "response", "Yes."));
        call("save_note", Map.of("workspace", "shop-api", "content", "Remember the backoff cap."));
        call("star_prompt", Map.of("id", first));
        call("set_reminder", Map.of("id", first, "days", 1));
        call("suggest_change", Map.of("action", "delete", "ids", List.of(docker), "why", "An old test."));
        call("promote_prompt_to_note", Map.of("id", second));

        assertThat(readLong(reads(), "$.total")).isZero();
    }

    @Test
    void aReadThatIsRefusedGaveNothingSoItIsNotListed() {
        long blog = readLong(get("/api/prompts/{id}", docker), "$.workspaceId");
        assertThat(mvc.put().uri("/api/workspaces/{id}/ai-hidden", blog).exchange()).hasStatusOk();

        refused("get_prompt", Map.of("id", docker));
        refused("get_conversation", Map.of("id", docker));
        refused("get_prompt", Map.of("id", 999_999));
        refused("get_note", Map.of("id", 999_999));
        assertThat(readLong(reads(), "$.total")).isZero();

        call("search_prompts", Map.of("query", "docker")); // a search that found nothing: what it asked is listed
        MvcTestResult reads = reads();
        assertThat(readLong(reads, "$.total")).isEqualTo(1);
        assertThat(value(reads, "$.items[0].found")).isEqualTo(0);
        assertThat(value(reads, "$.items[0].given")).isEqualTo(0);
        assertThat(list(reads, "$.items[0].chats")).isEmpty();

        // the hidden workspace by its name: for the AI tool it isn't there, so its search found nothing
        call("search_code", Map.of("query", "docker", "workspace", "blog"));
        call("list_conversations", Map.of("workspace", "blog"));
        reads = reads();
        assertThat(list(reads, "$.items[*].tool")).containsExactly("list_conversations", "search_code",
                "search_prompts");
        assertThat(list(reads, "$.items[*].found")).containsExactly(0, 0, 0);
        assertThat(value(reads, "$.items[1].asked")).isEqualTo(Map.of("query", "docker", "workspace", "blog"));
    }

    @Test
    void howAToolCallsItselfIsKeptShort() {
        String long_ = "claude-cli/2.1.331 (" + "x".repeat(400) + ")";
        try (McpSyncClient talkative = connect(long_)) {
            call(talkative, "list_workspaces", Map.of());
        }
        MvcTestResult reads = reads();
        assertThat((String) value(reads, "$.items[0].userAgent")).hasSize(AiReadService.MAX_USER_AGENT + 1)
                .startsWith("claude-cli/2.1.331 (xxx").endsWith("…");
        assertThat(value(reads, "$.items[0].client")).isEqualTo("Claude Code");
    }

    @Test
    void aReadThatCannotBeNotedDownStillAnswersTheAiTool() {
        jdbc.sql("alter table ai_read rename to ai_read_away").update();
        try {
            assertThat(call("get_prompt", Map.of("id", first))).contains("How do I retry kafka consumers?");
            assertThat(call("search_prompts", Map.of("query", "kafka"))).contains("\"total\":3");
        } finally {
            jdbc.sql("alter table ai_read_away rename to ai_read").update();
        }
        assertThat(readLong(reads(), "$.total")).isZero();
    }

    @Test
    void aToolThatDoesNotSayWhatItIsHasNoName() {
        try (McpSyncClient unnamed = connect(null)) {
            call(unnamed, "list_workspaces", Map.of());
        }
        MvcTestResult reads = reads();
        assertThat(value(reads, "$.items[0].client")).isNull();
        assertThat((String) value(reads, "$.items[0].userAgent")).startsWith("Java-http-client");
    }

    @Test
    @SuppressWarnings("deprecation") // the SSE client, deprecated with its transport (see SseMcpServerConfig)
    void overSseTheToolIsNamedToo() {
        var transport = HttpClientSseClientTransport.builder("http://localhost:" + port).sseEndpoint("/sse")
                .addHttpRequestCustomizer((request, method, uri, body, context) -> request.setHeader("User-Agent",
                        "Visual Studio Code/1.107.0"))
                .build();
        try (McpSyncClient sse = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build()) {
            sse.initialize();
            call(sse, "get_prompt", Map.of("id", first));
        }
        MvcTestResult reads = reads();
        assertThat(value(reads, "$.items[0].tool")).isEqualTo("get_prompt");
        assertThat(value(reads, "$.items[0].client")).isEqualTo("VS Code");
        assertThat(ids(reads, "$.items[0].chats[*].id")).containsExactly(first);
    }

    @Test
    void theToolsAskTheAiToolForNothingMore() {
        Map<String, McpSchema.Tool> tools = new HashMap<>();
        client.listTools().tools().forEach(t -> tools.put(t.name(), t));
        assertThat(properties(tools.get("search_prompts")))
                .containsExactlyInAnyOrder("query", "workspace", "mode", "scope", "limit", "starred", "source");
        assertThat(properties(tools.get("get_prompt"))).containsExactly("id");
        assertThat(properties(tools.get("list_workspaces"))).isEmpty();
    }

    /** The names of what a tool asks for. */
    private static List<String> properties(McpSchema.Tool tool) {
        return tool.inputSchema().get("properties") instanceof Map<?, ?> named
                ? named.keySet().stream().map(String::valueOf).toList() : List.of();
    }

    @Test
    void theListFindsReadsByWhatWasAskedTheToolOrTheWorkspace() {
        call("search_prompts", Map.of("query", "kafka", "workspace", "shop-api"));
        try (McpSyncClient copilot = connect("GitHub-Copilot/1.380.0")) {
            call(copilot, "search_code", Map.of("query", "docker"));
        }

        assertThat(readLong(get("/api/ai-reads?q=kafka"), "$.total")).isEqualTo(1);
        assertThat(readLong(get("/api/ai-reads?q=Claude code"), "$.total")).isEqualTo(1);
        assertThat(readLong(get("/api/ai-reads?q=COPILOT docker"), "$.total")).isEqualTo(1);
        assertThat(value(get("/api/ai-reads?q=copilot"), "$.items[0].tool")).isEqualTo("search_code");
        assertThat(readLong(get("/api/ai-reads?q=shop-api"), "$.total")).isEqualTo(1);
        assertThat(readLong(get("/api/ai-reads?q=kafka docker"), "$.total")).isZero();
        assertThat(readLong(get("/api/ai-reads"), "$.total")).isEqualTo(2);
    }

    @Test
    void theListComesInPages() {
        call("get_prompt", Map.of("id", first));
        call("get_prompt", Map.of("id", second));
        call("get_prompt", Map.of("id", third));

        MvcTestResult page = get("/api/ai-reads?size=2&page=1");
        assertThat(readLong(page, "$.total")).isEqualTo(3);
        assertThat(ids(page, "$.items[*].chats[0].id")).containsExactly(first);
        // like the other lists: no size or a size of none is the usual page, a page before the first is the first
        assertThat(list(get("/api/ai-reads?size=0"), "$.items")).hasSize(3);
        assertThat(ids(get("/api/ai-reads?page=-1&size=1"), "$.items[*].chats[0].id")).containsExactly(third);
        assertThat(list(get("/api/ai-reads?size=1000"), "$.items")).hasSize(3);
    }

    @Test
    void aChatDeletedSinceIsCountedButNotShown() {
        call("search_prompts", Map.of("query", "kafka", "workspace", "shop-api"));
        assertThat(mvc.delete().uri("/api/prompts/{id}", third).exchange()).hasStatus(204);

        MvcTestResult reads = reads();
        assertThat(value(reads, "$.items[0].given")).isEqualTo(3);
        assertThat(ids(reads, "$.items[0].chats[*].id")).containsExactlyInAnyOrder(first, second);
        assertThat(value(reads, "$.items[0].gone")).isEqualTo(1);
    }

    @Test
    void whatWasAskedIsKeptShort() {
        call("search_prompts", Map.of("query", "kafka ".repeat(250)));

        String asked = (String) value(reads(), "$.items[0].asked.query");
        assertThat(asked).hasSize(AiReadService.MAX_ASKED + 1).startsWith("kafka kafka").endsWith("…");
    }

    @Test
    void theListCanBeCleared() {
        call("get_prompt", Map.of("id", first));
        call("list_workspaces", Map.of());
        assertThat(readLong(get("/api/ai-reads/summary"), "$.count")).isEqualTo(2);
        assertThat(value(get("/api/ai-reads/summary"), "$.keepDays")).isEqualTo(30);

        MvcTestResult cleared = mvc.delete().uri("/api/ai-reads").exchange();
        assertThat(cleared).hasStatusOk();
        assertThat(readLong(cleared, "$.cleared")).isEqualTo(2);
        assertThat(readLong(reads(), "$.total")).isZero();
        assertThat(readLong(get("/api/ai-reads/summary"), "$.count")).isZero();
    }

    @Test
    void readsOlderThanThirtyDaysGoAndTheListNeverGrowsPastItsCap() {
        call("get_prompt", Map.of("id", first));
        call("get_prompt", Map.of("id", second));
        call("get_prompt", Map.of("id", third));
        jdbc.sql("update ai_read set read_at = now() - interval '31 days' where id = (select min(id) from ai_read)")
                .update();
        jdbc.sql("update ai_read set read_at = now() - interval '29 days' where id = (select min(id) + 1 from ai_read)")
                .update(); // still within the 30 days: it stays

        assertThat(getBean(AiReadService.class).prune()).isEqualTo(1);
        assertThat(ids(reads(), "$.items[*].chats[0].id")).containsExactly(third, second);

        assertThat(getBean(AiReadRepository.class).keepNewest(1)).isEqualTo(1);
        assertThat(ids(reads(), "$.items[*].chats[0].id")).containsExactly(third);
    }
}

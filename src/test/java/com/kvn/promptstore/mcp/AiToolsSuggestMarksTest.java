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
 * An AI tool keeps its user's record current by suggesting marks over MCP: what the user settled, left open or ruled
 * out in a chat (suggest_change action mark), and which marks no longer hold (action outdated, by the ids its marks
 * carry). Nothing is marked until the user applies the suggestion in PromptBackup.
 */
class AiToolsSuggestMarksTest extends ApiTestSupport {

    static final String ANSWER = "We weighed RabbitMQ and Kafka. **Use Kafka** with one partition per merchant. "
            + "Is a DLQ needed?";

    @LocalServerPort
    int port;

    McpSyncClient client;
    McpSchema.InitializeResult init;

    long retries;

    @BeforeEach
    void connectAndSave() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp");
        client = McpClient.sync(transport.build()).requestTimeout(Duration.ofSeconds(30)).build();
        init = client.initialize();
        retries = chat("shop-api", "Which queue for payment retries?", ANSWER);
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    private long chat(String workspace, String prompt, String response) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "source", "claude-code-mcp")), "$.id");
    }

    private long mark(long chat, String quote, int position, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("kind", kind);
        MvcTestResult made = postJson("/api/prompts/" + chat + "/highlights", body);
        assertThat(made).hasStatus(201);
        return readLong(made, "$.id");
    }

    private McpSchema.CallToolResult result(Map<String, Object> args) {
        return client.callTool(McpSchema.CallToolRequest.builder("suggest_change").arguments(args).build());
    }

    private String call(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(McpSchema.CallToolRequest.builder(tool).arguments(args)
                .build());
        assertThat(result.isError()).as("tool error: %s", result.content()).isNotEqualTo(Boolean.TRUE);
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private String toolError(Map<String, Object> args) {
        McpSchema.CallToolResult result = result(args);
        assertThat(result.isError()).as("expected a tool error").isTrue();
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    @Test
    void aToolSuggestsAMarkAndItWaitsForTheUser() {
        String said = call("suggest_change", Map.of("action", "mark", "ids", List.of(retries), "kind", "decision",
                "quote", "**Use Kafka** with one partition per merchant.", "note", "Ordering per merchant",
                "why", "You settled the retry queue.", "source", "claude-code-mcp"));
        assertThat(said).startsWith("Suggested #1: mark “**Use Kafka** with one partition per merchant.” as a "
                + "decision in the answer of chat #" + retries + ". Nothing has changed: the user applies or dismisses "
                + "it under Suggestions in PromptBackup (http://localhost:");
        assertThat(said).endsWith("/?view=suggestions).");
        assertThat(list(get("/api/prompts/{id}/highlights", retries), "$")).isEmpty();
        MvcTestResult listed = get("/api/suggestions");
        assertThat((String) read(listed, "$.items[0].action")).isEqualTo("mark");
        assertThat((String) read(listed, "$.items[0].note")).isEqualTo("Ordering per merchant");
        assertThat((String) read(listed, "$.items[0].source")).isEqualTo("claude-code-mcp");

        assertThat(call("suggest_change", Map.of("action", "mark", "ids", List.of(retries), "kind", "decision",
                "quote", "**Use Kafka** with one partition per merchant."))).startsWith("Already suggested as #1");
        assertThat(toolError(Map.of("action", "mark", "ids", List.of(retries), "kind", "decision", "quote",
                "Use Kafka everywhere"))).contains("Those words are not in chat #" + retries);
    }

    @Test
    void aChatsMarksCarryTheIdsToSayTheyNoLongerHold() {
        long rabbit = mark(retries, "We weighed RabbitMQ and Kafka.", 0, "decision");
        long dlq = mark(retries, "Is a DLQ needed?", 74, "question");
        String chat = call("get_prompt", Map.of("id", retries));
        assertThat(JsonPath.<List<Integer>>read(chat, "$.marks[*].id")).containsExactly((int) rabbit, (int) dlq);
        String found = call("search_prompts", Map.of("query", "retries"));
        assertThat(JsonPath.<List<Integer>>read(found, "$.items[0].marks[*].id")).containsExactly((int) rabbit,
                (int) dlq);

        assertThat(call("suggest_change", Map.of("action", "outdated", "marks", List.of(rabbit),
                "why", "You moved the retry queue to Kafka today."))).startsWith("Suggested #1: say that 1 decision "
                        + "no longer holds. Nothing has changed");
        assertThat(call("suggest_change", Map.of("action", "outdated", "marks", List.of(dlq))))
                .startsWith("Suggested #2: say that 1 open question was answered.");
        assertThat(call("suggest_change", Map.of("action", "outdated", "marks", List.of(dlq, rabbit))))
                .startsWith("Suggested #3: say that 2 marks no longer hold (1 decision and 1 open question).");
        assertThat(value(get("/api/prompts/{id}/highlights", retries), "$[0].outdatedAt")).isNull();
        assertThat(toolError(Map.of("action", "outdated", "marks", List.of(999_999))))
                .contains("There is no mark #999999");
    }

    @Test
    void marksOfAWorkspaceHiddenFromAiToolsAreNotThereForSuggestions() {
        long health = chat("health", "Which painkiller?", "Take ibuprofen with food. Is it safe daily?");
        long dose = mark(health, "Take ibuprofen with food.", 0, "decision");
        long workspace = readLong(get("/api/prompts/{id}", health), "$.workspaceId");
        assertThat(mvc.put().uri("/api/workspaces/{id}/ai-hidden", workspace).exchange()).hasStatusOk();

        assertThat(toolError(Map.of("action", "mark", "ids", List.of(health), "kind", "decision", "quote",
                "Take ibuprofen with food."))).contains("There is no chat #" + health);
        assertThat(toolError(Map.of("action", "outdated", "marks", List.of(dose))))
                .contains("There is no mark #" + dose);
        assertThat(readLong(get("/api/suggestions/summary"), "$.count")).isZero();
    }

    @Test
    void theToolAndTheInstructionsSayWhenToSuggestMarks() {
        McpSchema.Tool suggest = client.listTools().tools().stream().filter(t -> t.name().equals("suggest_change"))
                .findFirst().orElseThrow();
        assertThat(suggest.description()).contains("mark", "decision", "open question", "dead end", "outdated",
                "changes nothing");
        assertThat(JsonPath.<Map<String, Object>>read(suggest.inputSchema(), "$.properties"))
                .containsKeys("kind", "quote", "note", "marks");
        assertThat(JsonPath.<List<String>>read(suggest.inputSchema(), "$.required")).containsExactly("action");
        assertThat(init.instructions()).contains("suggest_change", "action mark", "action outdated");
    }
}

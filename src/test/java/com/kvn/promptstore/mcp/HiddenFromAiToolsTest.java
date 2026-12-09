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
import com.kvn.promptstore.ApiTestSupport;

/**
 * A workspace the user hid from AI tools, as the AI tools see it over MCP: nothing in it is found or read, as if it
 * weren't there (a chat or note asked for by its id is missing, with the very words a missing one gets), the tools
 * that act on a chat by its id can't reach its chats, and saving to it still works. Once shown again, all of it is
 * found again.
 */
class HiddenFromAiToolsTest extends ApiTestSupport {

    /** An id no chat or note has. */
    private static final long MISSING = 999_999;

    @LocalServerPort
    int port;

    McpSyncClient client;
    McpSchema.InitializeResult init;

    long healthWorkspace;
    long workChat;
    long healthChat;
    long healthNote;

    @BeforeEach
    void connectAndHideHealth() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build();
        client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        init = client.initialize();

        workChat = chat("work", "How do I retry kafka consumers?",
                "Use a dead letter topic.\n\n```python\nconsumer.retry(kafka_topic)\n```\n", "c-work", "Kafka at work");
        healthChat = chat("health", "A kafka question from health: is ibuprofen safe with coffee?",
                "Ask your doctor about kafka.\n\n```python\nprint('kafka ibuprofen')\n```\n", "c-health",
                "Kafka and my doctor");
        highlight(workChat, "Use a dead letter topic.", 0, "decision");
        highlight(healthChat, "Ask your doctor about kafka.", 0, "decision");
        note("work", "General", "kafka note at work");
        healthNote = note("health", "Doctor", "kafka note about ibuprofen");
        healthWorkspace = readLong(get("/api/prompts/{id}", healthChat), "$.workspaceId");
        assertThat(mvc.put().uri("/api/workspaces/{id}/ai-hidden", healthWorkspace).exchange()).hasStatusOk();
    }

    @AfterEach
    void disconnect() {
        client.close();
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

    private void highlight(long chatId, String quote, int position, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("kind", kind);
        assertThat(postJson("/api/prompts/" + chatId + "/highlights", body)).hasStatus(201);
    }

    private long note(String workspace, String notebook, String content) {
        return readLong(postJson("/api/notes", Map.of("workspace", workspace, "notebook", notebook, "title", content,
                "content", content)), "$.id");
    }

    private String call(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(args).build());
        assertThat(result.isError()).as("tool error: %s", result.content()).isNotEqualTo(Boolean.TRUE);
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private String toolError(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(args).build());
        assertThat(result.isError()).as("expected a tool error from %s", tool).isTrue();
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private static int total(String json) {
        return JsonPath.<Integer>read(json, "$.total");
    }

    /** What the tool says for the hidden chat or note is word for word what it says for one that doesn't exist. */
    private void asIfMissing(String tool, long hiddenId, Map<String, Object> more) {
        Map<String, Object> hidden = new HashMap<>(more);
        hidden.put("id", hiddenId);
        Map<String, Object> missing = new HashMap<>(more);
        missing.put("id", MISSING);
        assertThat(toolError(tool, hidden)).as(tool)
                .isEqualTo(toolError(tool, missing).replace("#" + MISSING, "#" + hiddenId));
    }

    @Test
    void theSearchesLeaveTheHiddenWorkspaceOut() {
        String chats = call("search_prompts", Map.of("query", "kafka"));
        assertThat(total(chats)).isEqualTo(1);
        assertThat(JsonPath.<String>read(chats, "$.items[0].workspace")).isEqualTo("work");
        assertThat(total(call("search_prompts", Map.of("query", "ibuprofen")))).isZero();
        assertThat(total(call("search_prompts", Map.of("query", "kafka", "workspace", "health")))).isZero();
        assertThat(total(call("search_prompts", Map.of("query", "kafka", "mode", "fuzzy")))).isEqualTo(1);
        assertThat(total(call("search_prompts", Map.of("query", "", "workspace", "HEALTH")))).isZero();

        String code = call("search_code", Map.of("query", "kafka"));
        assertThat(total(code)).isEqualTo(1);
        assertThat(JsonPath.<String>read(code, "$.items[0].workspace")).isEqualTo("work");
        assertThat(total(call("search_code", Map.of("query", "kafka", "workspace", "health")))).isZero();

        String marks = call("search_highlights", Map.of("kind", "decision"));
        assertThat(total(marks)).isEqualTo(1);
        assertThat(JsonPath.<String>read(marks, "$.items[0].workspace")).isEqualTo("work");
        assertThat(total(call("search_highlights", Map.of("query", "doctor")))).isZero();

        String conversations = call("list_conversations", Map.of());
        assertThat(total(conversations)).isEqualTo(1);
        assertThat(JsonPath.<String>read(conversations, "$.items[0].name")).isEqualTo("Kafka at work");
        assertThat(total(call("list_conversations", Map.of("query", "doctor")))).isZero();

        assertThat(total(call("search_notes", Map.of("query", "kafka")))).isEqualTo(1);
        assertThat(total(call("search_notes", Map.of()))).as("the newest notes, without words").isEqualTo(1);
        assertThat(total(call("search_notes", Map.of("workspace", "health")))).isZero();
    }

    @Test
    void theListsLeaveTheHiddenWorkspaceOut() {
        assertThat(JsonPath.<List<String>>read(call("list_workspaces", Map.of()), "$[*].name")).containsExactly("work");
        assertThat(JsonPath.<List<String>>read(call("list_notebooks", Map.of()), "$[*].workspace"))
                .isNotEmpty().containsOnly("work");
        assertThat(JsonPath.<List<String>>read(call("list_notebooks", Map.of("workspace", "health")), "$[*].name"))
                .isEmpty();
    }

    @Test
    void aChatOrNoteOfTheHiddenWorkspaceIsAsIfItWereNotThere() {
        asIfMissing("get_prompt", healthChat, Map.of());
        asIfMissing("get_conversation", healthChat, Map.of());
        asIfMissing("get_conversation", healthChat, Map.of("from", -5));
        asIfMissing("star_prompt", healthChat, Map.of());
        asIfMissing("star_prompt", healthChat, Map.of("starred", false));
        asIfMissing("set_reminder", healthChat, Map.of("days", 7));
        asIfMissing("set_reminder", healthChat, Map.of("remove", true));
        asIfMissing("promote_prompt_to_note", healthChat, Map.of());
        asIfMissing("get_note", healthNote, Map.of());

        assertThat(toolError("suggest_change", Map.of("action", "delete", "ids", List.of(healthChat))))
                .isEqualTo(toolError("suggest_change", Map.of("action", "delete", "ids", List.of(MISSING)))
                        .replace("#" + MISSING, "#" + healthChat));
        assertThat(toolError("suggest_change", Map.of("action", "rename", "ids", List.of(healthChat), "name", "x")))
                .as("its conversation's name is not given away").doesNotContain("doctor");

        // and nothing was done to them
        var chat = get("/api/prompts/{id}", healthChat);
        assertThat(value(chat, "$.starredAt")).isNull();
        assertThat(value(chat, "$.remindOn")).isNull();
        assertThat(readLong(get("/api/notes/search?q=coffee"), "$.total")).as("no note made of it").isZero();
        assertThat(readLong(get("/api/suggestions/summary"), "$.count")).isZero();
        // while the work chat is read as before
        assertThat(JsonPath.<String>read(call("get_prompt", Map.of("id", workChat)), "$.workspace")).isEqualTo("work");
    }

    @Test
    void savingToTheHiddenWorkspaceStillWorksAndWhatIsSavedStaysHidden() {
        assertThat(call("backup_prompt", Map.of("workspace", "health", "prompt", "What helps a migraine?",
                "response", "Rest in a dark room.")))
                .matches("Backed up as #\\d+ in workspace \"health\"\\.");
        assertThat(call("save_note", Map.of("workspace", "health", "content", "migraine diary"))).startsWith("Saved note");

        assertThat(total(call("search_prompts", Map.of("query", "migraine")))).isZero();
        assertThat(total(call("search_notes", Map.of("query", "migraine")))).isZero();
        assertThat(value(get("/api/workspaces/{id}", healthWorkspace), "$.aiHiddenAt")).isNotNull();
        assertThat(readLong(get("/api/prompts/search?q=migraine"), "$.total")).as("the app shows it").isEqualTo(1);
    }

    @Test
    void shownAgainEverythingInItIsFoundAgain() {
        assertThat(mvc.delete().uri("/api/workspaces/{id}/ai-hidden", healthWorkspace).exchange()).hasStatusOk();

        assertThat(total(call("search_prompts", Map.of("query", "kafka")))).isEqualTo(2);
        assertThat(total(call("search_code", Map.of("query", "kafka")))).isEqualTo(2);
        assertThat(total(call("search_highlights", Map.of("kind", "decision")))).isEqualTo(2);
        assertThat(total(call("list_conversations", Map.of()))).isEqualTo(2);
        assertThat(total(call("search_notes", Map.of("query", "kafka")))).isEqualTo(2);
        assertThat(JsonPath.<List<String>>read(call("list_workspaces", Map.of()), "$[*].name"))
                .containsExactlyInAnyOrder("work", "health");
        assertThat(JsonPath.<String>read(call("get_prompt", Map.of("id", healthChat)), "$.workspace"))
                .isEqualTo("health");
        assertThat(call("get_note", Map.of("id", healthNote))).contains("ibuprofen");
    }

    @Test
    void theToolsSayThatWorkspacesHiddenFromThemAreLeftOut() {
        McpSchema.Tool list = client.listTools().tools().stream().filter(t -> t.name().equals("list_workspaces"))
                .findFirst().orElseThrow();
        assertThat(list.description()).contains("hid from AI tools");
        assertThat(init.instructions()).contains("hide a workspace from AI tools");
    }
}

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
 * One conversation the user hid from AI tools, in a workspace they still read: as the AI tools see it over MCP, its
 * chats are not found and not read, as if they weren't there (a chat asked for by its id is missing, with the very
 * words a missing one gets), while the rest of the workspace is found as before. A chat saved into it later is hidden
 * too. Shown again, all of it is found again.
 */
class ConversationHiddenFromAiTest extends ApiTestSupport {

    /** An id no chat has. */
    private static final long MISSING = 999_999;

    @LocalServerPort
    int port;

    McpSyncClient client;
    McpSchema.InitializeResult init;

    long economics;
    long gameFirst;
    long gameSecond;

    @BeforeEach
    void connectAndHideTheGame() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build();
        client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        init = client.initialize();

        economics = chat("How does inflation change real wages?",
                "Real wages fall when inflation outpaces pay.\n\n```python\nreal = wage / prices\n```\n", "c-econ",
                "Inflation and wages", "2026-12-01T09:00:00Z");
        gameFirst = chat("Why is there inflation in my game's market?",
                "Too much gold enters the game.\n\n```python\ngold_sink(inflation)\n```\n", "c-game",
                "Game market inflation", "2026-12-01T20:00:00Z");
        gameSecond = chat("How do I sell swords in the game?", "List them at the auction house.", "c-game",
                "Game market inflation", "2026-12-01T20:05:00Z");
        highlight(economics, "Real wages fall when inflation outpaces pay.");
        highlight(gameFirst, "Too much gold enters the game.");

        var hidden = mvc.put().uri("/api/prompts/{id}/ai-hidden", gameSecond).exchange();
        assertThat(hidden).hasStatusOk();
        assertThat(readLong(hidden, "$.chats")).as("the whole conversation").isEqualTo(2);
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    private long chat(String prompt, String response, String conversationId, String title, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "research");
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("source", "chatgpt-export");
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private void highlight(long chatId, String quote) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", 0);
        body.put("kind", "decision");
        assertThat(postJson("/api/prompts/" + chatId + "/highlights", body)).hasStatus(201);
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

    /** What the tool says for the hidden chat is word for word what it says for one that doesn't exist. */
    private void asIfMissing(String tool, long hiddenId, Map<String, Object> more) {
        Map<String, Object> hidden = new HashMap<>(more);
        hidden.put("id", hiddenId);
        Map<String, Object> missing = new HashMap<>(more);
        missing.put("id", MISSING);
        assertThat(toolError(tool, hidden)).as(tool)
                .isEqualTo(toolError(tool, missing).replace("#" + MISSING, "#" + hiddenId));
    }

    @Test
    void theSearchesLeaveTheHiddenConversationOutAndFindTheRestOfItsWorkspace() {
        String chats = call("search_prompts", Map.of("query", "inflation"));
        assertThat(total(chats)).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(chats, "$.items[0].id")).isEqualTo((int) economics);
        assertThat(total(call("search_prompts", Map.of("query", "swords")))).isZero();
        assertThat(total(call("search_prompts", Map.of("query", "", "workspace", "research")))).isEqualTo(1);
        assertThat(total(call("search_prompts", Map.of("query", "gold", "mode", "fuzzy")))).isZero();

        assertThat(total(call("search_code", Map.of("query", "inflation")))).isZero();
        assertThat(total(call("search_code", Map.of("query", "wage")))).isEqualTo(1);
        assertThat(total(call("search_highlights", Map.of("kind", "decision")))).isEqualTo(1);
        assertThat(total(call("search_highlights", Map.of("query", "gold")))).isZero();

        String conversations = call("list_conversations", Map.of());
        assertThat(total(conversations)).isEqualTo(1);
        assertThat(JsonPath.<String>read(conversations, "$.items[0].name")).isEqualTo("Inflation and wages");
    }

    @Test
    void itsChatsAreAsIfTheyWereNotThere() {
        for (long id : new long[] {gameFirst, gameSecond}) {
            asIfMissing("get_prompt", id, Map.of());
            asIfMissing("get_conversation", id, Map.of());
            asIfMissing("star_prompt", id, Map.of());
            asIfMissing("set_reminder", id, Map.of("days", 7));
            asIfMissing("promote_prompt_to_note", id, Map.of());
        }
        assertThat(toolError("suggest_change", Map.of("action", "delete", "ids", List.of(gameFirst))))
                .isEqualTo(toolError("suggest_change", Map.of("action", "delete", "ids", List.of(MISSING)))
                        .replace("#" + MISSING, "#" + gameFirst));
        long mark = readLong(get("/api/prompts/{id}/highlights", gameFirst), "$[0].id");
        assertThat(toolError("suggest_change", Map.of("action", "outdated", "marks", List.of(mark))))
                .as("its marks are out of reach too")
                .isEqualTo(toolError("suggest_change", Map.of("action", "outdated", "marks", List.of(MISSING)))
                        .replace("#" + MISSING, "#" + mark))
                .contains("There is no mark");
        assertThat(value(get("/api/prompts/{id}", gameFirst), "$.starredAt")).as("nothing was done").isNull();
        assertThat(JsonPath.<Integer>read(call("get_prompt", Map.of("id", economics)), "$.id"))
                .isEqualTo((int) economics);
    }

    @Test
    void aChatSavedIntoTheHiddenConversationLaterIsHiddenToo() {
        assertThat(call("backup_prompt", Map.of("workspace", "research", "prompt", "Should I hoard potions?",
                "response", "Only before the patch.", "conversationId", "c-game")))
                .matches("Backed up as #\\d+ in workspace \"research\"\\.");
        long later = chat("Is the auction tax worth it?", "Yes, it drains gold.", "c-game", "Game market inflation",
                "2026-12-02T20:00:00Z");

        assertThat(total(call("search_prompts", Map.of("query", "potions")))).isZero();
        asIfMissing("get_prompt", later, Map.of());
        assertThat(value(get("/api/prompts/{id}", later), "$.aiHiddenAt")).isNotNull();
        assertThat(value(get("/api/prompts/{id}", economics), "$.aiHiddenAt")).isNull();
        assertThat(readLong(get("/api/prompts/search?q=potions"), "$.total")).as("the app shows it").isEqualTo(1);
    }

    @Test
    void shownAgainAllOfItIsFoundAgain() {
        var shown = mvc.delete().uri("/api/prompts/{id}/ai-hidden", gameFirst).exchange();
        assertThat(shown).hasStatusOk();
        assertThat(readLong(shown, "$.chats")).isEqualTo(2);

        assertThat(total(call("search_prompts", Map.of("query", "inflation")))).isEqualTo(2);
        assertThat(total(call("search_code", Map.of("query", "inflation")))).isEqualTo(1);
        assertThat(total(call("search_highlights", Map.of("kind", "decision")))).isEqualTo(2);
        assertThat(total(call("list_conversations", Map.of()))).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(call("get_conversation", Map.of("id", gameSecond)), "$.questions"))
                .isEqualTo(2);
    }

    @Test
    void aSessionReadByAiToolsLeavesOutTheChatsHiddenInIt() {
        long first = sessionChat("Plan the week's meals", "Soup on Monday.", "2026-12-03T08:00:00Z");
        long second = sessionChat("And the shopping list?", "Leeks and potatoes.", "2026-12-03T08:10:00Z");
        var hidden = mvc.put().uri("/api/prompts/{id}/ai-hidden", second).exchange();
        assertThat(readLong(hidden, "$.chats")).as("the session as it reads").isEqualTo(2);
        long third = sessionChat("What about dessert?", "Baked apples.", "2026-12-03T08:20:00Z");

        String read = call("get_conversation", Map.of("id", third));
        assertThat(JsonPath.<List<Integer>>read(read, "$.items[*].id")).containsExactly((int) third);
        assertThat(read).doesNotContain("Soup", "Leeks");
        asIfMissing("get_conversation", first, Map.of());
    }

    private long sessionChat(String prompt, String response, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "home");
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("source", "claude-code");
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    @Test
    void theToolsSayThatConversationsCanBeHiddenToo() {
        assertThat(init.instructions()).contains("hide a workspace from AI tools")
                .contains("or one conversation");
    }
}

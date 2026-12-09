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
 * AI tools see what their user marked: a chat an AI tool finds or reads comes with the passages its user marked in it
 * (decisions, open questions, dead ends and plain highlights, word for word with their notes), so the AI can tell the
 * idea that was settled on from the one that was ruled out, also where the chat's own text still argues for the one
 * ruled out. The list of what AI tools read says which marks went along.
 */
class AiToolsSeeMarksTest extends ApiTestSupport {

    static final String ANSWER = "Retry forever with a fixed delay. Or use exponential backoff, capped at a minute.";

    @LocalServerPort
    int port;

    McpSyncClient client;
    McpSchema.InitializeResult init;

    long retries;
    long cap;
    long docker;

    @BeforeEach
    void connectAndSave() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp")
                .addHttpRequestCustomizer((request, method, uri, body, context) -> request.setHeader("User-Agent",
                        "claude-cli/2.1.331 (external, cli)"));
        client = McpClient.sync(transport.build()).requestTimeout(Duration.ofSeconds(30)).build();
        init = client.initialize();
        retries = chat("shop-api", "How should failed payments retry?", ANSWER, "c-1");
        cap = chat("shop-api", "And how long between retries at most?", "A minute: retry again after that.", "c-1");
        docker = chat("blog", "How do I run postgres in docker?", "docker run -p 5432:5432 postgres", "c-2");
        mark(retries, "response", "Retry forever with a fixed delay.", 0, "dead_end",
                "Tried in May: it charged cards twice");
        mark(retries, "response", "use exponential backoff, capped at a minute", 37, "decision", null);
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    private long chat(String workspace, String prompt, String response, String conversationId) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "source", "chatgpt-export", "conversationId", conversationId)), "$.id");
    }

    private long mark(long chat, String field, String quote, int position, String kind, String note) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", field);
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("kind", kind);
        body.put("note", note);
        MvcTestResult made = postJson("/api/prompts/" + chat + "/highlights", body);
        assertThat(made).hasStatus(201);
        return readLong(made, "$.id");
    }

    private String call(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(McpSchema.CallToolRequest.builder(tool).arguments(args)
                .build());
        assertThat(result.isError()).as("tool error: %s", result.content()).isNotEqualTo(Boolean.TRUE);
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    /** The search result of one chat. */
    private static Map<String, Object> item(String found, long id) {
        List<Map<String, Object>> items = JsonPath.read(found, "$.items[?(@.id == " + id + ")]");
        assertThat(items).as("chat #%d in %s", id, found).hasSize(1);
        return items.getFirst();
    }

    @Test
    void aChatFoundBySearchingComesWithWhatItsUserMarkedInIt() {
        String found = call("search_prompts", Map.of("query", "retry", "workspace", "shop-api"));

        List<Map<String, Object>> marks = JsonPath.read(found, "$.items[?(@.id == " + retries + ")].marks[*]");
        assertThat(marks).extracting(m -> m.get("kind")).containsExactly("dead_end", "decision"); // as in the text
        assertThat(marks).extracting(m -> m.get("in")).containsOnly("answer");
        assertThat(marks).extracting(m -> m.get("quote")).containsExactly("Retry forever with a fixed delay.",
                "use exponential backoff, capped at a minute");
        assertThat(marks.getFirst().get("note")).isEqualTo("Tried in May: it charged cards twice");
        assertThat(marks.getFirst().get("markedAt")).isNotNull();
        assertThat(marks.get(1)).doesNotContainKeys("note", "quoteCut"); // nothing written, nothing cut
        assertThat(item(found, cap)).doesNotContainKeys("marks", "marksMore"); // nothing marked in it
    }

    @Test
    void aChatReadWholeComesWithEveryMarkInTheOrderOfItsText() {
        long question = mark(cap, "prompt", "how long", 4, "question", "Ask the bank what they allow");
        mark(cap, "response", "A minute", 0, null, null);

        String chat = call("get_prompt", Map.of("id", cap));

        assertThat(JsonPath.<String>read(chat, "$.response")).isEqualTo("A minute: retry again after that.");
        assertThat(JsonPath.<List<String>>read(chat, "$.marks[*].kind")).containsExactly("question", "highlight");
        assertThat(JsonPath.<List<String>>read(chat, "$.marks[*].in")).containsExactly("question", "answer");
        assertThat(JsonPath.<String>read(chat, "$.marks[0].note")).isEqualTo("Ask the bank what they allow");
        assertThat(JsonPath.<Map<String, Object>>read(chat, "$")).doesNotContainKey("marksMore");

        assertThat(mvc.delete().uri("/api/highlights/{id}", question).exchange()).hasStatus(204);
        assertThat(JsonPath.<List<String>>read(call("get_prompt", Map.of("id", cap)), "$.marks[*].kind"))
                .containsExactly("highlight"); // what is marked now, not what was
        assertThat(JsonPath.<Map<String, Object>>read(call("get_prompt", Map.of("id", docker)), "$"))
                .doesNotContainKeys("marks", "marksMore");
    }

    @Test
    void aConversationGivesEachQuestionItsOwnMarks() {
        String conversation = call("get_conversation", Map.of("id", cap));

        assertThat(JsonPath.<List<Number>>read(conversation, "$.items[*].id")).extracting(Number::longValue)
                .containsExactly(retries, cap);
        assertThat(JsonPath.<List<String>>read(conversation, "$.items[0].marks[*].kind"))
                .containsExactly("dead_end", "decision");
        assertThat(JsonPath.<String>read(conversation, "$.items[0].marks[0].note"))
                .isEqualTo("Tried in May: it charged cards twice");
        assertThat(JsonPath.<Map<String, Object>>read(conversation, "$.items[1]")).doesNotContainKeys("marks",
                "marksMore");
    }

    @Test
    void aLongPassageComesCutShortWithHowMuchWasLeftOut() {
        mark(docker, "response", "🚀".repeat(400), 0, "decision", null); // characters, not halves of one

        String quote = JsonPath.read(call("get_prompt", Map.of("id", docker)), "$.marks[0].quote");
        assertThat(quote.codePointCount(0, quote.length())).isEqualTo(PromptBackupTools.MARK_QUOTE);
        assertThat(quote).isEqualTo("🚀".repeat(PromptBackupTools.MARK_QUOTE));
        assertThat(JsonPath.<Integer>read(call("get_prompt", Map.of("id", docker)), "$.marks[0].quoteCut"))
                .isEqualTo(400 - PromptBackupTools.MARK_QUOTE);
    }

    @Test
    void aSearchGivesAFewMarksOfEachChatTheDecisionsOpenQuestionsAndDeadEndsFirst() {
        for (int i = 0; i < 6; i++) {
            mark(docker, "response", "docker " + i, i, null, null);
        }
        mark(docker, "response", "postgres", 25, "dead_end", "Use the managed one");

        String both = call("search_prompts", Map.of("query", "docker OR payments"));
        Map<String, Object> found = item(both, docker);
        List<Map<String, Object>> marks = JsonPath.read(found, "$.marks[*]");
        assertThat(marks).hasSize(PromptBackupTools.MARKS_IN_RESULTS);
        assertThat(marks).extracting(m -> m.get("quote")) // in the order of the text, the dead end kept
                .containsExactly("docker 0", "docker 1", "docker 2", "docker 3", "postgres");
        assertThat(found.get("marksMore")).isEqualTo(2);
        assertThat(item(both, retries)).doesNotContainKey("marksMore") // each chat's own marks counted
                .extractingByKey("marks").asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST).hasSize(2);

        // read whole, the chat gives them all
        assertThat(JsonPath.<List<?>>read(call("get_prompt", Map.of("id", docker)), "$.marks")).hasSize(7);
    }

    @Test
    void aChatReadWholeGivesAtMostFiftyMarks() {
        for (int i = 0; i < PromptBackupTools.MARKS_IN_CHAT + 2; i++) {
            mark(docker, "response", "mark " + i, i, null, null);
        }
        String chat = call("get_prompt", Map.of("id", docker));
        assertThat(JsonPath.<List<?>>read(chat, "$.marks")).hasSize(PromptBackupTools.MARKS_IN_CHAT);
        assertThat(JsonPath.<Integer>read(chat, "$.marksMore")).isEqualTo(2);
    }

    @Test
    void theListOfWhatAiToolsReadSaysWhichMarksWentAlong() {
        mark(retries, "prompt", "failed payments", 11, null, null);
        call("search_prompts", Map.of("query", "retry", "workspace", "shop-api"));
        call("get_prompt", Map.of("id", docker));
        call("get_conversation", Map.of("id", cap));
        call("search_highlights", Map.of()); // what it was given are the marks themselves: not counted again

        MvcTestResult reads = get("/api/ai-reads");
        assertThat(list(reads, "$.items[*].tool")).containsExactly("search_highlights", "get_conversation",
                "get_prompt", "search_prompts");
        assertThat(value(reads, "$.items[0].marks")).isEqualTo(Map.of());
        assertThat(value(reads, "$.items[1].marks")).isEqualTo(Map.of("decision", 1, "dead_end", 1, "highlight", 1));
        assertThat(value(reads, "$.items[2].marks")).isEqualTo(Map.of()); // nothing marked in that chat
        assertThat(value(reads, "$.items[3].marks")).isEqualTo(Map.of("decision", 1, "dead_end", 1, "highlight", 1));
        // in the order the page names them: decisions, open questions, dead ends, then plain highlights
        assertThat(JsonPath.<Map<String, Object>>read(body(reads), "$.items[3].marks").keySet())
                .containsExactly("decision", "dead_end", "highlight");
    }

    @Test
    void aSearchCountsTheMarksItGaveNotEveryMarkOfTheChat() {
        for (int i = 0; i < 6; i++) {
            mark(docker, "response", "docker " + i, i, null, null);
        }
        call("search_prompts", Map.of("query", "docker"));
        assertThat(value(get("/api/ai-reads"), "$.items[0].marks"))
                .isEqualTo(Map.of("highlight", PromptBackupTools.MARKS_IN_RESULTS));
    }

    @Test
    void theToolsTellTheAiWhatTheMarksAre() {
        Map<String, McpSchema.Tool> tools = new HashMap<>();
        client.listTools().tools().forEach(t -> tools.put(t.name(), t));
        for (String name : List.of("search_prompts", "get_prompt", "get_conversation")) {
            assertThat(tools.get(name).description()).as(name).contains("marks", "dead_end", "decision",
                    "don't suggest");
        }
        assertThat(init.instructions()).contains("carry the marks", "go by them over the chat's own words");
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}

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
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The checklists of the answers as the AI tools see them over MCP: list_checklists gives what is left to do (or every
 * item), newest first, paged and capped, with each item's place and key; tick_checklist_item ticks one off (or unticks
 * it) by that key, changing only the tick, never the answer, and the app shows which AI tool ticked it and when. What
 * the user hid from AI tools (a workspace, a conversation) is not there for either tool. Both calls are listed under
 * Read by AI tools.
 */
class ChecklistToolsTest extends ApiTestSupport {

    /** An id no chat has. */
    private static final long MISSING = 999_999;

    private static final String PLAN = """
            Here is the plan:

            - [ ] Buy seeds
            - [x] Dig the bed
            - [ ] Sow the beans

            ```text
            - [ ] not a step: an example in a code block
            ```
            """;

    @LocalServerPort
    int port;

    McpSyncClient client;

    @BeforeEach
    void connect() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp")
                .addHttpRequestCustomizer((request, method, uri, body, context) -> request.setHeader("User-Agent",
                        "claude-cli/2.1.331 (external, cli)"));
        client = McpClient.sync(transport.build()).requestTimeout(Duration.ofSeconds(30)).build();
        client.initialize();
    }

    @AfterEach
    void disconnect() {
        client.close();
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

    private long answer(String workspace, String prompt, String response, String conversationId, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("source", "claude-code-mcp");
        body.put("conversationId", conversationId);
        body.put("conversationTitle", "Plan " + workspace);
        body.put("capturedAt", at);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private MvcTestResult checklist(long id) {
        MvcTestResult result = get("/api/prompts/{id}/checklist", id);
        assertThat(result).hasStatusOk();
        return result;
    }

    private String key(long id, int position) {
        return read(checklist(id), "$.items[" + position + "].key");
    }

    private List<Boolean> done(long id) {
        return list(checklist(id), "$.items[*].done");
    }

    private String tick(long id, int position, boolean done) {
        return call("tick_checklist_item", Map.of("id", id, "position", position, "key", key(id, position),
                "done", done));
    }

    private static List<Long> ids(String listed) {
        return JsonPath.<List<Number>>read(listed, "$.items[*].id").stream().map(Number::longValue).toList();
    }

    private static List<Long> longs(List<Number> numbers) {
        return numbers.stream().map(Number::longValue).toList();
    }

    @Test
    void listChecklistsGivesWhatIsLeftToDoNewestFirstWithEachItemsPlaceAndKey() {
        long older = answer("garden", "Plan the beds", PLAN, "g-1", "2026-12-01T09:00:00Z");
        long newer = answer("garden", "Plan the greenhouse", "- [ ] Fix the door\n- [ ] Paint it\n", "g-2",
                "2026-12-02T09:00:00Z");
        long shop = answer("shop", "Plan the release", "- [ ] Tag it\n", "s-1", "2026-12-03T09:00:00Z");
        long done = answer("garden", "Plan the shed", "- [x] Built it\n", "g-3", "2026-12-04T09:00:00Z");

        String garden = call("list_checklists", Map.of("workspace", "garden"));
        assertThat(ids(garden)).as("newest first; an answer with nothing left isn't listed").containsExactly(newer,
                older);
        assertThat(JsonPath.<Integer>read(garden, "$.total")).isEqualTo(2);
        assertThat(JsonPath.<String>read(garden, "$.items[1].workspace")).isEqualTo("garden");
        assertThat(JsonPath.<String>read(garden, "$.items[1].question")).isEqualTo("Plan the beds");
        assertThat(JsonPath.<String>read(garden, "$.items[1].conversation")).isEqualTo("Plan garden");
        assertThat(JsonPath.<Integer>read(garden, "$.items[1].itemCount")).isEqualTo(3);
        assertThat(JsonPath.<Integer>read(garden, "$.items[1].left")).isEqualTo(2);
        assertThat(JsonPath.<List<Integer>>read(garden, "$.items[1].checklist[*].position"))
                .as("only the items left to do").containsExactly(0, 2);
        assertThat(JsonPath.<List<String>>read(garden, "$.items[1].checklist[*].text"))
                .containsExactly("Buy seeds", "Sow the beans");
        assertThat(JsonPath.<String>read(garden, "$.items[1].checklist[1].key")).isEqualTo(key(older, 2));
        assertThat(garden).as("no next page, no nulls").doesNotContain("\"next\"").doesNotContain("null");

        String all = call("list_checklists", Map.of("workspace", "garden", "state", "all"));
        assertThat(ids(all)).containsExactly(done, newer, older);
        assertThat(JsonPath.<List<Boolean>>read(all, "$.items[2].checklist[*].done")).containsExactly(false, true,
                false);

        assertThat(ids(call("list_checklists", Map.of()))).as("every workspace").containsExactly(shop, newer, older);
        assertThat(ids(call("list_checklists", Map.of("query", "GREENHOUSE")))).containsExactly(newer);
        assertThat(ids(call("list_checklists", Map.of("workspace", "no-such-place")))).isEmpty();

        String one = call("list_checklists", Map.of("id", older, "state", "all"));
        assertThat(ids(one)).containsExactly(older);
        assertThat(JsonPath.<List<String>>read(one, "$.items[0].checklist[*].text")).containsExactly("Buy seeds",
                "Dig the bed", "Sow the beans");
        assertThat(toolError("list_checklists", Map.of("state", "later"))).contains("state must be open", "or all");
    }

    @Test
    void tickChecklistItemTicksOffOnlyTheTickAndTheAppShowsWhichAiToolTickedIt() {
        long plan = answer("garden", "Plan the beds", PLAN, "g-1", "2026-12-01T09:00:00Z");
        String saved = ApiTestSupport.read(get("/api/prompts/{id}", plan), "$.response");

        assertThat(tick(plan, 0, true)).isEqualTo("Ticked off item 0 of chat #" + plan
                + " (“Buy seeds”): 1 of 3 items left.");
        assertThat(done(plan)).containsExactly(true, true, false);
        MvcTestResult list = checklist(plan);
        assertThat(ApiTestSupport.<String>read(list, "$.items[0].tickedBy")).isEqualTo("Claude Code");
        assertThat(ApiTestSupport.<String>read(list, "$.items[0].tickedAt")).isNotBlank();
        assertThat(value(list, "$.items[1].tickedBy")).as("as the answer wrote it: nobody ticked it").isNull();
        assertThat(ApiTestSupport.<String>read(get("/api/prompts/{id}", plan), "$.response"))
                .as("the answer never changes").isEqualTo(saved);

        String seen = call("list_checklists", Map.of("id", plan, "state", "all"));
        assertThat(JsonPath.<String>read(seen, "$.items[0].checklist[0].tickedBy")).isEqualTo("Claude Code");
        assertThat(JsonPath.<String>read(seen, "$.items[0].checklist[0].tickedAt")).isNotBlank();
        assertThat(JsonPath.<Map<String, Object>>read(seen, "$.items[0].checklist[1]")).doesNotContainKey("tickedBy");

        assertThat(tick(plan, 1, false)).isEqualTo("Unticked item 1 of chat #" + plan
                + " (“Dig the bed”): 2 of 3 items left.");
        assertThat(tick(plan, 2, true)).endsWith("1 of 3 items left.");
        assertThat(tick(plan, 1, true)).as("ticked back as the answer wrote it").endsWith("all 3 items are done.");
        assertThat(value(checklist(plan), "$.items[1].tickedBy")).isNull();

        // the user unticks what the AI tool ticked off, in the app: the tick is the user's now
        assertThat(putJson("/api/prompts/" + plan + "/checklist/0", Map.of("key", key(plan, 0), "done", false)))
                .hasStatusOk();
        assertThat(value(checklist(plan), "$.items[0].tickedBy")).isNull();
        assertThat(done(plan)).containsExactly(false, true, true);
        String back = call("list_checklists", Map.of("id", plan, "state", "all"));
        assertThat(JsonPath.<Map<String, Object>>read(back, "$.items[0].checklist[0]")).doesNotContainKey("tickedBy");
        assertThat(JsonPath.<String>read(back, "$.items[0].checklist[2].tickedBy")).isEqualTo("Claude Code");

        // the user's own tick: the AI tool reads that the user ticked it
        assertThat(putJson("/api/prompts/" + plan + "/checklist/0", Map.of("key", key(plan, 0), "done", true)))
                .hasStatusOk();
        assertThat(value(checklist(plan), "$.items[0].tickedBy")).isNull();
        String user = call("list_checklists", Map.of("id", plan, "state", "all"));
        assertThat(JsonPath.<String>read(user, "$.items[0].checklist[0].tickedBy")).isEqualTo("user");
    }

    @Test
    void aTickNeedsTheItemsKeySoAnEditedAnswerIsNeverTickedInTheWrongPlace() {
        long plan = answer("garden", "Plan the beds", PLAN, "g-1", "2026-12-01T09:00:00Z");
        assertThat(toolError("tick_checklist_item", Map.of("id", plan, "position", 0, "key", "00000000")))
                .contains("Item 0 of chat #" + plan + " has other words now", "list_checklists");
        assertThat(toolError("tick_checklist_item", Map.of("id", plan, "position", 9, "key", key(plan, 0))))
                .contains("has no checklist item 9 (it has 3)");
        assertThat(toolError("tick_checklist_item", Map.of("id", plan, "position", 0, "key", " ")))
                .contains("key is required", "list_checklists");
        assertThat(done(plan)).as("nothing ticked").containsExactly(false, true, false);
    }

    @Test
    void whatTheUserHidFromAiToolsIsNeitherListedNorTicked() {
        long work = answer("work", "Plan the sprint", "- [ ] Review the PR\n", "w-1", "2026-12-01T09:00:00Z");
        long health = answer("health", "Plan my week", "- [ ] Book the doctor\n", "h-1", "2026-12-02T09:00:00Z");
        long diary = answer("work", "Plan my diary", "- [ ] Write about Monday\n", "w-2", "2026-12-03T09:00:00Z");
        long healthWorkspace = readLong(get("/api/prompts/{id}", health), "$.workspaceId");
        assertThat(mvc.put().uri("/api/workspaces/{id}/ai-hidden", healthWorkspace).exchange()).hasStatusOk();
        assertThat(mvc.put().uri("/api/prompts/{id}/ai-hidden", diary).exchange()).hasStatusOk();

        assertThat(ids(call("list_checklists", Map.of()))).containsExactly(work);
        assertThat(ids(call("list_checklists", Map.of("state", "all", "query", "plan")))).containsExactly(work);
        assertThat(ids(call("list_checklists", Map.of("workspace", "health")))).isEmpty();
        for (long hidden : List.of(health, diary)) {
            assertThat(toolError("list_checklists", Map.of("id", hidden)))
                    .isEqualTo(toolError("list_checklists", Map.of("id", MISSING)).replace("#" + MISSING, "#" + hidden));
            Map<String, Object> tick = Map.of("id", hidden, "position", 0, "key", key(hidden, 0));
            Map<String, Object> missing = Map.of("id", MISSING, "position", 0, "key", key(hidden, 0));
            assertThat(toolError("tick_checklist_item", tick))
                    .isEqualTo(toolError("tick_checklist_item", missing).replace("#" + MISSING, "#" + hidden));
            assertThat(done(hidden)).as("not ticked").containsExactly(false);
        }
    }

    @Test
    void theListComesInPagesAndAnAnswerGivesAtMostFiftyItems() {
        for (int i = 0; i < 7; i++) {
            answer("big", "Plan " + i, "- [ ] Step " + i + "\n", "b-" + i, "2026-12-0" + (i + 1) + "T09:00:00Z");
        }
        String first = call("list_checklists", Map.of("workspace", "big"));
        assertThat(ids(first)).as("5 answers a page by default").hasSize(5);
        assertThat(JsonPath.<Integer>read(first, "$.total")).isEqualTo(7);
        assertThat(JsonPath.<Integer>read(first, "$.next")).isEqualTo(1);
        String second = call("list_checklists", Map.of("workspace", "big", "page", 1));
        assertThat(ids(second)).hasSize(2).doesNotContainAnyElementsOf(ids(first));
        assertThat(second).doesNotContain("\"next\"");
        assertThat(ids(call("list_checklists", Map.of("workspace", "big", "limit", 500)))).as("at most 20").hasSize(7);

        String steps = IntStream.range(0, 60).mapToObj(i -> "- [ ] Step " + i).collect(Collectors.joining("\n"));
        long long60 = answer("long", "A long plan", steps, "l-1", "2026-12-09T09:00:00Z");
        String listed = call("list_checklists", Map.of("workspace", "long"));
        assertThat(JsonPath.<List<Object>>read(listed, "$.items[0].checklist")).hasSize(50);
        assertThat(JsonPath.<Integer>read(listed, "$.items[0].checklistMore")).isEqualTo(10);
        assertThat(JsonPath.<Integer>read(listed, "$.items[0].left")).isEqualTo(60);
        String whole = call("list_checklists", Map.of("id", long60));
        assertThat(JsonPath.<List<Object>>read(whole, "$.items[0].checklist")).hasSize(60);
        assertThat(whole).doesNotContain("checklistMore");
    }

    @Test
    void readByAiToolsListsTheseCallsToo() {
        long plan = answer("garden", "Plan the beds", PLAN, "g-1", "2026-12-01T09:00:00Z");
        call("list_checklists", Map.of("workspace", "garden"));
        tick(plan, 0, true);
        MvcTestResult reads = get("/api/ai-reads");
        assertThat(reads).hasStatusOk();
        assertThat(ApiTestSupport.<List<String>>read(reads, "$.items[*].tool")).containsExactly("tick_checklist_item",
                "list_checklists");
        assertThat(ApiTestSupport.<List<String>>read(reads, "$.items[*].client")).containsOnly("Claude Code");
        assertThat(longs(ApiTestSupport.read(reads, "$.items[0].chats[*].id"))).containsExactly(plan);
        assertThat(ApiTestSupport.<Boolean>read(reads, "$.items[0].asked.done")).isTrue();
        assertThat(longs(ApiTestSupport.read(reads, "$.items[1].chats[*].id"))).containsExactly(plan);
    }

    @Test
    void theToolsSayPlainlyWhatTheyDoAndOnlyTheTickChanges() {
        McpSchema.Tool listTool = tool("list_checklists");
        McpSchema.Tool tickTool = tool("tick_checklist_item");
        assertThat(listTool.annotations().readOnlyHint()).isTrue();
        assertThat(listTool.description()).contains("- [ ]", "newest first", "key", "tick_checklist_item", "state=all",
                "carry on");
        assertThat(tickTool.annotations().readOnlyHint()).isFalse();
        assertThat(tickTool.annotations().destructiveHint()).isFalse();
        assertThat(tickTool.annotations().idempotentHint()).isTrue();
        assertThat(tickTool.description()).contains("list_checklists", "never the answer", "key", "done=false");
        assertThat(String.valueOf(tickTool.inputSchema().get("required"))).contains("id", "position", "key");
    }

    private McpSchema.Tool tool(String name) {
        return client.listTools().tools().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
    }
}

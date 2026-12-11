package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/** Talks to the real MCP endpoint over streamable HTTP, exactly like Copilot / Claude Code would. */
class McpServerTest extends ApiTestSupport {

    @LocalServerPort
    int port;

    McpSyncClient client;
    McpSchema.InitializeResult init;

    @BeforeEach
    void connect() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build();
        client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        init = client.initialize();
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

    @Test
    void serverInfoNameIsPromptBackup() {
        assertThat(init.serverInfo().name()).isEqualTo("prompt-backup");
        assertThat(init.instructions()).contains("backup_prompt");
    }

    @Test
    void listsAllEighteenTools() {
        List<String> names = client.listTools().tools().stream().map(McpSchema.Tool::name).toList();
        assertThat(names).containsExactlyInAnyOrder("backup_prompt", "search_prompts", "get_prompt", "list_workspaces",
                "list_notebooks", "save_note", "search_notes", "get_note", "promote_prompt_to_note", "star_prompt",
                "set_reminder", "search_code", "list_conversations", "get_conversation", "suggest_change",
                "search_highlights", "list_checklists", "tick_checklist_item");
    }

    @Test
    void noToolDeletesOrMovesChatsAnAiToolCanOnlySuggestThat() {
        assertThat(client.listTools().tools()).allSatisfy(tool -> assertThat(tool.name())
                .doesNotContain("delete").doesNotContain("move").doesNotContain("remove"));
        McpSchema.Tool suggest = client.listTools().tools().stream().filter(t -> t.name().equals("suggest_change"))
                .findFirst().orElseThrow();
        assertThat(suggest.annotations().destructiveHint()).isFalse();
        assertThat(suggest.description()).contains("changes nothing", "Suggestions", "move", "rename", "delete");
    }

    @Test
    void suggestChangeLeavesTheChatsAsTheyAreAndTellsWhereTheUserDecides() {
        long first = chat("default", "How do I roll out a Deployment?", "Use kubectl rollout.", "chatgpt-export",
                null, null, "2026-12-01T10:00:00Z");
        long second = chat("default", "What is a Kubernetes Service?", "A stable address.", "chatgpt-export", null,
                null, "2026-12-02T10:00:00Z");
        long named = chat("default", "Parse CSV in Python", "Use the csv module.", "chatgpt-export", "c1", "New chat",
                "2026-12-03T10:00:00Z");

        String moved = call("suggest_change", Map.of("action", "move", "ids", List.of(first, second),
                "workspace", "k8s", "why", "Both are about Kubernetes.", "source", "claude-code-mcp"));
        long id = readLong(get("/api/suggestions"), "$.items[0].id");
        assertThat(moved).contains("Suggested #" + id, "move 2 chats to “k8s”", "a new workspace",
                "Nothing has changed", "Suggestions", "http://localhost:" + port + "/?view=suggestions");
        assertThat((String) read(get("/api/prompts/{id}", first), "$.workspace")).isEqualTo("default");
        assertThat((String) read(get("/api/suggestions"), "$.items[0].reason")).isEqualTo("Both are about Kubernetes.");
        assertThat((String) read(get("/api/suggestions"), "$.items[0].source")).isEqualTo("claude-code-mcp");

        assertThat(call("suggest_change", Map.of("action", "move", "ids", List.of(second, first), "workspace", "K8S")))
                .contains("Already suggested as #" + id);
        assertThat(call("suggest_change", Map.of("action", "rename", "ids", List.of(named), "name", "CSV in Python")))
                .contains("name the conversation “CSV in Python” (now “New chat”)");
        assertThat(call("suggest_change", Map.of("action", "delete", "ids", List.of(first))))
                .contains("delete 1 chat", "Recently deleted");
        assertThat(readLong(get("/api/suggestions/summary"), "$.count")).isEqualTo(3);

        assertThat(toolError("suggest_change", Map.of("action", "archive", "ids", List.of(first))))
                .contains("move, rename, delete, mark or outdated");
        assertThat(toolError("suggest_change", Map.of("action", "delete", "ids", List.of(999_999))))
                .contains("#999999");
    }

    @Test
    void toolDescriptionsReadAsPlainSentences() {
        // a description is what the agent reads to choose a tool: no runs of spaces from the source's line breaks
        assertThat(client.listTools().tools()).allSatisfy(tool -> assertThat(tool.description()).as(tool.name())
                .doesNotContain("  ").doesNotContain("\n"));
    }

    @Test
    void instructionsCoverBackupNotesAndRecall() {
        assertThat(init.instructions()).contains("every", "verbatim", "only when the user explicitly asks", "search_prompts",
                "list_workspaces", "list_notebooks", "search_code", "list_conversations", "get_conversation",
                "suggest_change", "search_highlights", "decision", "dead_end", "don't suggest a dead end again");
    }

    private String toolError(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(args).build());
        assertThat(result.isError()).as("expected a tool error from %s", tool).isTrue();
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    /** A chat saved the way an AI tool or an import saves it, at a given time. */
    private long chat(String workspace, String prompt, String response, String source, String conversationId,
            String title, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "gpt-5");
        body.put("source", source);
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        body.put("capturedAt", at);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    /** A passage of a chat's answer the user marked in the app, as a decision, an open question or plain (null). */
    private long highlight(long chatId, String quote, int position, String note, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", position);
        body.put("note", note);
        body.put("kind", kind);
        return readLong(postJson("/api/prompts/" + chatId + "/highlights", body), "$.id");
    }

    @Test
    void searchHighlightsGivesAProjectsDecisionsAndOpenQuestionsWithTheChatsTheyCameFrom() {
        long shop = chat("shop", "Which database should the shop use?",
                "Go with Postgres 17. Is a read replica needed yet?", "claude-code-mcp", "s1", "Database choice",
                "2026-12-01T10:00:00Z");
        long blog = chat("blog", "Which theme?", "Use the light theme.", "chatgpt-export", null, null,
                "2026-12-02T10:00:00Z");
        long decided = highlight(shop, "Go with Postgres 17.", 0, "Signed off by ops", "decision");
        long open = highlight(shop, "Is a read replica needed yet?", 21, null, "question");
        highlight(shop, "Postgres", 9, null, null);
        highlight(blog, "Use the light theme.", 0, null, "decision");

        String record = call("search_highlights", Map.of("workspace", "shop", "kind", "decision,question"));
        assertThat(JsonPath.<Integer>read(record, "$.total")).isEqualTo(2);
        assertThat(JsonPath.<List<Integer>>read(record, "$.items[*].id")).containsExactly((int) open, (int) decided);
        String item = "$.items[?(@.id == " + decided + ")]";
        assertThat(JsonPath.<List<String>>read(record, item + ".kind")).containsExactly("decision");
        assertThat(JsonPath.<List<String>>read(record, item + ".quote")).containsExactly("Go with Postgres 17.");
        assertThat(JsonPath.<List<String>>read(record, item + ".note")).containsExactly("Signed off by ops");
        assertThat(JsonPath.<List<Integer>>read(record, item + ".promptId")).containsExactly((int) shop);
        assertThat(JsonPath.<List<String>>read(record, item + ".in")).containsExactly("answer");
        assertThat(JsonPath.<List<String>>read(record, item + ".question"))
                .containsExactly("Which database should the shop use?");
        assertThat(JsonPath.<List<String>>read(record, item + ".conversation")).containsExactly("Database choice");
        assertThat(JsonPath.<List<String>>read(record, item + ".workspace")).containsExactly("shop");
        assertThat(JsonPath.<List<String>>read(record, item + ".source")).containsExactly("claude-code-mcp");
        assertThat(JsonPath.<List<String>>read(record, item + ".markedAt")).hasSize(1);
        assertThat(JsonPath.<List<Object>>read(record, "$.items[?(@.id == " + open + ")].note")).isEmpty();

        assertThat(JsonPath.<Integer>read(call("search_highlights", Map.of("kind", "decision")), "$.total"))
                .isEqualTo(2);
        String replica = call("search_highlights", Map.of("query", "REPLICA"));
        assertThat(JsonPath.<List<String>>read(replica, "$.items[*].kind")).containsExactly("question");
        String all = call("search_highlights", Map.of());
        assertThat(JsonPath.<Integer>read(all, "$.total")).isEqualTo(4);
        assertThat(JsonPath.<List<Object>>read(all, "$.items[?(@.quote == 'Postgres')].kind")).isEmpty();
        assertThat(JsonPath.<Integer>read(call("search_highlights", Map.of("workspace", "nowhere")), "$.total"))
                .isZero();
        assertThat(toolError("search_highlights", Map.of("kind", "idea"))).contains("decision", "question");
    }

    @Test
    void searchHighlightsGivesTheDeadEndsTooSoAnAgentDoesNotGoDownThemAgain() {
        long shop = chat("shop", "How should the shop retry payments?",
                "Retry forever. Use a dead-letter topic after 3 tries.", "claude-code-mcp", "s2", "Payment retries",
                "2026-12-01T10:00:00Z");
        long dead = highlight(shop, "Retry forever.", 0, "Tried it: the queue backed up for hours", "dead_end");
        long decided = highlight(shop, "Use a dead-letter topic after 3 tries.", 15, null, "decision");

        String record = call("search_highlights", Map.of("workspace", "shop", "kind", "decision,question,dead_end"));
        assertThat(JsonPath.<List<Integer>>read(record, "$.items[*].id"))
                .containsExactlyInAnyOrder((int) dead, (int) decided);
        assertThat(JsonPath.<List<String>>read(record, "$.items[?(@.id == " + dead + ")].kind"))
                .containsExactly("dead_end");
        String deadEnds = call("search_highlights", Map.of("kind", "dead_end"));
        assertThat(JsonPath.<List<String>>read(deadEnds, "$.items[*].note"))
                .containsExactly("Tried it: the queue backed up for hours");
        McpSchema.Tool tool = client.listTools().tools().stream().filter(t -> t.name().equals("search_highlights"))
                .findFirst().orElseThrow();
        assertThat(tool.title()).contains("dead ends");
        assertThat(tool.description()).contains("dead ends", "decision,question,dead_end", "don't suggest");
        assertThat(toolError("search_highlights", Map.of("kind", "idea"))).contains("dead_end");
    }

    @Test
    void searchHighlightsSaysWhetherAPassageIsInTheQuestionOrTheAnswer() {
        long chat = chat("asked", "Which database should we use?", "Postgres.", "claude-code-mcp", null, null,
                "2026-12-03T10:00:00Z");
        Map<String, Object> body = new HashMap<>();
        body.put("field", "prompt");
        body.put("quote", "Which database");
        body.put("prefix", "");
        body.put("suffix", " should we use?");
        body.put("position", 0);
        body.put("kind", "question");
        assertThat(postJson("/api/prompts/" + chat + "/highlights", body)).hasStatus(201);
        highlight(chat, "Postgres.", 0, null, "decision");

        String found = call("search_highlights", Map.of("workspace", "asked"));

        assertThat(JsonPath.<List<String>>read(found, "$.items[?(@.kind == 'question')].in")).containsExactly("question");
        assertThat(JsonPath.<List<String>>read(found, "$.items[?(@.kind == 'decision')].in")).containsExactly("answer");
    }

    @Test
    void aLongPassageIsCutAndSaysHowMuchIsLeftOut() {
        long chat = chat("long", "Explain it all", "x".repeat(2_500), "claude-code-mcp", null, null,
                "2026-12-03T10:00:00Z");
        highlight(chat, "x".repeat(2_500), 0, null, "decision");

        String found = call("search_highlights", Map.of("workspace", "long"));

        assertThat(JsonPath.<String>read(found, "$.items[0].quote")).hasSize(2_000);
        assertThat(JsonPath.<Integer>read(found, "$.items[0].quoteCut")).isEqualTo(500);
    }

    @Test
    void listConversationsFindsAnEarlierConversationOfAnyAiToolByItsName() {
        long kafka = chat("alpha", "How do I retry a Kafka consumer?", "Use a retry topic.", "chatgpt-export", "c1",
                "Kafka retry strategies", "2026-12-01T10:00:00Z");
        long delay = chat("alpha", "And with a delay?", "Back off.", "chatgpt-export", "c1", null,
                "2026-12-01T10:05:00Z");
        long session = chat("beta", "Set up the project", "Done.", "claude-code-mcp", null, null,
                "2026-12-02T09:00:00Z");
        chat("beta", "Now add tests", "Added JUnit 5.", "claude-code-mcp", null, null, "2026-12-02T09:40:00Z");
        mvc.put().uri("/api/prompts/{id}/star", delay).exchange();

        String all = call("list_conversations", Map.of());
        assertThat(JsonPath.<Integer>read(all, "$.total")).isEqualTo(2);
        // the last used first; the id is the first chat's, for get_conversation
        assertThat(JsonPath.<List<Integer>>read(all, "$.items[*].id")).containsExactly((int) session, (int) kafka);
        assertThat(JsonPath.<String>read(all, "$.items[0].kind")).isEqualTo("session");
        assertThat(JsonPath.<String>read(all, "$.items[0].firstQuestion")).isEqualTo("Set up the project");
        assertThat(JsonPath.<String>read(all, "$.items[0].source")).isEqualTo("claude-code-mcp");
        assertThat(JsonPath.<List<String>>read(all, "$.items[*].name")).containsExactly("Kafka retry strategies");
        assertThat(all).doesNotContain("\"null\"");

        String found = call("list_conversations", Map.of("query", "KAFKA retry"));
        assertThat(JsonPath.<Integer>read(found, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<String>read(found, "$.items[0].name")).isEqualTo("Kafka retry strategies");
        assertThat(JsonPath.<String>read(found, "$.items[0].firstQuestion"))
                .isEqualTo("How do I retry a Kafka consumer?");
        assertThat(JsonPath.<String>read(found, "$.items[0].kind")).isEqualTo("conversation");
        assertThat(JsonPath.<Integer>read(found, "$.items[0].questions")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(found, "$.items[0].starred")).isEqualTo(1);
        assertThat(JsonPath.<String>read(found, "$.items[0].workspace")).isEqualTo("alpha");
        assertThat(JsonPath.<String>read(found, "$.items[0].source")).isEqualTo("chatgpt-export");
        assertThat(JsonPath.<String>read(found, "$.items[0].startedAt")).isEqualTo("2026-12-01T10:00:00Z");
        assertThat(JsonPath.<String>read(found, "$.items[0].lastAt")).isEqualTo("2026-12-01T10:05:00Z");
        assertThat(JsonPath.<Integer>read(call("list_conversations", Map.of("query", "delay")), "$.total"))
                .as("only the name and the first question are looked in").isZero();

        String beta = call("list_conversations", Map.of("workspace", "Beta"));
        assertThat(JsonPath.<List<Integer>>read(beta, "$.items[*].id")).containsExactly((int) session);
        String nowhere = call("list_conversations", Map.of("workspace", "nowhere"));
        assertThat(JsonPath.<Integer>read(nowhere, "$.total")).isZero();
        String byName = call("list_conversations", Map.of("sort", "name", "limit", 1));
        assertThat(JsonPath.<Integer>read(byName, "$.total")).isEqualTo(2);
        assertThat(JsonPath.<List<Integer>>read(byName, "$.items[*].id")).containsExactly((int) kafka);
        assertThat(toolError("list_conversations", Map.of("sort", "size"))).contains("recent", "name", "largest");
        assertThat(all).as("the size only in Largest first").doesNotContain("bytes", "\"files\"");
    }

    @Test
    void listConversationsCanPutTheLargestFirstWithTheSpaceEachTakes() {
        long small = chat("alpha", "Hi", "Hello", "chatgpt-export", "s", null, "2026-12-02T10:00:00Z");
        String story = "Write a long story";
        long large = chat("alpha", story, "x".repeat(3_000), "chatgpt-export", "l", "Story", "2026-12-01T10:00:00Z");

        String largest = call("list_conversations", Map.of("sort", "largest"));
        assertThat(JsonPath.<List<Integer>>read(largest, "$.items[*].id")).containsExactly((int) large, (int) small);
        assertThat(JsonPath.<List<Integer>>read(largest, "$.items[*].bytes"))
                .containsExactly(story.length() + 3_000, "HiHello".length());
        assertThat(largest).as("no files, nothing said about them").doesNotContain("\"files\"");
        McpSchema.Tool tool = client.listTools().tools().stream().filter(t -> t.name().equals("list_conversations"))
                .findFirst().orElseThrow();
        assertThat(tool.inputSchema().toString()).contains("largest (the most space first");
    }

    @Test
    void listConversationsFindsTheShortOnesNobodyWentBackToForATidyUpButNotHiddenOnes() {
        String old = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).minusMonths(8).toInstant().toString();
        String recent = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).minusDays(3).toInstant().toString();
        long first = chat("alpha", "What is a monad?", "A burrito.", "chatgpt-export", "m1", null, old);
        long second = chat("alpha", "Really?", "No.", "chatgpt-export", "m1", null, old);
        chat("alpha", "Fresh question", "Fresh answer.", "chatgpt-export", "f1", null, recent);
        long starred = chat("alpha", "Keep this", "Kept.", "chatgpt-export", "s1", null, old);
        mvc.put().uri("/api/prompts/{id}/star", starred).exchange();
        long hidden = chat("health", "Old private question", "Private.", "chatgpt-export", "h1", null, old);
        long healthWorkspace = readLong(get("/api/prompts/{id}", hidden), "$.workspaceId");
        assertThat(mvc.put().uri("/api/workspaces/{id}/ai-hidden", healthWorkspace).exchange()).hasStatusOk();

        String found = call("list_conversations", Map.of("atMostQuestions", 2, "quietForMonths", 6));
        assertThat(JsonPath.<Integer>read(found, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<List<Integer>>read(found, "$.items[*].id")).containsExactly((int) first);
        // the chats, so that suggest_change can offer to delete the whole conversation
        assertThat(JsonPath.<List<Integer>>read(found, "$.items[0].chats"))
                .containsExactlyInAnyOrder((int) first, (int) second);
        assertThat(call("list_conversations", Map.of())).as("not tidying: no chats listed").doesNotContain("\"chats\"");
        assertThat(JsonPath.<Integer>read(call("list_conversations", Map.of("atMostQuestions", 1)), "$.total")).isZero();
        assertThat(toolError("list_conversations", Map.of("quietForMonths", 0))).contains("between 1 and 120 months");
        McpSchema.Tool tool = client.listTools().tools().stream().filter(t -> t.name().equals("list_conversations"))
                .findFirst().orElseThrow();
        assertThat(tool.inputSchema().toString()).contains("atMostQuestions", "quietForMonths");
        assertThat(tool.description()).contains("suggest_change");
    }

    @Test
    void getConversationReadsAWholeConversationWordForWordFromAnyOfItsChats() {
        String answer = "## Retry\r\n\nUse `@RetryableTopic` 🚀\n";
        // saved in another order than asked (an import, a backup restored): the questions go by time
        long second = chat("alpha", "And with a delay?", "Back off.", "chatgpt-web", "c1", null,
                "2026-12-01T10:05:00Z");
        long first = chat("alpha", "How do I retry a Kafka consumer?", answer, "chatgpt-export", "c1",
                "Kafka retry strategies", "2026-12-01T10:00:00Z");
        long budget = chat("alpha", "Another conversation", "Elsewhere.", "chatgpt-export", "c2", "Budget",
                "2026-12-01T10:06:00Z");
        mvc.put().uri("/api/prompts/{id}/star", second).exchange();

        String read = call("get_conversation", Map.of("id", second));
        assertThat(JsonPath.<String>read(read, "$.kind")).isEqualTo("conversation");
        assertThat(JsonPath.<String>read(read, "$.name")).isEqualTo("Kafka retry strategies");
        assertThat(JsonPath.<String>read(read, "$.workspace")).isEqualTo("alpha");
        assertThat(JsonPath.<String>read(read, "$.source")).as("the AI tool of its first question")
                .isEqualTo("chatgpt-export");
        assertThat(JsonPath.<Integer>read(read, "$.questions")).isEqualTo(2);
        assertThat(JsonPath.<String>read(read, "$.startedAt")).isEqualTo("2026-12-01T10:00:00Z");
        assertThat(JsonPath.<String>read(read, "$.lastAt")).isEqualTo("2026-12-01T10:05:00Z");
        assertThat(JsonPath.<Integer>read(read, "$.from")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(read, "$.to")).isEqualTo(2);
        assertThat(JsonPath.<List<Integer>>read(read, "$.items[*].position")).containsExactly(1, 2);
        assertThat(JsonPath.<List<Integer>>read(read, "$.items[*].id")).containsExactly((int) first, (int) second);
        assertThat(JsonPath.<String>read(read, "$.items[0].prompt")).isEqualTo("How do I retry a Kafka consumer?");
        assertThat(JsonPath.<String>read(read, "$.items[0].response")).isEqualTo(answer);
        assertThat(JsonPath.<String>read(read, "$.items[0].createdAt")).isEqualTo("2026-12-01T10:00:00Z");
        assertThat(JsonPath.<String>read(read, "$.items[0].model")).isEqualTo("gpt-5");
        assertThat(JsonPath.<List<Boolean>>read(read, "$.items[*].starred")).containsExactly(true); // the second only
        assertThat(read).doesNotContain("\"next\"").doesNotContain("Cut").doesNotContain("\"null\"");
        // a conversation of one question is still a conversation, with its name
        String one = call("get_conversation", Map.of("id", budget));
        assertThat(JsonPath.<String>read(one, "$.kind")).isEqualTo("conversation");
        assertThat(JsonPath.<String>read(one, "$.name")).isEqualTo("Budget");

        // a Claude Code session, and a question on its own
        long setUp = chat("beta", "Set up the project", "Done.", "claude-code-mcp", null, null, "2026-12-02T09:00:00Z");
        chat("beta", "Now add tests", "Added JUnit 5.", "claude-code-mcp", null, null, "2026-12-02T09:40:00Z");
        String session = call("get_conversation", Map.of("id", setUp));
        assertThat(JsonPath.<String>read(session, "$.kind")).isEqualTo("session");
        assertThat(JsonPath.<String>read(session, "$.workspace")).isEqualTo("beta");
        assertThat(JsonPath.<List<String>>read(session, "$.items[*].prompt"))
                .containsExactly("Set up the project", "Now add tests");
        assertThat(session).doesNotContain("\"name\"");
        long alone = chat("beta", "A question on its own", "An answer.", "copilot-mcp", null, null,
                "2026-12-02T09:50:00Z");
        String single = call("get_conversation", Map.of("id", alone));
        assertThat(JsonPath.<String>read(single, "$.kind")).isEqualTo("single");
        assertThat(JsonPath.<List<String>>read(single, "$.items[*].response")).containsExactly("An answer.");
    }

    @Test
    void setReminderPutsAChatOnTheUsersRemindersForADayAndTakesItOff() {
        long id = chat("alpha", "When will iPhone prices drop?", "Usually in September.", "chatgpt-export", "c1", null,
                "2026-12-01T10:00:00Z");

        String set = call("set_reminder", Map.of("id", id, "on", "2027-01-07"));
        assertThat(set).contains("#" + id, "7 January 2027", "Reminders");
        assertThat(value(get("/api/prompts/{id}", id), "$.remindOn")).isEqualTo("2027-01-07");

        call("set_reminder", Map.of("id", id, "days", 7));
        assertThat(value(get("/api/prompts/{id}", id), "$.remindOn"))
                .isEqualTo(java.time.LocalDate.now().plusDays(7).toString());

        assertThat(call("set_reminder", Map.of("id", id, "remove", true))).contains("Removed", "#" + id);
        assertThat(value(get("/api/prompts/{id}", id), "$.remindOn")).isNull();

        assertThat(toolError("set_reminder", Map.of("id", id))).contains("on", "days");
        assertThat(toolError("set_reminder", Map.of("id", id, "days", 0))).contains("days");
        assertThat(toolError("set_reminder", Map.of("id", 999_999, "days", 1))).contains("#999999");
    }

    @Test
    void getConversationSaysWhereTheChaptersItsUserNamedStart() {
        long mri = chat("alpha", "How does MRI work?", "Magnets.", "chatgpt-export", "c1", null, "2026-12-01T10:00:00Z");
        long agents = chat("alpha", "Which contrast agent?", "Gadolinium.", "chatgpt-export", "c1", null,
                "2026-12-01T10:05:00Z");
        putJson("/api/prompts/" + agents + "/chapter", Map.of("title", "Contrast agents"));

        String read = call("get_conversation", Map.of("id", mri));
        assertThat(JsonPath.<List<String>>read(read, "$.items[*].chapter")).containsExactly("Contrast agents");
        assertThat(JsonPath.<String>read(read, "$.items[1].chapter")).isEqualTo("Contrast agents");
        assertThat(client.listTools().tools().stream().filter(t -> t.name().equals("get_conversation")).findFirst()
                .orElseThrow().description()).contains("chapter");
    }

    @Test
    void getConversationGivesTheNamesItsUserGaveQuestions() {
        long mri = chat("alpha", "How does MRI work?", "Magnets.", "chatgpt-export", "c1", null, "2026-12-01T10:00:00Z");
        long agents = chat("alpha", "Which contrast agent?", "Gadolinium.", "chatgpt-export", "c1", null,
                "2026-12-01T10:05:00Z");
        assertThat(putJson("/api/prompts/" + agents + "/question-name", Map.of("title", "Contrast agents compared")))
                .hasStatusOk();

        String read = call("get_conversation", Map.of("id", mri));
        assertThat(JsonPath.<List<String>>read(read, "$.items[*].questionName"))
                .containsExactly("Contrast agents compared");
        assertThat(JsonPath.<String>read(read, "$.items[1].questionName")).isEqualTo("Contrast agents compared");
        assertThat(JsonPath.<String>read(read, "$.items[1].prompt")).isEqualTo("Which contrast agent?");
        assertThat(client.listTools().tools().stream().filter(t -> t.name().equals("get_conversation")).findFirst()
                .orElseThrow().description()).contains("`questionName`");
    }

    @Test
    void getConversationSaysWhichQuestionsItsUserSetAside() {
        long mri = chat("alpha", "How does MRI work?", "Magnets.", "chatgpt-export", "c1", null, "2026-12-01T10:00:00Z");
        long cost = chat("alpha", "By the way, what does it cost?", "It depends.", "chatgpt-export", "c1", null,
                "2026-12-01T10:05:00Z");
        assertThat(mvc.put().uri("/api/prompts/{id}/aside", cost).exchange()).hasStatusOk();

        String read = call("get_conversation", Map.of("id", mri));
        assertThat(JsonPath.<List<Boolean>>read(read, "$.items[*].setAside")).containsExactly(true);
        assertThat(JsonPath.<Boolean>read(read, "$.items[1].setAside")).isTrue();
        assertThat(JsonPath.<String>read(read, "$.items[1].response")).as("still read word for word")
                .isEqualTo("It depends.");
        assertThat(client.listTools().tools().stream().filter(t -> t.name().equals("get_conversation")).findFirst()
                .orElseThrow().description()).contains("setAside");
    }

    @Test
    void aLongConversationComesInPartsAndANegativeFromCountsFromTheEnd() {
        List<Long> ids = new ArrayList<>();
        for (int i = 1; i <= 5; i++) { // 10 + 1,500 characters a question: two fit in 4,000
            ids.add(chat("alpha", "Question " + i, String.valueOf((char) ('a' + i)).repeat(1_500), "chatgpt-export",
                    "c1", null, "2026-12-01T10:0" + i + ":00Z"));
        }
        String part = call("get_conversation", Map.of("id", ids.get(2), "maxChars", 4_000));
        assertThat(JsonPath.<List<Integer>>read(part, "$.items[*].position")).containsExactly(1, 2);
        assertThat(JsonPath.<Integer>read(part, "$.to")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(part, "$.next")).isEqualTo(3);
        part = call("get_conversation", Map.of("id", ids.get(0), "maxChars", 4_000, "from", 3));
        assertThat(JsonPath.<List<Integer>>read(part, "$.items[*].position")).containsExactly(3, 4);
        assertThat(JsonPath.<Integer>read(part, "$.next")).isEqualTo(5);
        part = call("get_conversation", Map.of("id", ids.get(0), "maxChars", 4_000, "from", 5));
        assertThat(JsonPath.<List<Integer>>read(part, "$.items[*].position")).containsExactly(5);
        assertThat(part).doesNotContain("\"next\"");
        // the last two, to pick up where it left off
        part = call("get_conversation", Map.of("id", ids.get(0), "maxChars", 4_000, "from", -2));
        assertThat(JsonPath.<Integer>read(part, "$.from")).isEqualTo(4);
        assertThat(JsonPath.<List<String>>read(part, "$.items[*].prompt")).containsExactly("Question 4", "Question 5");
        // more than there are: from the first; the default part holds all five
        part = call("get_conversation", Map.of("id", ids.get(4), "from", -50));
        assertThat(JsonPath.<Integer>read(part, "$.from")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(part, "$.to")).isEqualTo(5);
    }

    @Test
    void aQuestionLongerThanAWholePartIsCutAndSaysHowMuchIsLeftOut() {
        String rocket = "🚀";
        long log = chat("alpha", "Paste the log", rocket.repeat(10_000), "chatgpt-export", "c1", null,
                "2026-12-01T10:00:00Z");
        long pasted = chat("alpha", "p".repeat(5_000), "r".repeat(5_000), "chatgpt-export", "c1", null,
                "2026-12-01T10:01:00Z");

        // the question whole, the answer cut between characters (an emoji is one), and the next part after it
        String part = call("get_conversation", Map.of("id", log, "maxChars", 3_000));
        assertThat(JsonPath.<List<Integer>>read(part, "$.items[*].id")).containsExactly((int) log);
        assertThat(JsonPath.<String>read(part, "$.items[0].prompt")).isEqualTo("Paste the log");
        assertThat(JsonPath.<String>read(part, "$.items[0].response")).isEqualTo(rocket.repeat(3_000 - 13));
        assertThat(JsonPath.<Integer>read(part, "$.items[0].responseCut")).isEqualTo(10_000 - (3_000 - 13));
        assertThat(part).doesNotContain("promptCut");
        assertThat(JsonPath.<Integer>read(part, "$.next")).isEqualTo(2);

        // a long question and a long answer share the part
        part = call("get_conversation", Map.of("id", pasted, "from", 2, "maxChars", 3_000));
        assertThat(JsonPath.<String>read(part, "$.items[0].prompt")).isEqualTo("p".repeat(1_500));
        assertThat(JsonPath.<Integer>read(part, "$.items[0].promptCut")).isEqualTo(3_500);
        assertThat(JsonPath.<String>read(part, "$.items[0].response")).isEqualTo("r".repeat(1_500));
        assertThat(JsonPath.<Integer>read(part, "$.items[0].responseCut")).isEqualTo(3_500);

        // a part is never smaller than 1,000 characters, so every call moves on, nor bigger than 60,000
        part = call("get_conversation", Map.of("id", log, "maxChars", 1));
        assertThat(JsonPath.<String>read(part, "$.items[0].response")).isEqualTo(rocket.repeat(1_000 - 13));
        chat("alpha", "And the whole trace?", "z".repeat(70_000), "chatgpt-export", "c1", null, "2026-12-01T10:02:00Z");
        part = call("get_conversation", Map.of("id", log, "from", 3, "maxChars", 1_000_000));
        assertThat(JsonPath.<String>read(part, "$.items[0].response"))
                .hasSize(60_000 - "And the whole trace?".length());
    }

    @Test
    void readingAConversationThatIsGoneOrPastItsEndIsAToolErrorThatSaysWhy() {
        long only = chat("alpha", "How do I retry?", "Use a DLT.", "chatgpt-export", "c1", null,
                "2026-12-01T10:00:00Z");

        assertThat(toolError("get_conversation", Map.of("id", 999_999))).contains("#999999");
        assertThat(toolError("get_conversation", Map.of("id", only, "from", 2))).contains("1 question", "-1");
        assertThat(toolError("get_conversation", Map.of("id", only, "from", 0))).contains("1 question");
    }

    @Test
    void searchCodeReturnsExactCodeFromEarlierAnswers() {
        String code = "docker run -d \\\n  -p 5432:5432 postgres:17-alpine";
        String backed = call("backup_prompt", Map.of("workspace", "prompt-store", "prompt", "Start Postgres in Docker",
                "response", "Run:\n\n```bash\n" + code + "\n```\n\nThen `psql`.\n```sql\nselect 1;\n```"));
        long id = Long.parseLong(backed.replaceAll("^Backed up as #(\\d+).*$", "$1").strip());

        String found = call("search_code", Map.of("query", "docker postgres"));
        assertThat(JsonPath.<Integer>read(found, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<String>read(found, "$.items[0].code")).isEqualTo(code);
        assertThat(JsonPath.<String>read(found, "$.items[0].language")).isEqualTo("shell");
        assertThat(JsonPath.<Integer>read(found, "$.items[0].promptId")).isEqualTo((int) id);
        assertThat(JsonPath.<String>read(found, "$.items[0].question")).isEqualTo("Start Postgres in Docker");

        assertThat(JsonPath.<Integer>read(call("search_code", Map.of("language", "sql")), "$.total")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(call("search_code", Map.of()), "$.total")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(call("search_code", Map.of("query", "docker", "workspace", "elsewhere")),
                "$.total")).isZero();
    }

    @Test
    void backupKeepsTheWorkspacePath() {
        call("backup_prompt", Map.of("workspace", "pathws", "workspacePath", "C:/code/pathws", "prompt", "p", "response", "r"));
        assertThat(jdbc.sql("select path from workspace where name = 'pathws'").query(String.class).single())
                .isEqualTo("C:/code/pathws");
    }

    @Test
    void saveNoteKeepsSourcePromptAndModel() {
        String saved = call("save_note", Map.of("workspace", "w", "title", "Retry", "content", "Use a DLT.",
                "sourcePrompt", "How do I retry?", "model", "gpt-5.1", "tags", List.of("kafka")));
        long id = Long.parseLong(saved.replaceAll("^Saved note #(\\d+).*$", "$1").strip());
        String note = call("get_note", Map.of("id", id));
        assertThat(JsonPath.<String>read(note, "$.sourcePrompt")).isEqualTo("How do I retry?");
        assertThat(JsonPath.<String>read(note, "$.model")).isEqualTo("gpt-5.1");
    }

    @Test
    void searchNotesWithoutQueryListsNotesAndFiltersByTags() {
        call("save_note", Map.of("workspace", "w", "content", "first", "tags", List.of("kafka")));
        call("save_note", Map.of("workspace", "w", "content", "second", "tags", List.of("spring")));
        assertThat(JsonPath.<Integer>read(call("search_notes", Map.of()), "$.total")).isEqualTo(2);
        String kafka = call("search_notes", Map.of("tags", List.of("kafka")));
        assertThat(JsonPath.<Integer>read(kafka, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<List<String>>read(kafka, "$.items[*].content")).containsExactly("first");
    }

    @Test
    void listNotebooksPerWorkspaceWithCounts() {
        call("save_note", Map.of("workspace", "w1", "notebook", "Runbooks", "content", "deploy steps"));
        call("save_note", Map.of("workspace", "w1", "content", "general note"));
        call("save_note", Map.of("workspace", "w2", "notebook", "Ideas", "content", "idea"));

        String w1 = call("list_notebooks", Map.of("workspace", "W1"));
        assertThat(JsonPath.<List<String>>read(w1, "$[*].name")).containsExactlyInAnyOrder("General", "Runbooks");
        assertThat(JsonPath.<List<Integer>>read(w1, "$[*].noteCount")).containsExactly(1, 1);
        assertThat(JsonPath.<List<String>>read(w1, "$[*].workspace")).containsOnly("w1");

        assertThat(JsonPath.<List<String>>read(call("list_notebooks", Map.of()), "$[*].name")).hasSize(3);
        assertThat(JsonPath.<List<Object>>read(call("list_notebooks", Map.of("workspace", "no-such-workspace")), "$"))
                .isEmpty();
    }

    @Test
    void promoteViaMcp() {
        String backed = call("backup_prompt", Map.of("workspace", "w", "prompt", "How to retry?", "response", "Use a DLT."));
        long id = Long.parseLong(backed.replaceAll("^Backed up as #(\\d+).*$", "$1").strip());
        String promoted = call("promote_prompt_to_note", Map.of("id", id, "notebook", "Kafka"));
        assertThat(promoted).startsWith("Saved note #").contains("Kafka");
        long noteId = Long.parseLong(promoted.replaceAll("^Saved note #(\\d+).*$", "$1").strip());
        String note = call("get_note", Map.of("id", noteId));
        assertThat(JsonPath.<String>read(note, "$.content")).isEqualTo("Use a DLT.");
        assertThat(JsonPath.<String>read(note, "$.sourcePrompt")).isEqualTo("How to retry?");
        assertThat(JsonPath.<String>read(note, "$.notebook")).isEqualTo("Kafka");
    }

    @Test
    void saveNoteIntoNotebookAndSearchByNotebook() {
        String saved = call("save_note", Map.of("workspace", "w", "notebook", "Runbooks", "title", "Deploy",
                "content", "run make deploy"));
        long id = Long.parseLong(saved.replaceAll("^Saved note #(\\d+).*$", "$1").strip());
        assertThat(JsonPath.<String>read(call("get_note", Map.of("id", id)), "$.notebook")).isEqualTo("Runbooks");
        String found = call("search_notes", Map.of("query", "deploy", "notebook", "runbooks"));
        assertThat(JsonPath.<Integer>read(found, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(call("search_notes", Map.of("query", "deploy", "notebook", "other")), "$.total"))
                .isZero();
    }

    @Test
    void searchResultsOmitMissingModel() {
        call("backup_prompt", Map.of("workspace", "w", "prompt", "kafka question", "response", "r"));
        String found = call("search_prompts", Map.of("query", "kafka"));
        assertThat(found).doesNotContain("\"null\"");
        assertThat(JsonPath.<String>read(found, "$.items[0].prompt")).contains("kafka");
    }

    @Test
    void backupThenSearchViaMcp() {
        String response = "## Answer\r\n\nUse `@RetryableTopic` 🚀\n";
        String backed = call("backup_prompt", Map.of("workspace", "prompt-store", "prompt", "How to retry kafka?",
                "response", response, "model", "claude-opus-5-5", "source", "claude-code-mcp", "tags", List.of("Kafka")));
        assertThat(backed).startsWith("Backed up as #");
        long id = Long.parseLong(backed.replaceAll("^Backed up as #(\\d+).*$", "$1").strip());

        String again = call("backup_prompt", Map.of("workspace", "Prompt-Store", "prompt", "How to retry kafka?",
                "response", response));
        assertThat(again).startsWith("Already backed up as #" + id);

        String found = call("search_prompts", Map.of("query", "retry kafka", "workspace", "prompt-store"));
        assertThat(JsonPath.<Integer>read(found, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(found, "$.items[0].id")).isEqualTo((int) id);

        String full = call("get_prompt", Map.of("id", id));
        assertThat(JsonPath.<String>read(full, "$.response")).isEqualTo(response);
        assertThat(JsonPath.<String>read(full, "$.source")).isEqualTo("claude-code-mcp");
        // the tool sent "kafka"; "retry" was worked out from the prompt
        assertThat(JsonPath.<List<String>>read(full, "$.tags")).containsExactly("kafka", "retry");

        String workspaces = call("list_workspaces", Map.of());
        assertThat(JsonPath.<List<String>>read(workspaces, "$[*].name")).containsExactly("prompt-store");
        assertThat(JsonPath.<List<Boolean>>read(workspaces, "$[*].archived")).containsExactly(false);
    }

    @Test
    void sourceDefaultsToMcp() {
        String backed = call("backup_prompt", Map.of("workspace", "w", "prompt", "p", "response", "r"));
        long id = Long.parseLong(backed.replaceAll("^Backed up as #(\\d+).*$", "$1").strip());
        assertThat(JsonPath.<String>read(call("get_prompt", Map.of("id", id)), "$.source")).isEqualTo("mcp");
    }

    @Test
    void searchInUnknownWorkspaceReturnsNothing() {
        call("backup_prompt", Map.of("workspace", "w", "prompt", "kafka", "response", "r"));
        String found = call("search_prompts", Map.of("query", "kafka", "workspace", "does-not-exist"));
        assertThat(JsonPath.<Integer>read(found, "$.total")).isZero();
    }

    @Test
    void saveAndSearchNoteViaMcp() {
        String saved = call("save_note", Map.of("workspace", "PandIProject", "title", "Code location",
                "content", "The P&I code is at /Users/someone/projects", "tags", List.of("project-path")));
        assertThat(saved).startsWith("Saved note #");
        long id = Long.parseLong(saved.replaceAll("^Saved note #(\\d+).*$", "$1").strip());

        String found = call("search_notes", Map.of("query", "code location"));
        assertThat(JsonPath.<Integer>read(found, "$.items[0].id")).isEqualTo((int) id);

        String note = call("get_note", Map.of("id", id));
        assertThat(JsonPath.<String>read(note, "$.content")).isEqualTo("The P&I code is at /Users/someone/projects");
    }

    @Test
    void missingPromptIsReportedAsToolError() {
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder("backup_prompt")
                        .arguments(Map.of("workspace", "w", "prompt", " ", "response", "r")).build());
        assertThat(result.isError()).isTrue();
        assertThat(((McpSchema.TextContent) result.content().getFirst()).text()).contains("prompt is required");
    }

    @Test
    void starPromptStarsAnAnswerAndSearchCanKeepToStarredOnes() {
        String backed = call("backup_prompt", Map.of("workspace", "w", "prompt", "kafka retry", "response", "Use a DLT."));
        long id = Long.parseLong(backed.replaceAll("^Backed up as #(\\d+).*$", "$1").strip());
        call("backup_prompt", Map.of("workspace", "w", "prompt", "kafka partitions", "response", "More consumers."));

        assertThat(call("star_prompt", Map.of("id", id))).startsWith("Starred #" + id);
        String starred = call("search_prompts", Map.of("query", "kafka", "starred", true));
        assertThat(JsonPath.<Integer>read(starred, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<Boolean>read(starred, "$.items[0].starred")).isTrue();
        assertThat(JsonPath.<Integer>read(call("search_prompts", Map.of("query", "kafka")), "$.total")).isEqualTo(2);

        assertThat(call("star_prompt", Map.of("id", id, "starred", false))).startsWith("Removed the star from #" + id);
        assertThat(JsonPath.<Integer>read(call("search_prompts", Map.of("query", "kafka", "starred", true)), "$.total"))
                .isZero();
    }

    @Test
    void searchCanKeepToTheChatsOfOneAiTool() {
        call("backup_prompt", Map.of("workspace", "w", "prompt", "kafka retry", "response", "Use a DLT.", "source",
                "copilot-mcp"));
        call("backup_prompt", Map.of("workspace", "w", "prompt", "kafka partitions", "response", "More consumers.",
                "source", "claude-code-mcp"));

        String copilot = call("search_prompts", Map.of("query", "kafka", "source", "copilot-mcp"));
        assertThat(JsonPath.<Integer>read(copilot, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<String>read(copilot, "$.items[0].prompt")).contains("retry");
        // each result says which AI tool saved it
        assertThat(JsonPath.<String>read(copilot, "$.items[0].source")).isEqualTo("copilot-mcp");
        assertThat(JsonPath.<Integer>read(call("search_prompts", Map.of("query", "kafka")), "$.total")).isEqualTo(2);
    }

    @Test
    void starringAnAnswerThatDoesNotExistIsAToolError() {
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder("star_prompt").arguments(Map.of("id", 999)).build());
        assertThat(result.isError()).isTrue();
        assertThat(((McpSchema.TextContent) result.content().getFirst()).text()).contains("#999");
    }

    private List<String> promptNames() {
        return client.listPrompts().prompts().stream().map(McpSchema.Prompt::name).toList();
    }

    @Test
    void templatesAreSlashCommandsAsSoonAsTheAppHasStarted() {
        // saved behind the app's back, like templates in the database before a restart
        jdbc.sql("insert into prompt_template(name, command, body) values ('Old one', 'old-one', 'Hi {{name}}')").update();
        assertThat(promptNames()).doesNotContain("old-one");

        getBean(TemplatePrompts.class).afterSingletonsInstantiated(); // what each start does, before the port opens

        assertThat(promptNames()).contains("old-one");
    }

    @Test
    void templatesAreSlashCommandsWithTheirFieldsAsArguments() {
        assertThat(init.capabilities().prompts()).isNotNull();
        MvcTestResult created = postJson("/api/templates", Map.of("name", "Security review",
                "body", "Review {{file}} for {{ risk level }} issues.\nBe brief."));
        long id = readLong(created, "$.id");

        McpSchema.Prompt prompt = client.listPrompts().prompts().stream()
                .filter(p -> p.name().equals("security-review")).findFirst().orElseThrow();
        assertThat(prompt.title()).isEqualTo("Security review");
        assertThat(prompt.description()).isEqualTo("Review {{file}} for {{ risk level }} issues.");
        assertThat(prompt.arguments()).extracting(McpSchema.PromptArgument::name).containsExactly("file", "risk_level");
        assertThat(prompt.arguments()).extracting(McpSchema.PromptArgument::title).containsExactly("file", "risk level");
        assertThat(prompt.arguments()).allSatisfy(a -> assertThat(a.required()).isFalse());

        McpSchema.GetPromptResult filled = client.getPrompt(McpSchema.GetPromptRequest.builder("security-review")
                .arguments(Map.of("file", "Auth.java", "risk_level", "high")).build());
        assertThat(filled.messages()).hasSize(1);
        assertThat(filled.messages().getFirst().role()).isEqualTo(McpSchema.Role.USER);
        assertThat(((McpSchema.TextContent) filled.messages().getFirst().content()).text())
                .isEqualTo("Review Auth.java for high issues.\nBe brief.");

        // renamed: the old command goes, the new one comes
        assertThat(putJson("/api/templates/" + id, Map.of("name", "Risk review", "body", "Review {{file}}")))
                .hasStatusOk();
        assertThat(promptNames()).contains("risk-review").doesNotContain("security-review");

        assertThat(mvc.delete().uri("/api/templates/" + id).exchange()).hasStatus(204);
        assertThat(promptNames()).doesNotContain("risk-review");
    }
}

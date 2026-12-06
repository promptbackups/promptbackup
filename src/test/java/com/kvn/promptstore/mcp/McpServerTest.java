package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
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
    void listsAllElevenTools() {
        List<String> names = client.listTools().tools().stream().map(McpSchema.Tool::name).toList();
        assertThat(names).containsExactlyInAnyOrder("backup_prompt", "search_prompts", "get_prompt", "list_workspaces",
                "list_notebooks", "save_note", "search_notes", "get_note", "promote_prompt_to_note", "star_prompt",
                "search_code");
    }

    @Test
    void instructionsCoverBackupNotesAndRecall() {
        assertThat(init.instructions()).contains("every", "verbatim", "only when the user explicitly asks", "search_prompts",
                "list_workspaces", "list_notebooks", "search_code");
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

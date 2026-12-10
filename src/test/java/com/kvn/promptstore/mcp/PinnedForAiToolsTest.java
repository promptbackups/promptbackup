package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpError;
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
 * Pin for AI tools, as the AI tools see it over MCP: each conversation and note the user pinned is a resource they
 * list, to bring into a new session in one pick (Claude Code: type @; VS Code: Add Context, MCP Resources), named
 * after it; reading it gives it word for word, as get_conversation or get_note does, and is noted down in Read by AI
 * tools. One hidden from AI tools (or in a workspace hidden from them) is neither listed nor read, and one unpinned is
 * gone.
 */
class PinnedForAiToolsTest extends ApiTestSupport {

    private static final String DESCRIPTION = "Pinned in PromptBackup: 2 questions in the workspace research";
    /** What MCP says of a resource it doesn't list, and of a pinned one no longer there to read. */
    private static final String NOT_FOUND = "Resource not found";

    @LocalServerPort
    int port;

    McpSyncClient client;
    McpSchema.InitializeResult init;

    long cacheFirst;
    long cacheSecond;
    long names;

    @BeforeEach
    void connect() {
        getBean(PinnedResources.class).sync(); // the last test's pins went with its data
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build();
        client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        init = client.initialize();

        cacheFirst = chat("How long should the cache keep an entry?", "Ten minutes, then it is read again.",
                "c-cache", "Cache expiry design", "2026-12-01T20:00:00Z");
        cacheSecond = chat("Should a miss refill the cache?", "Yes, in the background.", "c-cache",
                "Cache expiry design", "2026-12-01T20:05:00Z");
        names = chat("What should we call the cache?", "Call it the shelf.", "c-names", "Naming the cache",
                "2026-12-01T09:00:00Z");
        Map<String, Object> mark = new HashMap<>();
        mark.put("field", "response");
        mark.put("quote", "Ten minutes, then it is read again.");
        mark.put("prefix", "");
        mark.put("suffix", "");
        mark.put("position", 0);
        mark.put("kind", "decision");
        assertThat(postJson("/api/prompts/" + cacheFirst + "/highlights", mark)).hasStatus(201);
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

    private void pin(long id) {
        assertThat(mvc.put().uri("/api/prompts/{id}/ai-pinned", id).exchange()).hasStatusOk();
    }

    private long note(String workspace, String title, String content) {
        return readLong(postJson("/api/notes", Map.of("workspace", workspace, "notebook", "Project", "title", title,
                "content", content)), "$.id");
    }

    private void pinNote(long id) {
        assertThat(mvc.put().uri("/api/notes/{id}/ai-pinned", id).exchange()).hasStatusOk();
    }

    private static String noteUri(long id, String words) {
        return "promptbackup://notes/" + id + "/" + words;
    }

    private String cacheUri() {
        return "promptbackup://conversations/" + cacheFirst + "/cache-expiry-design";
    }

    private List<McpSchema.Resource> resources() {
        return client.listResources().resources();
    }

    private String readText(McpSyncClient on, String uri) {
        McpSchema.ReadResourceResult read = on.readResource(McpSchema.ReadResourceRequest.builder(uri).build());
        assertThat(read.contents()).hasSize(1);
        var text = (McpSchema.TextResourceContents) read.contents().getFirst();
        assertThat(text.uri()).isEqualTo(uri);
        assertThat(text.mimeType()).isEqualTo("application/json");
        return text.text();
    }

    @Test
    void aPinnedConversationIsAResourceToPickNamedAfterIt() {
        assertThat(init.capabilities().resources()).isNotNull();
        assertThat(init.instructions()).as("the AI tools are told")
                .contains("The conversations and notes the user pinned for AI tools are listed as resources");
        assertThat(resources()).as("nothing pinned yet").isEmpty();

        pin(cacheSecond);

        assertThat(resources()).hasSize(1);
        McpSchema.Resource resource = resources().getFirst();
        assertThat(resource.uri()).isEqualTo(cacheUri());
        assertThat(resource.name()).isEqualTo("Cache expiry design");
        assertThat(resource.title()).isEqualTo("Cache expiry design");
        assertThat(resource.description()).isEqualTo(DESCRIPTION);
        assertThat(resource.mimeType()).isEqualTo("application/json");
    }

    @Test
    void readingItGivesTheConversationWordForWordWithItsMarksAndIsNotedDown() {
        pin(cacheFirst);

        String read = readText(client, cacheUri());
        assertThat(JsonPath.<String>read(read, "$.name")).isEqualTo("Cache expiry design");
        assertThat(JsonPath.<Integer>read(read, "$.questions")).isEqualTo(2);
        assertThat(JsonPath.<String>read(read, "$.items[0].prompt"))
                .isEqualTo("How long should the cache keep an entry?");
        assertThat(JsonPath.<String>read(read, "$.items[1].response")).isEqualTo("Yes, in the background.");
        assertThat(JsonPath.<String>read(read, "$.items[0].marks[0].quote"))
                .isEqualTo("Ten minutes, then it is read again.");

        assertThat((String) read(get("/api/ai-reads"), "$.items[0].tool")).isEqualTo("get_conversation");
        assertThat(list(get("/api/ai-reads"), "$.items[0].chats[*].id"))
                .containsExactly((int) cacheFirst, (int) cacheSecond);
    }

    @Test
    void aSessionOrAChatOnItsOwnIsNamedAfterItsFirstQuestion() {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "research");
        body.put("prompt", "Why does the Kafka consumer retry forever?\nIt never stops.");
        body.put("response", "max.poll.interval.ms is too low.");
        long alone = readLong(postJson("/api/prompts", body), "$.id");
        pin(alone);

        McpSchema.Resource resource = resources().getFirst();
        assertThat(resource.uri())
                .isEqualTo("promptbackup://conversations/" + alone + "/why-does-the-kafka-consumer-retry-forever");
        assertThat(resource.name()).isEqualTo("Why does the Kafka consumer retry forever?");
        assertThat(resource.description()).isEqualTo("Pinned in PromptBackup: 1 question in the workspace research");
        assertThat(JsonPath.<String>read(readText(client, resource.uri()), "$.items[0].response"))
                .isEqualTo("max.poll.interval.ms is too low.");
    }

    @Test
    void hiddenFromAiToolsItIsNeitherListedNorRead() {
        pin(cacheFirst);
        long workspace = readLong(get("/api/prompts/{id}", cacheFirst), "$.workspaceId");
        assertThat(mvc.put().uri("/api/workspaces/{id}/ai-hidden", workspace).exchange()).hasStatusOk();
        assertThatThrownBy(() -> readText(client, cacheUri())).as("its workspace hidden, listed a little while yet")
                .isInstanceOf(McpError.class).hasMessage(NOT_FOUND);
        getBean(PinnedResources.class).sync(); // what the app does every little while
        assertThat(resources()).as("its workspace hidden").isEmpty();
        assertThat(mvc.delete().uri("/api/workspaces/{id}/ai-hidden", workspace).exchange()).hasStatusOk();
        getBean(PinnedResources.class).sync();
        assertThat(resources()).extracting(McpSchema.Resource::uri).containsExactly(cacheUri());

        assertThat(mvc.put().uri("/api/prompts/{id}/ai-hidden", cacheFirst).exchange()).hasStatusOk();

        assertThat(resources()).as("the conversation hidden: at once").isEmpty();
        assertThatThrownBy(() -> readText(client, cacheUri())).isInstanceOf(McpError.class).hasMessage(NOT_FOUND);
        assertThat(mvc.delete().uri("/api/prompts/{id}/ai-hidden", cacheFirst).exchange()).hasStatusOk();
        assertThat(resources()).extracting(McpSchema.Resource::uri).containsExactly(cacheUri());
    }

    @Test
    void unpinnedItIsGoneAndCanNoLongerBeRead() {
        pin(cacheFirst);
        pin(names);
        assertThat(resources()).hasSize(2);

        assertThat(mvc.delete().uri("/api/prompts/{id}/ai-pinned", cacheSecond).exchange()).hasStatusOk();

        assertThat(resources()).extracting(McpSchema.Resource::name).containsExactly("Naming the cache");
        assertThatThrownBy(() -> readText(client, cacheUri())).isInstanceOf(McpError.class).hasMessage(NOT_FOUND);
    }

    @Test
    void pinsMadeBehindTheAppsBackAreListedOnTheNextSync() {
        jdbc.sql("update prompt_entry set ai_pinned_at = now() where conversation_id = 'c-cache'").update();

        getBean(PinnedResources.class).sync(); // what the app does every little while

        assertThat(resources()).extracting(McpSchema.Resource::uri).containsExactly(cacheUri());

        jdbc.sql("update prompt_entry set ai_pinned_at = null").update(); // say, a restore
        assertThatThrownBy(() -> readText(client, cacheUri())).as("no longer pinned, listed a little while yet")
                .isInstanceOf(McpError.class).hasMessage(NOT_FOUND);
        getBean(PinnedResources.class).sync();
        assertThat(resources()).isEmpty();
    }

    @Test
    void aPinnedNoteIsAResourceToPickNamedAfterItsTitle() {
        long brief = note("research", "Project brief: the cache service", "Keep entries ten minutes.");
        pinNote(brief);
        pin(cacheFirst);

        String uri = noteUri(brief, "project-brief-the-cache-service");
        assertThat(resources()).extracting(McpSchema.Resource::uri).containsExactlyInAnyOrder(cacheUri(), uri);
        McpSchema.Resource resource = resources().stream().filter(r -> r.uri().equals(uri)).findFirst().orElseThrow();
        assertThat(resource.name()).isEqualTo("Project brief: the cache service");
        assertThat(resource.title()).isEqualTo("Project brief: the cache service");
        assertThat(resource.description())
                .isEqualTo("Pinned in PromptBackup: a note in the notebook Project of the workspace research");
        assertThat(resource.mimeType()).isEqualTo("application/json");
    }

    @Test
    void readingAPinnedNoteGivesItWordForWordAndIsNotedDown() {
        String content = "# Brief\n\nKeep entries **ten minutes**, then read them again.\n";
        long brief = note("research", "Project brief", content);
        pinNote(brief);

        String read = readText(client, noteUri(brief, "project-brief"));
        assertThat(JsonPath.<String>read(read, "$.title")).isEqualTo("Project brief");
        assertThat(JsonPath.<String>read(read, "$.content")).isEqualTo(content);
        assertThat((String) read(get("/api/ai-reads"), "$.items[0].tool")).isEqualTo("get_note");
        assertThat(list(get("/api/ai-reads"), "$.items[0].notes[*].id")).containsExactly((int) brief);
    }

    @Test
    void aNoteInAWorkspaceHiddenFromAiToolsIsNeitherListedNorRead() {
        long salary = note("personal", "Salary talk", "Ask for more in March.");
        long brief = note("research", "Project brief", "Keep entries ten minutes.");
        pinNote(salary);
        pinNote(brief);
        assertThat(resources()).hasSize(2);
        long personal = readLong(get("/api/notes/{id}", salary), "$.workspaceId");
        assertThat(mvc.put().uri("/api/workspaces/{id}/ai-hidden", personal).exchange()).hasStatusOk();

        assertThatThrownBy(() -> readText(client, noteUri(salary, "salary-talk")))
                .as("its workspace hidden, listed a little while yet").isInstanceOf(McpError.class)
                .hasMessage(NOT_FOUND);
        getBean(PinnedResources.class).sync(); // what the app does every little while
        assertThat(resources()).extracting(McpSchema.Resource::uri).containsExactly(noteUri(brief, "project-brief"));
    }

    @Test
    void aNoteUnpinnedIsGoneAndCanNoLongerBeRead() {
        long brief = note("research", "Project brief", "Keep entries ten minutes.");
        long checklist = note("research", "Release checklist", "Tag, build, deploy.");
        pinNote(brief);
        pinNote(checklist);

        assertThat(mvc.delete().uri("/api/notes/{id}/ai-pinned", brief).exchange()).hasStatusOk();
        assertThat(resources()).as("unpinned: at once").extracting(McpSchema.Resource::uri)
                .containsExactly(noteUri(checklist, "release-checklist"));

        jdbc.sql("update note set ai_pinned_at = null").update(); // say, a restore
        assertThatThrownBy(() -> readText(client, noteUri(checklist, "release-checklist")))
                .as("no longer pinned, listed a little while yet").isInstanceOf(McpError.class).hasMessage(NOT_FOUND);
        getBean(PinnedResources.class).sync();
        assertThat(resources()).isEmpty();
    }

    @Test
    @SuppressWarnings("deprecation") // the SSE transport's client is deprecated with it (see McpSseTest)
    void theSseEndpointListsAndReadsThemToo() {
        pin(cacheFirst);
        long brief = note("research", "Project brief", "Keep entries ten minutes.");
        pinNote(brief);
        var transport = HttpClientSseClientTransport.builder("http://localhost:" + port).sseEndpoint("/sse").build();
        try (McpSyncClient sse = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build()) {
            assertThat(sse.initialize().capabilities().resources()).isNotNull();
            assertThat(sse.listResources().resources()).extracting(McpSchema.Resource::uri)
                    .containsExactlyInAnyOrder(cacheUri(), noteUri(brief, "project-brief"));
            assertThat(JsonPath.<Integer>read(readText(sse, cacheUri()), "$.questions")).isEqualTo(2);
            assertThat(JsonPath.<String>read(readText(sse, noteUri(brief, "project-brief")), "$.content"))
                    .isEqualTo("Keep entries ten minutes.");
        }
    }
}

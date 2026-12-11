package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * A failed tool call reaches the AI tool as its sentence once, on /mcp and on /sse (PBACKUP-6). The MCP library
 * writes a failure as the message, a line break and the root cause's message, and PromptBackup's errors have no
 * separate cause, so the AI tool used to get every sentence twice. The whole text is compared, not a part of it.
 * The SSE client is deprecated along with the transport (see SseMcpServerConfig).
 */
@SuppressWarnings("deprecation")
class OneErrorSentenceTest extends ApiTestSupport {

    private static final String PLAN = "Here is the plan:\n\n- [ ] Buy seeds\n- [ ] Water the bed\n";

    @LocalServerPort
    int port;

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/sse"})
    void eachKindOfErrorReachesTheAiToolOnce(String endpoint) {
        long plan = answer("errors" + endpoint.replace('/', '-'));
        try (McpSyncClient client = connect(endpoint)) {
            // not found
            assertThat(error(client, "get_prompt", Map.of("id", 999_999)))
                    .isEqualTo("Prompt #999999 doesn't exist; it may have been deleted");
            // bad request
            assertThat(error(client, "list_checklists", Map.of("state", "later")))
                    .isEqualTo("state must be open (the items left to do) or all (every item, done or not), "
                            + "not \"later\"");
            // conflict
            assertThat(error(client, "tick_checklist_item", Map.of("id", plan, "position", 0, "key", "00000000")))
                    .isEqualTo("Item 0 of chat #" + plan + " has other words now: the answer was edited. "
                            + "Read its checklist again with list_checklists.");
        }
    }

    private McpSyncClient connect(String endpoint) {
        String base = "http://localhost:" + port;
        McpClientTransport transport = "/sse".equals(endpoint)
                ? HttpClientSseClientTransport.builder(base).sseEndpoint("/sse").build()
                : HttpClientStreamableHttpTransport.builder(base).endpoint("/mcp").build();
        McpSyncClient client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        client.initialize();
        return client;
    }

    private static String error(McpSyncClient client, String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(
                McpSchema.CallToolRequest.builder(tool).arguments(args).build());
        assertThat(result.isError()).as("expected a tool error from %s", tool).isTrue();
        assertThat(result.content()).as("one text, %s", result.content()).hasSize(1);
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private long answer(String workspace) {
        MvcTestResult saved = postJson("/api/prompts", Map.of("workspace", workspace, "prompt", "Plan the beds",
                "response", PLAN, "source", "claude-code-mcp"));
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }
}

package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import com.kvn.promptstore.ApiTestSupport;

/** The spec's SSE transport (GET /sse + POST /mcp/message) serves the same tools and prompts as /mcp. */
class McpSseTest extends ApiTestSupport {

    @LocalServerPort
    int port;

    @Test
    void sseTransportServesSameTools() {
        var transport = HttpClientSseClientTransport.builder("http://localhost:" + port).sseEndpoint("/sse").build();
        try (McpSyncClient client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build()) {
            McpSchema.InitializeResult init = client.initialize();
            assertThat(init.serverInfo().name()).isEqualTo("prompt-backup");
            assertThat(client.listTools().tools()).hasSize(11); // the same tools as /mcp, search_code included

            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("backup_prompt",
                    Map.of("workspace", "sse-ws", "prompt", "via sse", "response", "ok\r\n")));
            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(((McpSchema.TextContent) result.content().getFirst()).text()).startsWith("Backed up as #");

            // prompt templates are slash commands here too
            assertThat(postJson("/api/templates", Map.of("name", "Explain", "body", "Explain {{topic}}"))).hasStatus(201);
            assertThat(client.listPrompts().prompts()).extracting(McpSchema.Prompt::name).contains("explain");
            assertThat(((McpSchema.TextContent) client.getPrompt(new McpSchema.GetPromptRequest("explain",
                    Map.of("topic", "Kafka"))).messages().getFirst().content()).text()).isEqualTo("Explain Kafka");
        }
        assertThat(jdbc.sql("select response from prompt_entry where prompt = 'via sse'").query(String.class).single())
                .isEqualTo("ok\r\n");
    }
}

package com.kvn.promptstore.mcp;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import org.springframework.ai.mcp.annotation.provider.tool.SyncMcpToolProvider;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcSseServerTransportProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * The spec's SSE transport ({@code GET /sse} + {@code POST /mcp/message}) next to the stateless streamable-HTTP
 * endpoint at {@code /mcp}. Both servers expose the same {@link PromptBackupTools} methods, name and instructions,
 * and the same prompt templates as prompts ({@link TemplatePrompts}; here clients hear when that list changes).
 *
 * <p>The MCP specification replaced this HTTP+SSE transport with streamable HTTP, and Spring AI has marked its
 * SSE provider for removal. It stays for AI tools that only speak SSE (the setup moves the tools it connects to
 * {@code /mcp}); remove this class, and {@code /sse} from DatabaseReadyFilter, when Spring AI drops the provider.
 */
@org.springframework.context.annotation.Profile("!cloud")
@Configuration(proxyBeanMethods = false)
@SuppressWarnings("removal")
class SseMcpServerConfig {

    static final String SSE_ENDPOINT = "/sse";
    static final String MESSAGE_ENDPOINT = "/mcp/message";

    @Bean
    WebMvcSseServerTransportProvider sseTransportProvider(@Qualifier("mcpServerJsonMapper") JsonMapper jsonMapper) {
        return WebMvcSseServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(jsonMapper))
                .sseEndpoint(SSE_ENDPOINT)
                .messageEndpoint(MESSAGE_ENDPOINT)
                .contextExtractor(McpRequestHeaders.EXTRACTOR) // how the AI tool calls itself, as on /mcp
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> sseMcpRoutes(WebMvcSseServerTransportProvider transport) {
        return transport.getRouterFunction();
    }

    @Bean(destroyMethod = "closeGracefully")
    McpSyncServer sseMcpServer(WebMvcSseServerTransportProvider transport, PromptBackupTools tools,
            McpServerProperties properties) {
        return McpServer.sync(transport)
                .serverInfo(properties.getName(), properties.getVersion())
                .instructions(properties.getInstructions())
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).prompts(true).resources(false, true)
                        .build())
                .tools(new SyncMcpToolProvider(List.of(tools)).getToolSpecifications().stream()
                        .map(ToolErrors::once).toList()) // a failed call says its sentence once, as on /mcp
                .build();
    }
}

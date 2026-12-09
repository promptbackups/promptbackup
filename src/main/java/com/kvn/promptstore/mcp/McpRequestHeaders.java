package com.kvn.promptstore.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import java.util.Map;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStatelessServerTransport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.ServerRequest;
import com.kvn.promptstore.airead.AiReadService;

/**
 * What a tool call knows of the request it came in: how the AI tool calls itself (its User-Agent), so the list of what
 * AI tools read can name it. Both transports, /mcp and /sse, hand it to the tools the same way.
 */
@Configuration(proxyBeanMethods = false)
class McpRequestHeaders {

    static final McpTransportContextExtractor<ServerRequest> EXTRACTOR = request -> {
        String agent = request.headers().firstHeader("User-Agent");
        return agent == null ? McpTransportContext.EMPTY
                : McpTransportContext.create(Map.of(AiReadService.USER_AGENT, agent));
    };

    @Bean
    McpServerCustomizer<WebMvcStatelessServerTransport.Builder> statelessRequestHeaders() {
        return builder -> builder.contextExtractor(EXTRACTOR);
    }

    /** How the AI tool calls itself, from a tool call's context; null when it didn't say. */
    static String userAgent(McpTransportContext context) {
        return context != null && context.get(AiReadService.USER_AGENT) instanceof String agent ? agent : null;
    }
}

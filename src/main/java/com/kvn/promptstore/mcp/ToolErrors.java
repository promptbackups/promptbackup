package com.kvn.promptstore.mcp;

import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.DatabaseUnavailableException;
import com.kvn.promptstore.web.ErrorText;
import com.kvn.promptstore.web.NotFoundException;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.Serial;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives AI tools the same plain sentences the page shows: the MCP server reports a failed tool call with the
 * exception's message, so a database outage or a bug must not reach the agent as a JDBC or stack-trace message.
 */
final class ToolErrors {

    private static final Logger log = LoggerFactory.getLogger(ToolErrors.class);

    private ToolErrors() {
    }

    /** A failed tool call: its message is what the agent (and through it, the person) reads. */
    static final class ToolFailure extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        ToolFailure(String message) {
            super(message, null, false, false);
        }
    }

    static String plain(String tool, Supplier<String> body) {
        try {
            return body.get();
        } catch (BadRequestException | NotFoundException | ConflictException | DatabaseUnavailableException e) {
            throw e; // already written for people
        } catch (RuntimeException e) {
            if (ErrorText.outOfMemory(e)) {
                log.error("MCP {}: out of memory", tool, e);
                throw new ToolFailure(ErrorText.OUT_OF_MEMORY);
            }
            if (ErrorText.databaseOutOfMemory(e)) {
                log.error("MCP {}: database out of memory", tool, e);
                throw new ToolFailure(ErrorText.DATABASE_OUT_OF_MEMORY);
            }
            if (ErrorText.databaseUnreachable(e)) {
                log.warn("MCP {}: database unavailable: {}", tool, rootMessage(e));
                throw new ToolFailure(ErrorText.DATABASE_DOWN);
            }
            log.error("MCP {} failed", tool, e);
            throw new ToolFailure(ErrorText.UNEXPECTED);
        }
    }

    /** The line breaks the MCP library may put between the two parts: its own system's, or the other one. */
    private static final List<String> BREAKS = List.of("\r\n", "\n");

    /**
     * A failed call says its sentence once. The MCP library (spring-ai-mcp-annotations 2.1.0) writes a failure as the
     * exception's message, a line break and the root cause's message; PromptBackup's errors have no separate cause,
     * so that is the same sentence twice. Only that exact repeat is folded: answers, and failures whose second line
     * says something else, stay as they are.
     */
    static McpSchema.CallToolResult once(McpSchema.CallToolResult result) {
        if (!Boolean.TRUE.equals(result.isError()) || result.content().size() != 1
                || !(result.content().getFirst() instanceof McpSchema.TextContent said)) {
            return result;
        }
        String text = said.text();
        for (String lineBreak : BREAKS) {
            int rest = text.length() - lineBreak.length();
            int half = rest / 2;
            if (rest > 0 && rest % 2 == 0 && text.startsWith(lineBreak, half)
                    && text.regionMatches(0, text, half + lineBreak.length(), half)) {
                McpSchema.TextContent sentence = new McpSchema.TextContent(said.annotations(), text.substring(0, half),
                        said.meta());
                return new McpSchema.CallToolResult(List.of(sentence), result.isError(), result.structuredContent(),
                        result.meta());
            }
        }
        return result;
    }

    /** The tool on /mcp, with {@link #once(McpSchema.CallToolResult)} applied to what it gives back. */
    static McpStatelessServerFeatures.SyncToolSpecification once(McpStatelessServerFeatures.SyncToolSpecification spec) {
        var call = spec.callHandler();
        return new McpStatelessServerFeatures.SyncToolSpecification(spec.tool(),
                (context, request) -> once(call.apply(context, request)));
    }

    /** The tool on /sse, with {@link #once(McpSchema.CallToolResult)} applied to what it gives back. */
    static McpServerFeatures.SyncToolSpecification once(McpServerFeatures.SyncToolSpecification spec) {
        var call = spec.callHandler();
        return new McpServerFeatures.SyncToolSpecification(spec.tool(),
                (exchange, request) -> once(call.apply(exchange, request)));
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage();
    }
}

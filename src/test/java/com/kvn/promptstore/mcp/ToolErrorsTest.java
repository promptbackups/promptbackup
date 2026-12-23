package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ErrorText;
import com.kvn.promptstore.web.NotFoundException;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.ConnectException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.provider.tool.SyncMcpToolProvider;
import org.springframework.ai.mcp.annotation.provider.tool.SyncStatelessMcpToolProvider;
import org.springframework.transaction.CannotCreateTransactionException;

class ToolErrorsTest {

    @Test
    void messagesWrittenForPeoplePassThrough() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new BadRequestException("The prompt text is empty");
        })).isInstanceOf(BadRequestException.class).hasMessage("The prompt text is empty");
        assertThat(ToolErrors.plain("t", () -> "Backed up as #1")).isEqualTo("Backed up as #1");
    }

    @Test
    void aDatabaseOutageIsSaidPlainly() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new CannotCreateTransactionException("Could not open JDBC Connection for transaction",
                    new ConnectException("Connection refused: getsockopt"));
        })).hasMessage(ErrorText.DATABASE_DOWN);
    }

    @Test
    void runningOutOfMemoryIsSaidAsSuchNeverAsTheDatabase() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new org.springframework.dao.DataAccessResourceFailureException("PreparedStatementCallback",
                    new java.sql.SQLException("Ran out of memory retrieving query results.", "53200",
                            new OutOfMemoryError("Java heap space")));
        })).hasMessage(ErrorText.OUT_OF_MEMORY);
    }

    @Test
    void theDatabaseRunningOutOfMemoryIsSaidAsSuch() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new org.springframework.dao.DataAccessResourceFailureException("PreparedStatementCallback",
                    new java.sql.SQLException("ERROR: out of shared memory", "53200"));
        })).hasMessage(ErrorText.DATABASE_OUT_OF_MEMORY);
    }

    @Test
    void aBugIsSaidPlainlyWithoutInternals() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new NullPointerException("Cannot invoke \"String.length()\" because \"s\" is null");
        })).hasMessage(ErrorText.UNEXPECTED);
    }

    /** Tools that fail the way PromptBackup's do, run through the MCP library's own callbacks. */
    static final class Failing {

        @McpTool(name = "missing", description = "Fails as not found")
        public String missing() {
            throw new NotFoundException("Prompt #9 doesn't exist; it may have been deleted");
        }

        @McpTool(name = "down", description = "Fails because the database is down")
        public String down() {
            return ToolErrors.plain("down", () -> {
                throw new CannotCreateTransactionException("Could not open JDBC Connection for transaction",
                        new ConnectException("Connection refused: getsockopt"));
            });
        }

        @McpTool(name = "bug", description = "Fails unexpectedly")
        public String bug() {
            return ToolErrors.plain("bug", () -> {
                throw new IllegalStateException("an internal detail");
            });
        }
    }

    private static final Map<String, String> SAID = Map.of(
            "missing", "Prompt #9 doesn't exist; it may have been deleted",
            "down", ErrorText.DATABASE_DOWN,
            "bug", ErrorText.UNEXPECTED);

    @Test
    void everyKindOfFailureReachesTheAiToolOnceOnBothServers() {
        List<McpStatelessServerFeatures.SyncToolSpecification> mcp =
                new SyncStatelessMcpToolProvider(List.of(new Failing())).getToolSpecifications();
        assertThat(mcp).hasSize(3);
        for (McpStatelessServerFeatures.SyncToolSpecification spec : mcp) {
            String name = spec.tool().name();
            McpSchema.CallToolResult result = ToolErrors.once(spec).callHandler()
                    .apply(McpTransportContext.EMPTY, McpSchema.CallToolRequest.builder(name).arguments(Map.of()).build());
            assertThat(result.isError()).as(name).isTrue();
            assertThat(text(result)).as(name).isEqualTo(SAID.get(name));
        }
        List<McpServerFeatures.SyncToolSpecification> sse =
                new SyncMcpToolProvider(List.of(new Failing())).getToolSpecifications();
        assertThat(sse).hasSize(3);
        for (McpServerFeatures.SyncToolSpecification spec : sse) {
            String name = spec.tool().name();
            McpSchema.CallToolResult result = ToolErrors.once(spec).callHandler()
                    .apply(null, McpSchema.CallToolRequest.builder(name).arguments(Map.of()).build());
            assertThat(result.isError()).as(name).isTrue();
            assertThat(text(result)).as(name).isEqualTo(SAID.get(name));
        }
    }

    @Test
    void onlyASentenceSaidTwiceIsFolded() {
        assertThat(text(ToolErrors.once(failure("Not there\r\nNot there")))).isEqualTo("Not there"); // Windows
        assertThat(text(ToolErrors.once(failure("Not there\nNot there")))).isEqualTo("Not there"); // Linux
        assertThat(text(ToolErrors.once(failure("Two lines\nhere\r\nTwo lines\nhere")))).isEqualTo("Two lines\nhere");
        assertThat(text(ToolErrors.once(failure("Two lines\nhere\nTwo lines\nhere")))).isEqualTo("Two lines\nhere");
        assertThat(ToolErrors.once(failure("Not there\r\nNot there")).isError()).isTrue();

        // a different second line, or no repeat at all, stays as it is
        McpSchema.CallToolResult caused = failure("Bad number\r\nFor input string: \"x\"");
        assertThat(ToolErrors.once(caused)).isSameAs(caused);
        McpSchema.CallToolResult single = failure("Not there");
        assertThat(ToolErrors.once(single)).isSameAs(single);
        McpSchema.CallToolResult almost = failure("Not there\r\nNot here");
        assertThat(ToolErrors.once(almost)).isSameAs(almost);
        for (String evenSplit : List.of("Wrong id\r\nBad call", "Wrong id\nBad call")) { // the break in the middle
            McpSchema.CallToolResult different = failure(evenSplit);
            assertThat(ToolErrors.once(different)).as(evenSplit).isSameAs(different);
        }

        // answers are never touched, even when they repeat themselves
        McpSchema.CallToolResult answer = McpSchema.CallToolResult.builder().addTextContent("ok\nok").build();
        assertThat(ToolErrors.once(answer)).isSameAs(answer);
        McpSchema.CallToolResult two = McpSchema.CallToolResult.builder().isError(true)
                .addTextContent("A\nA").addTextContent("B").build();
        assertThat(ToolErrors.once(two)).isSameAs(two);
    }

    private static McpSchema.CallToolResult failure(String text) {
        return McpSchema.CallToolResult.builder().isError(true).addTextContent(text).build();
    }

    private static String text(McpSchema.CallToolResult result) {
        assertThat(result.content()).hasSize(1);
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }
}
